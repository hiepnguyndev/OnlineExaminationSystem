package vn.ltm.exam.server.room;

import com.google.gson.reflect.TypeToken;
import vn.ltm.exam.common.dto.Dtos.AnswerAck;
import vn.ltm.exam.common.dto.Dtos.ExamEnded;
import vn.ltm.exam.common.dto.Dtos.FlagAck;
import vn.ltm.exam.common.dto.Dtos.MonitorSnapshot;
import vn.ltm.exam.common.dto.Dtos.MonitorUpdate;
import vn.ltm.exam.common.dto.Dtos.StudentProgress;
import vn.ltm.exam.common.dto.Dtos.JoinOk;
import vn.ltm.exam.common.dto.Dtos.OptionDto;
import vn.ltm.exam.common.dto.Dtos.PaperDto;
import vn.ltm.exam.common.dto.Dtos.QuestionDto;
import vn.ltm.exam.common.dto.Dtos.ReviewItem;
import vn.ltm.exam.common.dto.Dtos.ReviewOption;
import vn.ltm.exam.common.dto.Dtos.ReviewResult;
import vn.ltm.exam.common.dto.Dtos.ViolationEvent;
import vn.ltm.exam.common.dto.Dtos.Warning;
import vn.ltm.exam.common.dto.Dtos.SubmitResult;
import vn.ltm.exam.common.dto.Dtos.TimeSync;
import vn.ltm.exam.common.model.Enums.AttemptStatus;
import vn.ltm.exam.common.model.Enums.ExamStatus;
import vn.ltm.exam.common.protocol.ErrorCode;
import vn.ltm.exam.common.protocol.JsonCodec;
import vn.ltm.exam.common.protocol.MessageType;
import vn.ltm.exam.common.util.Console;
import vn.ltm.exam.server.dao.AssignmentDao;
import vn.ltm.exam.server.dao.AttemptDao;
import vn.ltm.exam.server.dao.AttemptDao.Submission;
import vn.ltm.exam.server.dao.ExamDao;
import vn.ltm.exam.server.dao.Rows.AttemptRow;
import vn.ltm.exam.server.dao.Rows.AttemptWithStudent;
import vn.ltm.exam.server.dao.Rows.ExamRow;
import vn.ltm.exam.server.dao.Rows.StudentRow;
import vn.ltm.exam.server.dao.Rows.OptionItem;
import vn.ltm.exam.server.dao.Rows.QuestionItem;
import vn.ltm.exam.server.handler.ApiException;
import vn.ltm.exam.server.log.EventLogger;
import vn.ltm.exam.server.log.EventLogger.Actor;
import vn.ltm.exam.server.net.ClientHandler;
import vn.ltm.exam.server.session.Session;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Trạng thái "đang chạy" của một kỳ thi trong bộ nhớ server.
 *
 * Đồng bộ hóa (quan trọng):
 *  - lock (ReentrantLock) bảo vệ các thao tác ĐỔI TRẠNG THÁI PHÒNG: open, start, join, extend, finish,
 *    và các ScheduledFuture (endTask, syncTask).
 *  - synchronized(AttemptState) bảo vệ TỪNG BÀI LÀM: answer, submit, và bước tự nộp.
 *    => 50 thí sinh trả lời song song không chặn nhau; nhưng với cùng 1 thí sinh thì
 *       "trả lời" / "nộp tay" / "tự nộp" luôn tuần tự, nên không bao giờ chấm 2 lần hay mất đáp án.
 *  - status, endsAt là volatile: khi finish() đặt status = ENDED, mọi luồng thấy ngay và từ chối thao tác mới.
 *
 * Thời gian: chỉ server quyết định (endsAt). Client chỉ hiển thị và được đồng bộ bằng TIME_SYNC.
 */
public class ExamRoom {
    private static final Type OPTION_ORDER_TYPE = new TypeToken<Map<Long, List<Long>>>() { }.getType();
    private static final Type QUESTION_ORDER_TYPE = new TypeToken<List<Long>>() { }.getType();
    private static final long SYNC_PERIOD_SEC = 10;
    public static final int MAX_EXTEND_MINUTES = 180;
    /** Thí sinh chưa từng vào phòng chỉ được vào muộn trong ngần này phút kể từ lúc bắt đầu. */
    public static final int MAX_LATE_JOIN_MINUTES = 15;

    private final ReentrantLock lock = new ReentrantLock();

    private final long examId;
    private final String name;
    private final String roomCode;
    private final int durationMinutes;
    private final int questionCount;
    private final boolean allowLateJoin;
    private final boolean shuffleQuestions;
    private final boolean shuffleOptions;

