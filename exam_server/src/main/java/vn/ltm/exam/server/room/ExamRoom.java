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
import vn.ltm.exam.common.dto.Dtos.CameraRate;
import vn.ltm.exam.common.dto.Dtos.CameraShot;
import vn.ltm.exam.common.dto.Dtos.CameraShots;
import vn.ltm.exam.common.dto.Dtos.SubmitResult;
import vn.ltm.exam.common.dto.Dtos.Suspended;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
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
 *  - Bài tự nộp được chấm trong RAM rồi nằm ở hàng "unsaved" cho tới khi ghi được CSDL; phòng chỉ được đánh dấu
 *    ENDED trong CSDL SAU khi mọi bài đã lưu, nên CSDL lỗi hay server tắt giữa chừng cũng không mất bài.
 *
 * Thời gian: chỉ server quyết định (endsAt chung + số phút cộng riêng của từng thí sinh). Client chỉ hiển thị và được đồng bộ bằng TIME_SYNC.
 */
public class ExamRoom {
    private static final Type OPTION_ORDER_TYPE = new TypeToken<Map<Long, List<Long>>>() { }.getType();
    private static final Type QUESTION_ORDER_TYPE = new TypeToken<List<Long>>() { }.getType();
    private static final long SYNC_PERIOD_SEC = 10;
    public static final int MAX_EXTEND_MINUTES = 180;
    /** Thí sinh chưa từng vào phòng chỉ được vào muộn trong ngần này phút kể từ lúc bắt đầu. */
    public static final int MAX_LATE_JOIN_MINUTES = 15;
    private static final int SAVE_RETRY_SEC = 3;
    // Ngưỡng xếp mức vi phạm (chỉ để gợi ý cho giám thị, server không tự hủy bài)
    static final int MEDIUM_AWAY_COUNT = 2;
    static final int SEVERE_AWAY_COUNT = 5;
    static final long MEDIUM_AWAY_MS = 3_000;
    static final long SEVERE_AWAY_MS = 30_000;
    // Camera: nhịp gửi ảnh khi có người xem, và khoảng cách tối thiểu giữa hai cảnh báo cùng loại
    private static final int CAMERA_GRID_MS = 4_000;
    private static final int CAMERA_FOCUS_MS = 1_000;
    private static final long CAMERA_ALERT_GAP_MS = 10_000;
    private static final int MAX_FRAME_CHARS = 60_000;

    private final ReentrantLock lock = new ReentrantLock();

    private final long examId;
    private final String name;
    private final String roomCode;
    private final int durationMinutes;
    private final int questionCount;
    private final boolean allowLateJoin;
    private final boolean shuffleQuestions;
    private final boolean shuffleOptions;
    private final boolean uniquePapers;
    private final int[] perLevel;            // số câu dễ/trung bình/khó của mỗi đề; null = không phân mức
    private final boolean requireFullscreen;
    private final boolean requireCamera;
    /** Giám thị đang xem camera -> mã SV đang phóng to ("" = không phóng to ai). */
    private final Map<ClientHandler, String> cameraWatchers = new ConcurrentHashMap<>();

    private volatile ExamStatus status;
    private volatile Long startedAt;
    private volatile Long endsAt;
    /** Bộ câu hỏi (kèm đáp án đúng) – chỉ nạp khi kỳ thi bắt đầu, nên không thể lộ đề trước giờ. */
    private volatile Map<Long, QuestionItem> questionsById = Map.of();

    /** mã sinh viên -> trạng thái lượt thi */
    private final ConcurrentHashMap<String, AttemptState> attempts = new ConcurrentHashMap<>();