    private volatile ExamStatus status;
    private volatile Long startedAt;
    private volatile Long endsAt;
    /** Bộ câu hỏi (kèm đáp án đúng) – chỉ nạp khi kỳ thi bắt đầu, nên không thể lộ đề trước giờ. */
    private volatile Map<Long, QuestionItem> questionsById = Map.of();

    /** mã sinh viên -> trạng thái lượt thi */
    private final ConcurrentHashMap<String, AttemptState> attempts = new ConcurrentHashMap<>();

    private ScheduledFuture<?> endTask;   // hẹn giờ kết thúc   (guarded by lock)
    private ScheduledFuture<?> syncTask;  // TIME_SYNC định kỳ  (guarded by lock)
    private ScheduledFuture<?> monitorTask; // đẩy cập nhật cho giám thị (guarded by lock)

    /** Các kết nối giám thị đang theo dõi phòng này. */
    private final Set<ClientHandler> monitors = new CopyOnWriteArraySet<>();
    /** Nhật ký vi phạm gần đây (mất tiêu điểm, mất kết nối...) – giám thị mới theo dõi cũng thấy lại. */
    private final List<ViolationEvent> violations = new CopyOnWriteArrayList<>();
    private static final int MAX_VIOLATIONS = 300;
    /** Thí sinh có thay đổi chưa báo cho giám thị – gộp lại, đẩy tối đa 1 lần/giây. */
    private final Set<String> dirty = ConcurrentHashMap.newKeySet();

    private final ExamDao examDao;
    private final AttemptDao attemptDao;
    private final AssignmentDao assignmentDao;
    private final EventLogger logger;
    private final ScheduledExecutorService scheduler;
    private final PaperGenerator paperGenerator = new PaperGenerator();
    private final GradingService grading = new GradingService();

    ExamRoom(ExamRow row, ExamDao examDao, AttemptDao attemptDao, AssignmentDao assignmentDao, EventLogger logger,
             ScheduledExecutorService scheduler) {
        this.examId = row.id();
        this.name = row.name();
        this.roomCode = row.roomCode();
        this.durationMinutes = row.durationMinutes();
        this.questionCount = row.questionCount();
        this.allowLateJoin = row.allowLateJoin();
        this.shuffleQuestions = row.shuffleQuestions();
        this.shuffleOptions = row.shuffleOptions();
        this.status = row.status();
        this.startedAt = row.startedAt();
        this.endsAt = row.endsAt();
        this.examDao = examDao;
        this.attemptDao = attemptDao;
        this.assignmentDao = assignmentDao;
        this.logger = logger;
        this.scheduler = scheduler;
        if (status == ExamStatus.RUNNING || status == ExamStatus.ENDED) loadQuestions();
        if (status != ExamStatus.DRAFT) preloadAttempts(); // server khởi động lại: dựng lại cả phòng từ CSDL
    }

    // ================================================================== giám thị

    public void open(Actor actor, String admin) {
        lock.lock();
        try {
            if (status != ExamStatus.DRAFT || !examDao.updateStatus(examId, ExamStatus.DRAFT, ExamStatus.OPEN)) {
                throw new ApiException(ErrorCode.INVALID_STATE, "Chỉ mở được phòng của kỳ thi ở trạng thái DRAFT (hiện tại: " + status + ")");
            }
            status = ExamStatus.OPEN;
            logger.log(examId, actor, admin, "EXAM_OPEN", "room=" + roomCode, null);
        } finally {
            lock.unlock();
        }
    }

    public void start(Actor actor, String admin) {
        lock.lock();
        try {
            if (status != ExamStatus.OPEN) {
                throw new ApiException(ErrorCode.INVALID_STATE, "Chỉ bắt đầu được kỳ thi đang mở phòng (hiện tại: " + status + ")");
            }
            loadQuestions();
            if (questionsById.isEmpty()) {
                throw new ApiException(ErrorCode.VALIDATION_FAILED, "Kỳ thi chưa có câu hỏi");
            }
            long now = System.currentTimeMillis();
            long end = now + durationMinutes * 60_000L;   // mốc kết thúc do SERVER quyết định
            if (!examDao.markStarted(examId, now, end)) {
                throw new ApiException(ErrorCode.INVALID_STATE, "Kỳ thi đã được bắt đầu");
            }
            startedAt = now;
            endsAt = end;
            status = ExamStatus.RUNNING;
            scheduleTimers();
            int sent = 0;
            for (AttemptState st : attempts.values()) {      // phát đề cho mọi thí sinh đang chờ
                if (st.status == AttemptStatus.WAITING) beginAttempt(st, now);
                if (st.isOnline()) {
                    st.handler.send(MessageType.EXAM_STARTED, null, paperFor(st));
                    sent++;
                }
            }
            logger.log(examId, actor, admin, "EXAM_START", "Đã phát đề cho " + sent + " thí sinh", null);
        } finally {
            lock.unlock();
        }
        pushSnapshot();
    }

    /** Gia hạn: cộng thêm vào endsAt, hẹn lại giờ kết thúc và báo ngay cho mọi thí sinh. */
    public void extend(Actor actor, String admin, int minutes) {
        if (minutes < 1 || minutes > MAX_EXTEND_MINUTES) {
            throw new ApiException(ErrorCode.VALIDATION_FAILED, "Số phút gia hạn phải từ 1 đến " + MAX_EXTEND_MINUTES);
        }
        lock.lock();
        try {
            long now = System.currentTimeMillis();
            if (status != ExamStatus.RUNNING || now >= endsAt) {
                throw new ApiException(ErrorCode.INVALID_STATE, "Chỉ gia hạn được khi kỳ thi đang diễn ra");
            }
            long newEnd = endsAt + minutes * 60_000L;
            examDao.updateEndsAt(examId, newEnd);
            endsAt = newEnd;
            if (endTask != null) endTask.cancel(false);
            endTask = scheduler.schedule(safe(() -> finish("TIME_UP", Actor.SYSTEM, null)), newEnd - now, TimeUnit.MILLISECONDS);
            logger.log(examId, actor, admin, "EXAM_EXTEND", "+" + minutes + " phút", null);
        } finally {
            lock.unlock();
        }
        broadcastTimeSync("EXTENDED");
        pushSnapshot();
    }

    /** Giám thị kết thúc sớm. */
    public void endEarly(Actor actor, String admin) {
        if (!finish("ENDED_BY_PROCTOR", actor, admin)) {
            throw new ApiException(ErrorCode.INVALID_STATE, "Kỳ thi không ở trạng thái đang diễn ra");
        }
    }

    /**
     * Kết thúc kỳ thi (hết giờ hoặc giám thị bấm kết thúc) rồi tự nộp mọi bài còn dở.
     * Idempotent: gọi nhiều lần (timer + giám thị cùng lúc) thì chỉ lần đầu có tác dụng.
     * @return true nếu lần gọi này thực sự kết thúc kỳ thi
     */
    boolean finish(String reason, Actor actor, String admin) {
        long now = System.currentTimeMillis();
        lock.lock();
        try {
            if (status != ExamStatus.RUNNING) return false;
            // Timer cũ chạy trễ sau khi đã gia hạn -> bỏ qua
            if ("TIME_UP".equals(reason) && now < endsAt) return false;
            status = ExamStatus.ENDED;      // từ đây answer()/submit()/join() đều bị từ chối
            cancelTimers();
            examDao.markEnded(examId, now);
        } finally {
            lock.unlock();
        }
        // Phần nặng làm NGOÀI lock: status đã là ENDED nên không còn thao tác mới nào chen vào
        broadcast(MessageType.EXAM_ENDED, new ExamEnded(reason));
        int count = autoSubmitAll(now);
        logger.log(examId, admin == null ? Actor.SYSTEM : actor, admin, "EXAM_END",
                reason + ", tự nộp " + count + " bài", null);
        pushSnapshot();
        return true;
    }

    /** Đảm bảo có timer khi phòng RUNNING được nạp lại (vd. sau khi server khởi động lại). */
    void ensureTimers() {
        lock.lock();
        try {
            if (status == ExamStatus.RUNNING && endTask == null) scheduleTimers();
        } finally {
            lock.unlock();
        }
    }

    // ================================================================== thí sinh

    static boolean canJoinLate(boolean allowLateJoin, long startedAt, long now) {
        return allowLateJoin && now - startedAt <= MAX_LATE_JOIN_MINUTES * 60_000L;
    }