    /** Bài đã tự chấm nhưng CHƯA ghi được CSDL: attemptId -> bài. */
    private record Unsaved(AttemptState st, Submission sub, long at) { }
    private final Map<Long, Unsaved> unsaved = new ConcurrentHashMap<>();
    private final Object saveLock = new Object();
    private final AtomicBoolean retryScheduled = new AtomicBoolean();
    private volatile long endedAt;
    private volatile boolean endedSaved;     // trạng thái ENDED đã được ghi xuống CSDL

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
        this.uniquePapers = row.uniquePapers();
        this.perLevel = row.easyCount() == null && row.mediumCount() == null && row.hardCount() == null ? null
                : new int[]{orZero(row.easyCount()), orZero(row.mediumCount()), orZero(row.hardCount())};
        this.requireFullscreen = row.requireFullscreen();
        this.requireCamera = row.requireCamera();
        this.status = row.status();
        this.startedAt = row.startedAt();
        this.endsAt = row.endsAt();
        this.endedSaved = row.status() == ExamStatus.ENDED;
        this.examDao = examDao;
        this.attemptDao = attemptDao;
        this.assignmentDao = assignmentDao;
        this.logger = logger;
        this.scheduler = scheduler;
        if (status == ExamStatus.RUNNING || status == ExamStatus.ENDED) loadQuestions();
        if (status != ExamStatus.DRAFT) preloadAttempts(); // server khởi động lại: dựng lại cả phòng từ CSDL
    }

    private static int orZero(Integer v) {
        return v == null ? 0 : v;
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
            if (uniquePapers && !paperGenerator.canPick(questionsById.values(), questionCount, perLevel)) {
                throw new ApiException(ErrorCode.VALIDATION_FAILED,
                        "Kho câu hỏi của phòng không còn đủ số câu theo từng mức độ (mức độ câu hỏi đã bị sửa sau khi tạo phòng)");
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
                ClientHandler h = st.handler;
                try {
                    if (st.status == AttemptStatus.WAITING) beginAttempt(st, now);
                } catch (RuntimeException e) {
                    // Lỗi CSDL với MỘT thí sinh không được làm hỏng cả phòng: ngắt kết nối để client tự vào lại và nhận đề
                    Console.ERR.println("[ExamRoom] Chưa phát được đề cho " + st.studentCode + ": " + e.getMessage());
                    if (h != null) h.close();
                    continue;
                }
                if (h != null && h.isAlive()) {
                    h.send(MessageType.EXAM_STARTED, null, paperFor(st));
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
                throw new ApiException(ErrorCode.INVALID_STATE, "Chỉ gia hạn được khi phòng thi còn giờ");
            }
            long newEnd = endsAt + minutes * 60_000L;
            examDao.updateEndsAt(examId, newEnd);
            endsAt = newEnd;
            scheduleDeadline();
            logger.log(examId, actor, admin, "EXAM_EXTEND", "+" + minutes + " phút", null);
        } finally {
            lock.unlock();
        }
        broadcastTimeSync("EXTENDED");
        pushSnapshot();
    }

    /** Cộng giờ riêng cho một thí sinh đang làm bài; phòng chỉ kết thúc khi người cuối cùng hết giờ. */
    public void extendStudent(Actor actor, String by, String studentCode, int minutes) {
        AttemptState st = requireAttempt(studentCode);
        lock.lock();
        try {
            synchronized (st) {
                checkCanWork(st, System.currentTimeMillis());
                int total = st.extraMinutes + minutes;
                if (minutes < 1 || total > MAX_EXTEND_MINUTES) {
                    throw new ApiException(ErrorCode.VALIDATION_FAILED,
                            "Tổng số phút cộng riêng phải từ 1 đến " + MAX_EXTEND_MINUTES);
                }
                attemptDao.updateExtraMinutes(st.attemptId, total);
                st.extraMinutes = total;
            }
            scheduleDeadline();
        } finally {
            lock.unlock();
        }
        logger.log(examId, actor, by, "STUDENT_EXTEND", studentCode + " +" + minutes + " phút", null);
        ClientHandler h = st.handler;
        if (h != null) h.send(MessageType.TIME_SYNC, null, new TimeSync(System.currentTimeMillis(), endOf(st), "EXTENDED"));
        markDirty(studentCode);
    }

    /** Đình chỉ: nộp ngay bài với các đáp án đã lưu, ghi lý do; thí sinh không vào lại được. */
    public void suspend(Actor actor, String by, String studentCode, String reason) {
        AttemptState st = requireAttempt(studentCode);
        SubmitResult result;
        synchronized (st) {
            long now = System.currentTimeMillis();
            checkCanWork(st, now);
            attemptDao.updateSuspended(st.attemptId, reason);
            result = submitNow(st, AttemptStatus.AUTO_SUBMITTED, now);
            st.suspendedReason = reason;
        }
        logger.log(examId, actor, by, "STUDENT_SUSPEND", studentCode + ": " + reason, null);
        notice("SUSPENDED", st, st.focusLost.get(), "Bị đình chỉ: " + reason);
        ClientHandler h = st.handler;
        if (h != null) {
            h.send(MessageType.SUSPENDED, null, new Suspended(reason));
            h.send(MessageType.SUBMIT_OK, null, result);
        }
        markDirty(studentCode);
        endIfAllDone();
    }

    /**
     * Chấm bù các bài còn IN_PROGRESS của phòng ĐÃ KẾT THÚC (dữ liệu từ bản cũ, hoặc CSDL lỗi lúc tự nộp).
     * Bài đã có điểm không bị chấm lại. @return số bài vừa chấm
     */
    public int regradeStuck(Actor actor, String by) {
        if (status != ExamStatus.ENDED) {
            throw new ApiException(ErrorCode.INVALID_STATE, "Chỉ chấm bù được khi phòng thi đã kết thúc");
        }
        int graded = 0;
        synchronized (saveLock) {
            long now = System.currentTimeMillis();
            for (AttemptRow row : attemptDao.findInProgress(examId)) {
                List<Long> order = row.questionOrderJson() == null ? List.of()
                        : JsonCodec.gson().fromJson(row.questionOrderJson(), QUESTION_ORDER_TYPE);
                GradingService.Grade g = grading.grade(questionsOf(order), attemptDao.loadAnswers(row.id()));
                Submission sub = new Submission(row.id(), g.correctCount(), g.totalQuestions(), g.score());
                if (attemptDao.submitAll(List.of(sub), AttemptStatus.AUTO_SUBMITTED, now).isEmpty()) continue;
                graded++;
                unsaved.remove(row.id());
                for (AttemptState st : attempts.values()) {
                    if (st.attemptId != row.id()) continue;
                    st.score = g.score();
                    st.status = AttemptStatus.AUTO_SUBMITTED;
                    markDirty(st.studentCode);
                }
            }
        }
        if (graded > 0) logger.log(examId, actor, by, "EXAM_REGRADE", "chấm bù " + graded + " bài", null);
        return graded;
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
            // Timer chạy sớm (vừa gia hạn, hoặc đồng hồ hệ thống bị chỉnh lùi) -> hẹn lại, nếu không phòng sẽ treo mãi
            if ("TIME_UP".equals(reason) && now < lastDeadline()) {
                scheduleDeadline();
                return false;
            }
            endedAt = now;
            status = ExamStatus.ENDED;      // từ đây answer()/submit()/join() đều bị từ chối
            cancelTimers();
        } finally {
            lock.unlock();
        }
        // Phần nặng làm NGOÀI lock: status đã là ENDED nên không còn thao tác mới nào chen vào
        broadcast(MessageType.EXAM_ENDED, new ExamEnded(reason));
        int count = autoSubmit(attempts.values(), now);
        logger.log(examId, admin == null ? Actor.SYSTEM : actor, admin, "EXAM_END",
                reason + ", tự nộp " + count + " bài" + (unsaved.isEmpty() ? "" : " (CHƯA ghi được CSDL, đang thử lại)"), null);
        pushSnapshot();
        return true;
    }

    /** Đến hạn của ít nhất một thí sinh: nộp bài những người hết giờ; hết giờ cả phòng thì kết thúc phòng. */
    private void onDeadline() {
        long now = System.currentTimeMillis();
        List<AttemptState> due = new ArrayList<>();
        lock.lock();
        try {
            if (status != ExamStatus.RUNNING) return;
            if (now < lastDeadline()) {
                for (AttemptState st : attempts.values()) {
                    if (st.status == AttemptStatus.IN_PROGRESS && endOf(st) <= now) due.add(st);
                }
            }
        } finally {
            lock.unlock();
        }
        if (now >= lastDeadline()) {
            finish("TIME_UP", Actor.SYSTEM, null);
            return;
        }
        for (AttemptState st : due) {
            ClientHandler h = st.handler;
            if (h != null) h.send(MessageType.EXAM_ENDED, null, new ExamEnded("TIME_UP"));
        }
        autoSubmit(due, now);
        lock.lock();
        try {
            if (status == ExamStatus.RUNNING) scheduleDeadline();
        } finally {
            lock.unlock();
        }
    }

    /** Giờ hết bài của riêng một thí sinh. */
    private long endOf(AttemptState st) {
        return endsAt + st.extraMinutes * 60_000L;
    }

    /** Lúc người cuối cùng còn đang làm hết giờ (ít nhất là endsAt chung). */
    private long lastDeadline() {
        long last = endsAt;
        for (AttemptState st : attempts.values()) {
            if (st.status == AttemptStatus.IN_PROGRESS) last = Math.max(last, endOf(st));
        }
        return last;
    }

    /** Gọi trong lock: hẹn giờ tới mốc hết giờ gần nhất sắp tới. */
    private void scheduleDeadline() {
        if (endTask != null) endTask.cancel(false);
        long now = System.currentTimeMillis();
        long next = endsAt > now ? endsAt : Long.MAX_VALUE;
        for (AttemptState st : attempts.values()) {
            if (st.status == AttemptStatus.IN_PROGRESS) next = Math.min(next, Math.max(now, endOf(st)));
        }
        long delay = next == Long.MAX_VALUE ? 0 : next - now;
        endTask = scheduler.schedule(safe(this::onDeadline), delay, TimeUnit.MILLISECONDS);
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
                    s.setExamId(examId);                    // để REVIEW_GET vẫn xem lại được bài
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
                s.setExamId(examId);
                throw new ApiException(ErrorCode.ALREADY_SUBMITTED, (st.suspendedReason != null
                        ? "Bạn đã bị đình chỉ thi: " + st.suspendedReason : "Bạn đã nộp bài kỳ thi này")
                        + (st.score != null ? " (điểm " + st.score + ")" : ""));
            }
            if (status == ExamStatus.RUNNING && now >= endOf(st)) {
                throw new ApiException(ErrorCode.EXAM_NOT_RUNNING, "Đã hết giờ làm bài");
            }
            boolean rejoin = st.status == AttemptStatus.IN_PROGRESS;
            s.setExamId(examId);
            if (status == ExamStatus.RUNNING && st.status == AttemptStatus.WAITING) beginAttempt(st, now);
            st.handler = client;                // gán sau khi hết các bước có thể lỗi CSDL
            st.cameraOn = false;                // kết nối mới phải báo lại trạng thái camera
            st.frameIntervalMs = 0;

            client.send(MessageType.JOIN_OK, reqId, new JoinOk(examId, name, status,
                    durationMinutes, questionCount, st.status, roomCode, requireFullscreen, requireCamera));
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
            // st.answers là cache của bảng answers: giống bản đã lưu (vd. gửi lại sau khi rớt mạng) thì không ghi lại
            if (st.unsure.contains(questionId) || !Objects.equals(st.answers.get(questionId), optionId)) {
                st.unsure.add(questionId);      // ghi lỗi giữa chừng thì không biết CSDL đang giữ giá trị nào -> lần sau luôn ghi
                attemptDao.upsertAnswer(st.attemptId, questionId, optionId, now);
                st.unsure.remove(questionId);
                if (optionId == null) st.answers.remove(questionId);
                else st.answers.put(questionId, optionId);
                markDirty(studentCode);
            }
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
            // như answer(): giống bản đã lưu thì không ghi lại (số âm = "chưa chắc" của cờ, tách khỏi của đáp án)
            if (!st.unsure.contains(-questionId) && st.flagged.contains(questionId) == flagged) return new FlagAck(questionId, flagged);
            st.unsure.add(-questionId);
            attemptDao.upsertFlag(st.attemptId, questionId, flagged, now);
            st.unsure.remove(-questionId);
            if (flagged) st.flagged.add(questionId);
            else st.flagged.remove(questionId);
        }
        markDirty(studentCode);
        return new FlagAck(questionId, flagged);
    }

    /** Cửa sổ làm bài mất / lấy lại tiêu điểm. */
    public void focus(String studentCode, boolean focused, String ip) {
        presence(studentCode, focused, null, ip);
    }

    /** Trang web vào / thoát chế độ toàn màn hình. */
    public void fullscreen(String studentCode, boolean active, String ip) {
        presence(studentCode, null, active, ip);
    }

    /**
     * "Rời màn hình" = mất tiêu điểm HOẶC thoát toàn màn hình. Hai việc này thường xảy ra gần như cùng lúc
     * nên cả quãng từ lúc rời tới lúc quay lại đủ điều kiện chỉ tính là MỘT lần.
     */
    private void presence(String studentCode, Boolean focused, Boolean full, String ip) {
        AttemptState st = requireAttempt(studentCode);
        if (status != ExamStatus.RUNNING || st.status != AttemptStatus.IN_PROGRESS) return; // chỉ quan tâm khi đang làm bài
        boolean leaving;
        int count;
        long seconds = 0;
        synchronized (st) {
            boolean wasAway = st.awaySince > 0;
            if (focused != null) st.unfocused = !focused;
            if (full != null) st.notFullscreen = !full;
            boolean away = st.unfocused || st.notFullscreen;
            if (away == wasAway) return;
            long now = System.currentTimeMillis();
            leaving = away;
            if (away) {
                st.awaySince = now;
                count = st.focusLost.incrementAndGet();
            } else {
                seconds = Math.round((now - st.awaySince) / 1000.0);
                st.awayMs += now - st.awaySince;
                st.awaySince = 0;
                count = st.focusLost.get();
            }
        }
        // event_type luôn là FOCUS_LOST để đếm lại đúng số lần sau khi server khởi động lại
        String what = full != null ? "Thoát toàn màn hình" : "Rời khỏi màn hình làm bài";
        logger.log(examId, Actor.STUDENT, studentCode, leaving ? "FOCUS_LOST" : "FOCUS_GAINED",
                leaving ? what + ", lần " + count : "sau " + seconds + " giây", ip);
        if (leaving) {
            String kind = full != null ? "FULLSCREEN_EXIT" : "FOCUS_LOST";
            notice(kind, st, count, what + " (lần " + count + ")");
            ClientHandler h = st.handler;
            if (h != null && h.isAlive()) {
                h.send(MessageType.WARNING, null, new Warning(kind, count,
                        (full != null ? "Bạn vừa thoát chế độ toàn màn hình" : "Bạn vừa rời khỏi màn hình làm bài")
                                + " (lần " + count + "). Hành vi này đã được ghi nhận và báo cho giám thị."));
            }
        } else {
            notice("FOCUS_GAINED", st, count, "Đã quay lại màn hình làm bài sau " + seconds + " giây");
        }
        markDirty(studentCode);
    }

    /** 0 không vi phạm · 1 nhẹ · 2 vừa · 3 nặng. */
    static int violationLevel(int count, long awayMs) {
        if (count == 0) return 0;
        if (count >= SEVERE_AWAY_COUNT || awayMs >= SEVERE_AWAY_MS) return 3;
        if (count >= MEDIUM_AWAY_COUNT || awayMs > MEDIUM_AWAY_MS) return 2;
        return 1;
    }

    /** Cảnh báo camera do AI đoán, có thể sai (ánh sáng, đeo khẩu trang...) nên tối đa chỉ ở mức "vừa". */
    private static int levelOf(AttemptState st) {
        int alerts = st.cameraAlerts.get();
        int camera = alerts == 0 ? 0 : alerts < 5 ? 1 : 2;
        return Math.max(camera, violationLevel(st.focusLost.get(), st.awayMsNow()));
    }

    // ================================================================== camera

    /** Trình duyệt báo camera bật/tắt (rút dây, thu hồi quyền...). */
    public void cameraStatus(String studentCode, boolean on, String ip) {
        AttemptState st = requireAttempt(studentCode);
        if (!requireCamera || st.cameraOn == on) return;
        st.cameraOn = on;
        if (!on) st.frame.set(null);
        logger.log(examId, Actor.STUDENT, studentCode, on ? "CAMERA_ON" : "CAMERA_OFF", null, ip);
        if (status == ExamStatus.RUNNING && st.status == AttemptStatus.IN_PROGRESS) {
            notice(on ? "CAMERA_ON" : "CAMERA_OFF", st, st.cameraAlerts.get(), on ? "Camera đã bật" : "Camera bị tắt hoặc mất kết nối");
        }
        markDirty(studentCode);
        updateCameraRates();
    }

    /** Giữ lại ĐÚNG MỘT ảnh mới nhất trong RAM; bộ hẹn giờ đẩy cho giám thị mỗi giây. */
    public void cameraFrame(String studentCode, String jpegBase64) {
        AttemptState st = requireAttempt(studentCode);
        if (!requireCamera || cameraWatchers.isEmpty()) return;
        // "/9j/" = 3 byte đầu của mọi file JPEG khi mã hóa Base64
        if (jpegBase64 == null || jpegBase64.length() > MAX_FRAME_CHARS || !jpegBase64.startsWith("/9j/")
                || !jpegBase64.chars().allMatch(c -> c < 128 && (Character.isLetterOrDigit(c) || c == '+' || c == '/' || c == '='))) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "Ảnh camera không hợp lệ");
        }
        st.frame.set(jpegBase64);
    }

    public void cameraAlert(String studentCode, String kind, String ip) {
        AttemptState st = requireAttempt(studentCode);
        String text = switch (kind == null ? "" : kind) {
            case "NO_FACE" -> "Không thấy khuôn mặt trước camera";
            case "MULTI_FACE" -> "Có nhiều hơn một người trước camera";
            case "LOOK_AWAY" -> "Quay mặt khỏi màn hình";
            default -> throw new ApiException(ErrorCode.BAD_REQUEST, "Loại cảnh báo không hợp lệ");
        };
        if (!requireCamera || status != ExamStatus.RUNNING || st.status != AttemptStatus.IN_PROGRESS) return;
        long now = System.currentTimeMillis();
        Long last = st.lastAlertAt.get(kind);
        if (last != null && now - last < CAMERA_ALERT_GAP_MS) return;
        st.lastAlertAt.put(kind, now);
        int count = st.cameraAlerts.incrementAndGet();
        logger.log(examId, Actor.STUDENT, studentCode, kind, "lần " + count, ip);
        notice(kind, st, count, text);
        markDirty(studentCode);
    }

    /** @param focus mã SV đang phóng to (ảnh về nhanh hơn), null = xem cả phòng */
    public void watchCamera(ClientHandler staff, boolean on, String focus) {
        if (!requireCamera) throw new ApiException(ErrorCode.INVALID_STATE, "Phòng thi này không bật giám sát camera");
        if (on) cameraWatchers.put(staff, focus == null ? "" : focus);
        else cameraWatchers.remove(staff);
        updateCameraRates();
    }

    /** Không ai xem thì thí sinh không phải gửi ảnh -> tiết kiệm băng thông. */
    private void updateCameraRates() {
        for (AttemptState st : attempts.values()) {
            int want = !st.cameraOn || cameraWatchers.isEmpty() ? 0
                    : cameraWatchers.containsValue(st.studentCode) ? CAMERA_FOCUS_MS : CAMERA_GRID_MS;
            if (st.frameIntervalMs == want) continue;
            st.frameIntervalMs = want;
            ClientHandler h = st.handler;
            if (h != null) h.send(MessageType.CAMERA_RATE, null, new CameraRate(want));
        }
    }

    private void pushCameraShots() {
        if (cameraWatchers.isEmpty()) return;
        if (cameraWatchers.keySet().removeIf(h -> !h.isAlive() || !monitors.contains(h))) updateCameraRates();
        List<CameraShot> shots = new ArrayList<>();
        for (AttemptState st : attempts.values()) {
            String img = st.frame.getAndSet(null);
            if (img != null) shots.add(new CameraShot(st.studentCode, img, System.currentTimeMillis()));
        }
        if (shots.isEmpty()) return;
        for (ClientHandler h : cameraWatchers.keySet()) h.send(MessageType.CAMERA_SHOTS, null, new CameraShots(examId, shots));
    }

    /** Ghi nhận một sự kiện bất thường và đẩy ngay cho các giám thị đang theo dõi phòng. */
    private void notice(String kind, AttemptState st, int count, String detail) {
        ViolationEvent ev = new ViolationEvent(examId, st.studentCode, st.fullName, kind, count,
                System.currentTimeMillis(), detail, levelOf(st));
        violations.add(ev);
        while (violations.size() > MAX_VIOLATIONS) violations.remove(0);
        for (ClientHandler m : monitors) m.send(MessageType.VIOLATION, null, ev);
    }

    /**
     * Kết quả chi tiết sau khi nộp bài: số câu đúng / sai / bỏ trống và từng câu.
     * Đáp án đúng, và cả việc từng câu đúng hay sai, chỉ được tiết lộ khi CẢ PHÒNG đã kết thúc:
     * biết câu mình chọn là "đúng" cũng chính là biết đáp án để báo cho bạn còn đang làm.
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
                    reveal && right != null ? right.id() : null,
                    reveal || selected == null ? result : "ANSWERED"));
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
            if (!cameraWatchers.isEmpty()) {
                cameraWatchers.clear();
                updateCameraRates();
            }
            return;
        }
        pushCameraShots();
        for (AttemptState st : attempts.values()) {
            if (st.awaySince > 0) dirty.add(st.studentCode);     // đang rời màn hình: số giây vẫn tăng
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
                        0, questionCount, 0, 0, null, 0, 0, 0, false, false, 0));
            }
        }
        list.sort(Comparator.comparing(StudentProgress::studentCode));
        return new MonitorSnapshot(examId, name, status, endsAt, System.currentTimeMillis(), list,
                new ArrayList<>(violations));
    }

    private StudentProgress progress(AttemptState st) {
        int total = st.questionOrder.isEmpty() ? questionCount : st.questionOrder.size();
        return new StudentProgress(st.studentCode, st.fullName, st.isOnline(), st.status,
                st.answers.size(), total, st.flagged.size(), st.focusLost.get(), st.score,
                (int) (st.awayMsNow() / 1000), levelOf(st), st.extraMinutes,
                st.suspendedReason != null, st.cameraOn, st.cameraAlerts.get());
    }

    /** Nộp bài thủ công. Chấm ngay và trả kết quả. */
    public SubmitResult submit(String studentCode) {
        AttemptState st = requireAttempt(studentCode);
        SubmitResult result;
        synchronized (st) {
            long now = System.currentTimeMillis();
            checkCanWork(st, now);
            result = submitNow(st, AttemptStatus.SUBMITTED, now);
        }
        markDirty(studentCode);
        ClientHandler h = st.handler;
        logger.log(examId, Actor.STUDENT, studentCode, "SUBMIT",
                g(result), h != null ? h.remoteIp() : null);
        endIfAllDone();
        return result;
    }

    /** Đã hết giờ chung, chỉ còn chờ người được cộng giờ riêng: người cuối nộp xong thì kết thúc phòng luôn. */
    private void endIfAllDone() {
        lock.lock();
        try {
            if (status == ExamStatus.RUNNING && System.currentTimeMillis() >= endsAt) scheduleDeadline();
        } finally {
            lock.unlock();
        }
    }

    /** Gọi TRONG synchronized(st): chấm, ghi CSDL rồi mới đổi trạng thái trong RAM (lỗi CSDL -> bài vẫn làm tiếp / nộp lại được). */
    private SubmitResult submitNow(AttemptState st, AttemptStatus newStatus, long now) {
        GradingService.Grade g = grading.grade(questionsOf(st.questionOrder), st.answers);
        // Tập rỗng = lần ghi trước đã thành công nhưng mất phản hồi; kết quả chấm như nhau nên coi như xong
        attemptDao.submitAll(List.of(new Submission(st.attemptId, g.correctCount(), g.totalQuestions(), g.score())),
                newStatus, now);
        st.score = g.score();
        st.status = newStatus;
        return new SubmitResult(newStatus == AttemptStatus.AUTO_SUBMITTED, now, g.correctCount(), g.totalQuestions(), g.score());
    }

    /** Các câu trong đề của một thí sinh (chấm theo đề riêng, không theo cả kho câu của phòng). */
    private List<QuestionItem> questionsOf(List<Long> order) {
        Map<Long, QuestionItem> qs = questionsById;
        List<QuestionItem> list = new ArrayList<>(order.size());
        for (Long id : order) {
            QuestionItem q = qs.get(id);
            if (q != null) list.add(q);
        }
        return list;
    }

    /** true khi thí sinh không còn việc gì ở phòng này (đã nộp hoặc phòng đã kết thúc) -> được sang phòng khác. */
    public boolean isDone(String studentCode) {
        AttemptState st = attempts.get(studentCode);
        return status == ExamStatus.ENDED || (st != null && st.isSubmitted());
    }

    /** Gọi khi kết nối của thí sinh đứt. Chỉ đánh dấu offline nếu đúng kết nối đó (không phải kết nối mới). */
    public void markOffline(String studentCode, ClientHandler handler) {
        lock.lock();
        try {
            AttemptState st = attempts.get(studentCode);
            if (st != null && st.handler == handler) {
                st.handler = null;
                synchronized (st) {              // mất kết nối: chốt quãng đang rời màn hình, không tính tiếp
                    st.awayMs = st.awayMsNow();
                    st.awaySince = 0;
                    st.unfocused = false;
                    st.notFullscreen = false;
                }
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
        if (now >= endOf(st)) {
            throw new ApiException(ErrorCode.EXAM_NOT_RUNNING, "Đã hết giờ, hệ thống đang tự nộp bài");
        }
    }

    /**
     * Tự nộp các bài IN_PROGRESS trong danh sách. Xử lý tình huống "nhiều thí sinh nộp cùng lúc khi hết giờ":
     *  1. Chấm từng bài trong synchronized(st) -> không chen với nộp tay đang dở.
     *  2. Đưa vào hàng unsaved rồi ghi cả lô trong MỘT transaction; lỗi thì tự thử lại tới khi ghi được.
     *  3. Ghi xong mới gửi SUBMIT_OK cho thí sinh đang online.
     */
    private int autoSubmit(java.util.Collection<AttemptState> list, long now) {
        int count = 0;
        for (AttemptState st : list) {
            synchronized (st) {
                if (st.status != AttemptStatus.IN_PROGRESS) continue;
                GradingService.Grade g = grading.grade(questionsOf(st.questionOrder), st.answers);
                unsaved.put(st.attemptId, new Unsaved(st,
                        new Submission(st.attemptId, g.correctCount(), g.totalQuestions(), g.score()), now));
                st.score = g.score();
                st.status = AttemptStatus.AUTO_SUBMITTED;
            }
            markDirty(st.studentCode);
            count++;
        }
        flushUnsaved();
        return count;
    }

    /** Ghi các bài đang chờ; phòng đã kết thúc thì đánh dấu ENDED SAU CÙNG. Lỗi CSDL -> hẹn thử lại. */
    private void flushUnsaved() {
        synchronized (saveLock) {
            try {
                List<Unsaved> batch = new ArrayList<>(unsaved.values());
                if (!batch.isEmpty()) {
                    attemptDao.submitAll(batch.stream().map(Unsaved::sub).toList(), AttemptStatus.AUTO_SUBMITTED, batch.get(0).at());
                    for (Unsaved u : batch) {
                        unsaved.remove(u.sub().attemptId());
                        announce(u);
                    }
                }
                if (status == ExamStatus.ENDED && !endedSaved) {
                    examDao.markEnded(examId, endedAt);
                    endedSaved = true;
                }
            } catch (RuntimeException e) {
                Console.ERR.println("[ExamRoom] Phòng " + roomCode + ": chưa ghi được " + unsaved.size()
                        + " bài tự nộp, thử lại sau " + SAVE_RETRY_SEC + " giây: " + e.getMessage());
                scheduleSaveRetry();
            }
        }
    }

    private void announce(Unsaved u) {
        Submission sub = u.sub();
        SubmitResult r = new SubmitResult(true, u.at(), sub.correctCount(), sub.totalQuestions(), sub.score());
        ClientHandler h = u.st().handler;
        if (h != null) h.send(MessageType.SUBMIT_OK, null, r);
        logger.log(examId, Actor.SYSTEM, u.st().studentCode, "AUTO_SUBMIT", g(r), null);
    }

    private void scheduleSaveRetry() {
        if (!retryScheduled.compareAndSet(false, true)) return;
        try {
            scheduler.schedule(safe(() -> {
                retryScheduled.set(false);
                flushUnsaved();
            }), SAVE_RETRY_SEC, TimeUnit.SECONDS);
        } catch (RejectedExecutionException e) {
            // server đang tắt: CSDL vẫn ghi RUNNING nên lần khởi động sau RecoveryService sẽ tự nộp lại
        }
    }

    /** Gọi trong lock. */
    private void scheduleTimers() {
        cancelTimers();
        scheduleDeadline();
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
        for (AttemptState st : attempts.values()) {          // mỗi thí sinh có thể có giờ kết thúc riêng
            ClientHandler h = st.handler;
            if (h != null && h.isAlive()) {
                h.send(MessageType.TIME_SYNC, null, new TimeSync(System.currentTimeMillis(), endOf(st), reason));
            }
        }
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
        List<QuestionItem> qs = new ArrayList<>(questionsById.values());
        if (uniquePapers) qs = paperGenerator.pick(qs, questionCount, perLevel);
        PaperGenerator.Orders orders = paperGenerator.generate(qs, shuffleQuestions, shuffleOptions);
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
        st.extraMinutes = row.extraMinutes();
        st.suspendedReason = row.suspendedReason();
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
        return new PaperDto(examId, System.currentTimeMillis(), endOf(st), list,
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