    /**
     * Thí sinh vào phòng (lần đầu, vào muộn, hoặc vào lại sau rớt mạng).
     * JOIN_OK và EXAM_STARTED được gửi TRONG lock để client luôn nhận JOIN_OK trước.
     */
    public void join(Session s, ClientHandler client, String reqId) {
        lock.lock();
        try {
            if (status == ExamStatus.ENDED) {
                AttemptState done = attempts.get(s.username());
                if (done != null && done.isSubmitted()) {   // vd. hết giờ trong lúc thí sinh/ server mất kết nối
                    throw new ApiException(ErrorCode.ALREADY_SUBMITTED, "Kỳ thi đã kết thúc, bài của bạn đã được nộp"
                            + (done.score != null ? " (điểm " + done.score + ")" : ""));
                }
            }
            if (status != ExamStatus.OPEN && status != ExamStatus.RUNNING) {
                throw new ApiException(ErrorCode.ROOM_NOT_FOUND, "Phòng thi chưa mở hoặc đã kết thúc");
            }
            long now = System.currentTimeMillis();
            AttemptState st = attempts.get(s.username());
            if (st == null) {
                AttemptRow row = attemptDao.find(examId, s.userId()).orElse(null);
                if (row == null) {
                    if (status == ExamStatus.RUNNING && !canJoinLate(allowLateJoin, startedAt, now)) {
                        logger.log(examId, Actor.STUDENT, s.username(), "LATE_JOIN_DENIED", null, client.remoteIp());
                        throw new ApiException(ErrorCode.LATE_JOIN_DENIED, allowLateJoin
                                ? "Đã quá " + MAX_LATE_JOIN_MINUTES + " phút kể từ khi bắt đầu, không được vào phòng thi"
                                : "Kỳ thi đã bắt đầu, không cho phép vào muộn");
                    }
                    row = attemptDao.create(examId, s.userId(), now);
                }
                st = restore(row, s.username(), s.fullName(), null);
                attempts.put(s.username(), st);
            }
            if (st.isSubmitted()) {
                throw new ApiException(ErrorCode.ALREADY_SUBMITTED, "Bạn đã nộp bài kỳ thi này"
                        + (st.score != null ? " (điểm " + st.score + ")" : ""));
            }
            if (status == ExamStatus.RUNNING && now >= endsAt) {
                throw new ApiException(ErrorCode.EXAM_NOT_RUNNING, "Đã hết giờ làm bài");
            }
            boolean rejoin = st.status == AttemptStatus.IN_PROGRESS;
            st.handler = client;
            s.setExamId(examId);
            if (status == ExamStatus.RUNNING && st.status == AttemptStatus.WAITING) beginAttempt(st, now);

            client.send(MessageType.JOIN_OK, reqId, new JoinOk(examId, name, status,
                    durationMinutes, questionCount, st.status, roomCode));
            if (status == ExamStatus.RUNNING) {
                client.send(MessageType.EXAM_STARTED, null, paperFor(st));
            }
            logger.log(examId, Actor.STUDENT, s.username(), rejoin ? "RECONNECT" : "JOIN_ROOM",
                    "status=" + status + (rejoin ? ", đã lưu " + st.answers.size() + " câu" : ""), client.remoteIp());
            markDirty(st.studentCode);
            if (rejoin && status == ExamStatus.RUNNING) {
                notice("RECONNECT", st, st.focusLost.get(), "Thí sinh đã kết nối lại");
            }
        } finally {
            lock.unlock();
        }
    }

    /** Lưu đáp án (auto-save). Song song giữa các thí sinh; tuần tự trong cùng 1 thí sinh. */
    public AnswerAck answer(String studentCode, Long questionId, Long optionId) {
        AttemptState st = requireAttempt(studentCode);
        QuestionItem q = questionsById.get(questionId);
        if (q == null || !st.hasQuestion(questionId)) {
            throw new ApiException(ErrorCode.INVALID_ANSWER, "Câu hỏi không thuộc đề của bạn");
        }
        if (optionId != null && q.options().stream().noneMatch(o -> o.id() == optionId)) {
            throw new ApiException(ErrorCode.INVALID_ANSWER, "Phương án không thuộc câu hỏi");
        }
        synchronized (st) {
            long now = System.currentTimeMillis();
            checkCanWork(st, now);
            attemptDao.upsertAnswer(st.attemptId, questionId, optionId, now);
            if (optionId == null) st.answers.remove(questionId);
            else st.answers.put(questionId, optionId);
            markDirty(studentCode);
            return new AnswerAck(questionId, optionId, now);
        }
    }

    /** Đánh dấu / bỏ đánh dấu câu để xem lại (lưu CSDL để vào lại vẫn còn). */
    public FlagAck flag(String studentCode, Long questionId, boolean flagged) {
        AttemptState st = requireAttempt(studentCode);
        if (questionId == null || !st.hasQuestion(questionId)) {
            throw new ApiException(ErrorCode.INVALID_ANSWER, "Câu hỏi không thuộc đề của bạn");
        }
        synchronized (st) {
            long now = System.currentTimeMillis();
            checkCanWork(st, now);
            attemptDao.upsertFlag(st.attemptId, questionId, flagged, now);
            if (flagged) st.flagged.add(questionId);
            else st.flagged.remove(questionId);
        }
        markDirty(studentCode);
        return new FlagAck(questionId, flagged);
    }

    /**
     * Cửa sổ làm bài mất / lấy lại tiêu điểm: ghi log, báo giám thị và (khi mất tiêu điểm) cảnh báo thí sinh.
     */
    public void focus(String studentCode, boolean focused, String ip) {
        AttemptState st = requireAttempt(studentCode);
        if (status != ExamStatus.RUNNING || st.status != AttemptStatus.IN_PROGRESS) return; // chỉ quan tâm khi đang làm bài
        int count = focused ? st.focusLost.get() : st.focusLost.incrementAndGet();
        logger.log(examId, Actor.STUDENT, studentCode, focused ? "FOCUS_GAINED" : "FOCUS_LOST",
                focused ? null : "lần " + count, ip);
        if (focused) {
            notice("FOCUS_GAINED", st, count, "Đã quay lại màn hình làm bài");
        } else {
            notice("FOCUS_LOST", st, count, "Rời khỏi màn hình làm bài (lần " + count + ")");
            ClientHandler h = st.handler;
            if (h != null && h.isAlive()) {
                h.send(MessageType.WARNING, null, new Warning("FOCUS_LOST", count,
                        "Bạn vừa rời khỏi màn hình làm bài (lần " + count + "). "
                                + "Hành vi này đã được ghi nhận và báo cho giám thị."));
            }
        }
        markDirty(studentCode);
    }

    /** Ghi nhận một sự kiện bất thường và đẩy ngay cho các giám thị đang theo dõi phòng. */
    private void notice(String kind, AttemptState st, int count, String detail) {
        ViolationEvent ev = new ViolationEvent(examId, st.studentCode, st.fullName, kind, count,
                System.currentTimeMillis(), detail);
        violations.add(ev);
        while (violations.size() > MAX_VIOLATIONS) violations.remove(0);
        for (ClientHandler m : monitors) m.send(MessageType.VIOLATION, null, ev);
    }

    /**
     * Kết quả chi tiết sau khi nộp bài: số câu đúng / sai / bỏ trống và từng câu.
     * Đáp án đúng chỉ được tiết lộ khi CẢ PHÒNG đã kết thúc (tránh lộ đề cho bạn còn đang làm).
     */
    public ReviewResult review(String studentCode) {
        AttemptState st = requireAttempt(studentCode);
        if (!st.isSubmitted()) throw new ApiException(ErrorCode.INVALID_STATE, "Bạn chưa nộp bài");
        boolean reveal = status == ExamStatus.ENDED;
        Map<Long, QuestionItem> qs = questionsById;
        List<ReviewItem> items = new ArrayList<>();
        int correct = 0;
        int wrong = 0;
        int blank = 0;
        for (Long qid : st.questionOrder) {
            QuestionItem q = qs.get(qid);
            if (q == null) continue;
            Map<Long, OptionItem> byId = new HashMap<>();
            for (OptionItem o : q.options()) byId.put(o.id(), o);
            List<ReviewOption> opts = new ArrayList<>();
            for (Long oid : st.optionOrder.getOrDefault(qid, List.of())) {
                OptionItem o = byId.get(oid);
                if (o != null) opts.add(new ReviewOption(o.id(), o.content()));
            }
            OptionItem right = q.options().stream().filter(OptionItem::correct).findFirst().orElse(null);
            Long selected = st.answers.get(qid);
            String result;
            if (selected == null) {
                result = "UNANSWERED";
                blank++;
            } else if (right != null && right.id() == selected.longValue()) {
                result = "CORRECT";
                correct++;
            } else {
                result = "WRONG";
                wrong++;
            }
            items.add(new ReviewItem(items.size() + 1, qid, q.content(), opts, selected,
                    reveal && right != null ? right.id() : null, result));
        }
        return new ReviewResult(examId, name, correct, wrong, blank, items.size(),
                st.score == null ? 0 : st.score, reveal, items);
    }

    // ================================================================== theo dõi (giám thị)

    /** Giám thị đăng ký theo dõi: nhận ngay MONITOR_SNAPSHOT, sau đó MONITOR_UPDATE khi có thay đổi. */
    public void subscribe(ClientHandler admin, String reqId) {
        lock.lock();
        try {
            monitors.add(admin);
            if (monitorTask == null) {
                monitorTask = scheduler.scheduleAtFixedRate(safe(this::flushMonitorUpdates), 1, 1, TimeUnit.SECONDS);
            }
            admin.send(MessageType.MONITOR_SNAPSHOT, reqId, snapshot());
        } finally {
            lock.unlock();
        }
    }

    private void markDirty(String studentCode) {
        if (!monitors.isEmpty()) dirty.add(studentCode);
    }

    /** Chạy mỗi giây: gửi trạng thái mới của các thí sinh có thay đổi. */
    private void flushMonitorUpdates() {
        monitors.removeIf(h -> !h.isAlive());
        if (monitors.isEmpty()) {
            dirty.clear();
            return;
        }
        for (String code : new ArrayList<>(dirty)) {
            dirty.remove(code);
            AttemptState st = attempts.get(code);
            if (st == null) continue;
            MonitorUpdate upd = new MonitorUpdate(examId, progress(st));
            for (ClientHandler m : monitors) m.send(MessageType.MONITOR_UPDATE, null, upd);
        }
    }

    /** Đẩy toàn bộ danh sách khi trạng thái kỳ thi đổi (bắt đầu, gia hạn, kết thúc). */
    private void pushSnapshot() {
        if (monitors.isEmpty()) return;
        MonitorSnapshot snap = snapshot();
        for (ClientHandler m : monitors) m.send(MessageType.MONITOR_SNAPSHOT, null, snap);
    }

    private MonitorSnapshot snapshot() {
        List<StudentProgress> list = new ArrayList<>();
        for (AttemptState st : attempts.values()) list.add(progress(st));
        // Thí sinh được phân vào phòng nhưng CHƯA vào: hiện ở trạng thái offline để giám thị thấy đủ danh sách
        for (StudentRow sr : assignmentDao.studentsOf(examId)) {
            if (!attempts.containsKey(sr.studentCode())) {
                list.add(new StudentProgress(sr.studentCode(), sr.fullName(), false, AttemptStatus.WAITING,
                        0, questionCount, 0, 0, null));
            }
        }
        list.sort(Comparator.comparing(StudentProgress::studentCode));
        return new MonitorSnapshot(examId, name, status, endsAt, System.currentTimeMillis(), list,
                new ArrayList<>(violations));
    }

    private StudentProgress progress(AttemptState st) {
        int total = st.questionOrder.isEmpty() ? questionCount : st.questionOrder.size();
        return new StudentProgress(st.studentCode, st.fullName, st.isOnline(), st.status,
                st.answers.size(), total, st.flagged.size(), st.focusLost.get(), st.score);
    }

    /** Nộp bài thủ công. Chấm ngay và trả kết quả. */
    public SubmitResult submit(String studentCode) {
        AttemptState st = requireAttempt(studentCode);
        SubmitResult result;
        synchronized (st) {
            long now = System.currentTimeMillis();
            checkCanWork(st, now);
            GradingService.Grade g = grading.grade(questionsById.values(), st.answers);
            Set<Long> saved = attemptDao.submitAll(
                    List.of(new Submission(st.attemptId, g.correctCount(), g.totalQuestions(), g.score())),
                    AttemptStatus.SUBMITTED, now);
            if (saved.isEmpty()) throw new ApiException(ErrorCode.ALREADY_SUBMITTED, "Bài đã được nộp");
            st.status = AttemptStatus.SUBMITTED;
            st.score = g.score();
            result = new SubmitResult(false, now, g.correctCount(), g.totalQuestions(), g.score());
        }
        markDirty(studentCode);
        ClientHandler h = st.handler;
        logger.log(examId, Actor.STUDENT, studentCode, "SUBMIT",
                g(result), h != null ? h.remoteIp() : null);
        return result;
    }

    /** Gọi khi kết nối của thí sinh đứt. Chỉ đánh dấu offline nếu đúng kết nối đó (không phải kết nối mới). */
    public void markOffline(String studentCode, ClientHandler handler) {
        lock.lock();
        try {
            AttemptState st = attempts.get(studentCode);
            if (st != null && st.handler == handler) {
                st.handler = null;
                markDirty(studentCode);
                if (status == ExamStatus.RUNNING && st.status == AttemptStatus.IN_PROGRESS) {
                    notice("DISCONNECT", st, st.focusLost.get(), "Thí sinh mất kết nối");
                }
            }
        } finally {
            lock.unlock();
        }
    }

    // ================================================================== nội bộ

    private AttemptState requireAttempt(String studentCode) {
        AttemptState st = attempts.get(studentCode);
        if (st == null) throw new ApiException(ErrorCode.INVALID_STATE, "Bạn chưa vào phòng thi");
        return st;
    }

    /** Gọi TRONG synchronized(st). */
    private void checkCanWork(AttemptState st, long now) {
        if (st.isSubmitted()) {
            throw new ApiException(ErrorCode.ALREADY_SUBMITTED, "Bạn đã nộp bài");
        }
        if (status != ExamStatus.RUNNING || st.status != AttemptStatus.IN_PROGRESS) {
            throw new ApiException(ErrorCode.EXAM_NOT_RUNNING, "Kỳ thi chưa bắt đầu hoặc đã kết thúc");
        }
        if (now >= endsAt) {
            throw new ApiException(ErrorCode.EXAM_NOT_RUNNING, "Đã hết giờ, hệ thống đang tự nộp bài");
        }
    }

    /**
     * Tự nộp mọi bài IN_PROGRESS. Xử lý tình huống "nhiều thí sinh nộp cùng lúc khi hết giờ":
     *  1. Chấm từng bài trong synchronized(st) -> không chen với nộp tay đang dở.
     *  2. Ghi CSDL cho cả phòng trong MỘT transaction (nhanh hơn ~50 lần commit riêng lẻ).
     *  3. Gửi SUBMIT_OK cho thí sinh đang online.
     */
    private int autoSubmitAll(long now) {
        List<QuestionItem> qs = new ArrayList<>(questionsById.values());
        List<Submission> subs = new ArrayList<>();
        Map<Long, AttemptState> notify = new HashMap<>();
        Set<Long> inMemory = new HashSet<>();

        for (AttemptState st : attempts.values()) {
            inMemory.add(st.attemptId);
            synchronized (st) {
                if (st.status != AttemptStatus.IN_PROGRESS) continue;
                GradingService.Grade g = grading.grade(qs, st.answers);
                subs.add(new Submission(st.attemptId, g.correctCount(), g.totalQuestions(), g.score()));
                st.status = AttemptStatus.AUTO_SUBMITTED;
                st.score = g.score();
                notify.put(st.attemptId, st);
            }
        }
        // Bài dở dang có trong CSDL nhưng thí sinh chưa vào lại kể từ khi server khởi động lại
        for (AttemptRow row : attemptDao.findInProgress(examId)) {
            if (inMemory.contains(row.id())) continue;
            GradingService.Grade g = grading.grade(qs, attemptDao.loadAnswers(row.id()));
            subs.add(new Submission(row.id(), g.correctCount(), g.totalQuestions(), g.score()));
        }
        if (subs.isEmpty()) return 0;

        Set<Long> saved;
        try {
            saved = attemptDao.submitAll(subs, AttemptStatus.AUTO_SUBMITTED, now);
        } catch (RuntimeException e) {
            Console.ERR.println("[ExamRoom] Lỗi ghi kết quả tự nộp: " + e.getMessage());
            return 0;
        }
        for (Submission sub : subs) {
            AttemptState st = notify.get(sub.attemptId());
            if (st == null || !saved.contains(sub.attemptId())) continue;
            SubmitResult r = new SubmitResult(true, now, sub.correctCount(), sub.totalQuestions(), sub.score());
            if (st.isOnline()) st.handler.send(MessageType.SUBMIT_OK, null, r);
            logger.log(examId, Actor.SYSTEM, st.studentCode, "AUTO_SUBMIT", g(r), null);
        }
        return saved.size();
    }

    /** Gọi trong lock. */
    private void scheduleTimers() {
        cancelTimers();
        long delay = Math.max(0, endsAt - System.currentTimeMillis());
        endTask = scheduler.schedule(safe(() -> finish("TIME_UP", Actor.SYSTEM, null)), delay, TimeUnit.MILLISECONDS);
        syncTask = scheduler.scheduleAtFixedRate(safe(() -> broadcastTimeSync("PERIODIC")),
                SYNC_PERIOD_SEC, SYNC_PERIOD_SEC, TimeUnit.SECONDS);
    }

    /**
     * Bọc tác vụ hẹn giờ: ScheduledExecutorService "nuốt" exception một cách im lặng
     * (và hủy luôn tác vụ lặp), nên phải tự bắt và in lỗi.
     */
    private static Runnable safe(Runnable task) {
        return () -> {
            try {
                task.run();
            } catch (RuntimeException e) {
                Console.ERR.println("[ExamRoom] Lỗi tác vụ hẹn giờ: " + e);
                e.printStackTrace(Console.ERR);
            }
        };
    }

    /** Gọi trong lock. */
    private void cancelTimers() {
        if (endTask != null) endTask.cancel(false);
        if (syncTask != null) syncTask.cancel(false);
        endTask = null;
        syncTask = null;
    }

    private void broadcastTimeSync(String reason) {
        if (status != ExamStatus.RUNNING) return;
        broadcast(MessageType.TIME_SYNC, new TimeSync(System.currentTimeMillis(), endsAt, reason));
    }

    /** Gửi cho mọi thí sinh đang online trong phòng. */
    private void broadcast(MessageType type, Object payload) {
        for (AttemptState st : attempts.values()) {
            ClientHandler h = st.handler;
            if (h != null && h.isAlive()) h.send(type, null, payload);
        }
    }

    private void loadQuestions() {
        Map<Long, QuestionItem> map = new LinkedHashMap<>();
        for (QuestionItem q : examDao.loadQuestions(examId)) map.put(q.id(), q);
        questionsById = map;
    }

    /** WAITING -> IN_PROGRESS: sinh (có xáo nếu cấu hình) và lưu thứ tự đề riêng cho thí sinh. */
    private void beginAttempt(AttemptState st, long now) {
        PaperGenerator.Orders orders = paperGenerator.generate(
                new ArrayList<>(questionsById.values()), shuffleQuestions, shuffleOptions);
        attemptDao.markInProgress(st.attemptId, now,
                JsonCodec.gson().toJson(orders.questionOrder()),
                JsonCodec.gson().toJson(orders.optionOrder()));
        st.questionOrder = orders.questionOrder();
        st.optionOrder = orders.optionOrder();
        st.status = AttemptStatus.IN_PROGRESS;
    }

    /** Dựng lại trạng thái lượt thi từ CSDL (vào lại sau rớt mạng / server khởi động lại). */
    private AttemptState restore(AttemptRow row, String studentCode, String fullName, Double score) {
        AttemptState st = new AttemptState(row.id(), row.studentId(), studentCode, fullName, row.status());
        st.score = score;
        if (row.questionOrderJson() != null) {
            st.questionOrder = JsonCodec.gson().fromJson(row.questionOrderJson(), QUESTION_ORDER_TYPE);
            st.optionOrder = JsonCodec.gson().fromJson(row.optionOrderJson(), OPTION_ORDER_TYPE);
            st.answers.putAll(attemptDao.loadAnswers(row.id()));
            st.flagged.addAll(attemptDao.loadFlags(row.id()));
            st.focusLost.set(attemptDao.countEvents(examId, studentCode, "FOCUS_LOST"));
        }
        return st;
    }

    /** Nạp mọi lượt thi của phòng (kể cả thí sinh đang offline) để giám thị thấy đủ danh sách. */
    private void preloadAttempts() {
        for (AttemptWithStudent a : attemptDao.findAllWithStudents(examId)) {
            attempts.computeIfAbsent(a.studentCode(), k -> restore(a.attempt(), a.studentCode(), a.fullName(), a.score()));
        }
    }

    /** Dựng đề gửi cho thí sinh theo thứ tự riêng. KHÔNG kèm thông tin đáp án đúng. */
    private PaperDto paperFor(AttemptState st) {
        List<QuestionDto> list = new ArrayList<>();
        for (Long qid : st.questionOrder) {
            QuestionItem q = questionsById.get(qid);
            if (q == null) continue;
            Map<Long, OptionItem> byId = new HashMap<>();
            for (OptionItem o : q.options()) byId.put(o.id(), o);
            List<OptionDto> opts = new ArrayList<>();
            for (Long oid : st.optionOrder.getOrDefault(qid, List.of())) {
                OptionItem o = byId.get(oid);
                if (o != null) opts.add(new OptionDto(o.id(), o.content()));
            }
            list.add(new QuestionDto(q.id(), q.content(), opts));
        }
        return new PaperDto(examId, System.currentTimeMillis(), endsAt, list,
                new HashMap<>(st.answers), new ArrayList<>(st.flagged));
    }

    private static String g(SubmitResult r) {
        return r.correctCount() + "/" + r.totalQuestions() + " câu, điểm " + r.score();
    }

    public long examId()        { return examId; }
    public String name()        { return name; }
    public ExamStatus status()  { return status; }
    public Long startedAt()     { return startedAt; }
    public Long endsAt()        { return endsAt; }
}
