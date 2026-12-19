package vn.ltm.exam.client.service;

import vn.ltm.exam.common.dto.Dtos.AnswerAck;
import vn.ltm.exam.common.dto.Dtos.AnswerRequest;
import vn.ltm.exam.common.dto.Dtos.ErrorData;
import vn.ltm.exam.common.dto.Dtos.ExamEnded;
import vn.ltm.exam.common.dto.Dtos.FlagAck;
import vn.ltm.exam.common.dto.Dtos.FlagRequest;
import vn.ltm.exam.common.dto.Dtos.FocusEvent;
import vn.ltm.exam.common.dto.Dtos.JoinOk;
import vn.ltm.exam.common.dto.Dtos.JoinRoomRequest;
import vn.ltm.exam.common.dto.Dtos.Kicked;
import vn.ltm.exam.common.dto.Dtos.LoginOk;
import vn.ltm.exam.common.dto.Dtos.LoginRequest;
import vn.ltm.exam.common.dto.Dtos.OptionDto;
import vn.ltm.exam.common.dto.Dtos.PaperDto;
import vn.ltm.exam.common.dto.Dtos.QuestionDto;
import vn.ltm.exam.common.dto.Dtos.SubmitResult;
import vn.ltm.exam.common.dto.Dtos.TimeSync;
import vn.ltm.exam.common.model.Enums.ExamStatus;
import vn.ltm.exam.common.model.Enums.Role;
import vn.ltm.exam.common.dto.Dtos.ReviewResult;
import vn.ltm.exam.common.dto.Dtos.Warning;
import vn.ltm.exam.common.net.ConnectionConfig;
import vn.ltm.exam.common.net.NetClient;
import vn.ltm.exam.common.protocol.ErrorCode;
import vn.ltm.exam.common.protocol.Message;
import vn.ltm.exam.common.protocol.MessageType;

import javax.net.ssl.SSLContext;
import java.io.Closeable;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Nghiệp vụ phía thí sinh, độc lập với giao diện (dùng lại cho JavaFX ở GĐ 5).
 *
 * GĐ 4 bổ sung:
 *  - Heartbeat: gửi PING mỗi 5 giây; 15 giây không nhận được gì từ server thì coi là mất kết nối.
 *  - Tự kết nối lại: thử lại mỗi 2 giây -> đăng nhập lại -> vào lại phòng -> nhận lại đề, đáp án, giờ còn lại.
 *    Nếu server báo ALREADY_LOGGED_IN (server chưa phát hiện phiên cũ đã chết) thì chờ 3 giây rồi thử tiếp.
 *  - Đáp án "pending": bấm khi đang mất mạng vẫn được giữ lại, gửi lại ngay khi vào lại phòng.
 *
 * Luồng: luồng reader của NetClient gọi onMessage/onClosed; luồng "client-timer" chạy heartbeat và kết nối lại.
 * Mỗi lần mở kết nối mới tăng "generation" để bỏ qua sự kiện muộn của kết nối cũ.
 */
public class ExamClientService implements Closeable {
    public static final long PING_INTERVAL_MS = 5_000;
    public static final long SERVER_TIMEOUT_MS = 15_000;
    public static final long RETRY_DELAY_MS = 2_000;
    public static final long BUSY_RETRY_DELAY_MS = 3_000;

    private final ExamSessionState state = new ExamSessionState();
    private final List<ClientListener> listeners = new CopyOnWriteArrayList<>();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "client-timer");
        t.setDaemon(true);
        return t;
    });
    /** reqId của các ANSWER chưa có phản hồi -> questionId (để bỏ pending nếu server từ chối). */
    private final Map<String, Long> answerReqs = new ConcurrentHashMap<>();
    private final AtomicInteger generation = new AtomicInteger();
    private final AtomicInteger attempt = new AtomicInteger();

    private volatile NetClient net;
    private volatile String host;
    private volatile int port;
    private volatile SSLContext ssl;                  // null = không mã hóa
    // Thông tin đã được server chấp nhận -> dùng để tự đăng nhập/vào phòng lại
    private volatile String username, password, roomCode;
    private volatile String pendingUser, pendingPass, pendingRoom;
    private volatile String loginReqId, joinReqId;
    private volatile boolean reconnecting;
    private volatile boolean userClosed;
    private volatile boolean stopped;
    private volatile long lastReceived;
    private volatile long nextRetryDelay = RETRY_DELAY_MS;

    public void addListener(ClientListener l)  { listeners.add(l); }
    public ExamSessionState state()            { return state; }
    public boolean isReconnecting()            { return reconnecting; }
    /** Còn hoạt động (đang kết nối hoặc đang tự kết nối lại). */
    public boolean isActive()                  { return !stopped && !userClosed; }

    public boolean isConnected() {
        NetClient n = net;
        return n != null && n.isConnected();
    }

    public void connect(String host, int port) throws IOException {
        connect(new ConnectionConfig(host, port, null, null));
    }

    /** Kết nối theo cấu hình (có thể bật TLS). Lỗi chứng chỉ/TLS được ném ra ngay tại đây. */
    public void connect(ConnectionConfig cfg) throws IOException {
        this.host = cfg.host();
        this.port = cfg.port();
        this.ssl = cfg.sslContext();
        open();
        timer.scheduleAtFixedRate(this::heartbeat, PING_INTERVAL_MS, PING_INTERVAL_MS, TimeUnit.MILLISECONDS);
    }

    // ================================================================ thao tác của người dùng

    public void login(String studentCode, String pass) throws IOException {
        pendingUser = studentCode.trim().toUpperCase();
        pendingPass = pass;
        send(MessageType.LOGIN, new LoginRequest(Role.STUDENT, pendingUser, pass));
    }

    public void joinRoom(String code) throws IOException {
        pendingRoom = code.trim().toUpperCase();
        send(MessageType.JOIN_ROOM, new JoinRoomRequest(pendingRoom));
    }

    /**
     * Chọn đáp án cho câu thứ questionIndex (0-based) theo vị trí hiển thị (0=A, 1=B...); null = bỏ chọn.
     * @return true nếu đã gửi ngay; false nếu đang mất kết nối (đã giữ lại, sẽ tự gửi khi vào lại).
     */
    public boolean answer(int questionIndex, Integer optionIndex) {
        if (state.isFinished()) throw new IllegalStateException("Bạn đã nộp bài");
        QuestionDto q = requireQuestion(questionIndex);
        Long optionId = null;
        if (optionIndex != null) {
            List<OptionDto> opts = q.options();
            if (optionIndex < 0 || optionIndex >= opts.size()) {
                throw new IllegalArgumentException("Câu " + (questionIndex + 1) + " chỉ có " + opts.size() + " phương án");
            }
            optionId = opts.get(optionIndex).optionId();
        }
        state.addPending(q.questionId(), optionId);
        if (reconnecting || !isConnected()) return false;
        return sendAnswer(q.questionId(), optionId);
    }

    /** Đảo trạng thái đánh dấu của câu thứ questionIndex. */
    public void toggleFlag(int questionIndex) throws IOException {
        QuestionDto q = requireQuestion(questionIndex);
        requireOnline();
        send(MessageType.FLAG, new FlagRequest(q.questionId(), !state.isFlagged(q.questionId())));
    }

    /** Giao diện gọi khi cửa sổ làm bài mất/lấy lại tiêu điểm. Lỗi mạng bỏ qua. */
    public void focusChanged(boolean focused) {
        if (!state.hasPaper() || state.isFinished() || reconnecting) return;
        try {
            send(MessageType.FOCUS_EVENT, new FocusEvent(focused));
        } catch (IOException ignored) { }
    }

    /** Nộp bài. Các ANSWER đã gửi trước đó đi cùng kết nối TCP nên server xử lý trước SUBMIT. */
    public void submit() throws IOException {
        requireOnline();
        if (state.pendingCount() > 0) {
            throw new IOException("Còn " + state.pendingCount() + " đáp án chưa được server xác nhận, thử lại sau giây lát");
        }
        send(MessageType.SUBMIT, null);
    }

    /** Xin bảng điểm chi tiết (đúng/sai từng câu). Đáp án đúng chỉ có khi phòng thi đã kết thúc. */
    public void requestReview() throws IOException {
        send(MessageType.REVIEW_GET, null);
    }

    public void logout() {
        userClosed = true;
        try {
            send(MessageType.LOGOUT, null);
        } catch (IOException ignored) { }
        close();
    }

    @Override
    public void close() {
        userClosed = true;
        timer.shutdownNow();
        NetClient n = net;
        if (n != null) n.close();
    }

    // ================================================================ kết nối, heartbeat, kết nối lại

    private NetClient open() throws IOException {
        int gen = generation.incrementAndGet();
        NetClient n = NetClient.connect(host, port, ssl, "c-",
                msg -> onMessage(gen, msg), reason -> onClosed(gen, reason));
        lastReceived = System.currentTimeMillis();
        net = n;
        return n;
    }

    /** Chạy trên client-timer mỗi 5 giây. */
    private void heartbeat() {
        NetClient n = net;
        if (n == null || !n.isConnected()) return;
        if (System.currentTimeMillis() - lastReceived > SERVER_TIMEOUT_MS) {
            n.close();   // -> onClosed -> tự kết nối lại
            return;
        }
        try {
            n.request(MessageType.PING, null);
        } catch (IOException e) {
            n.close();
        }
    }

    private void onClosed(int gen, String reason) {
        if (gen != generation.get()) return;            // sự kiện của kết nối cũ
        if (userClosed || stopped || username == null || state.isFinished()) {
            stopped = true;
            listeners.forEach(l -> l.onDisconnected(reason));
            return;
        }
        reconnecting = true;
        int a = attempt.incrementAndGet();
        listeners.forEach(l -> l.onReconnecting(a, reason));
        long delay = nextRetryDelay;
        nextRetryDelay = RETRY_DELAY_MS;
        schedule(this::tryReconnect, delay);
    }

    private void tryReconnect() {
        if (userClosed || stopped) return;
        NetClient n;
        try {
            n = open();
        } catch (IOException e) {
            int a = attempt.incrementAndGet();
            listeners.forEach(l -> l.onReconnecting(a, "Chưa kết nối được server (" + e.getMessage() + ")"));
            schedule(this::tryReconnect, RETRY_DELAY_MS);
            return;
        }
        try {
            loginReqId = n.request(MessageType.LOGIN, new LoginRequest(Role.STUDENT, username, password));
        } catch (IOException e) {
            n.close();                                    // onClosed sẽ lên lịch thử lại
        }
    }

    private void finishReconnect(int resent) {
        reconnecting = false;
        attempt.set(0);
        listeners.forEach(l -> l.onReconnected(resent));
    }

    private int resendPending() {
        Map<Long, Long> p = state.pendingSnapshot();
        p.forEach(this::sendAnswer);
        return p.size();
    }

    private boolean sendAnswer(long questionId, Long optionId) {
        NetClient n = net;
        if (n == null) return false;
        try {
            String reqId = n.request(MessageType.ANSWER, new AnswerRequest(questionId, optionId));
            answerReqs.put(reqId, questionId);
            return true;
        } catch (IOException e) {
            return false;                                 // vẫn còn pending, sẽ gửi lại khi kết nối lại
        }
    }

    // ================================================================ xử lý thông điệp (luồng reader)

    private void onMessage(int gen, Message msg) {
        if (gen != generation.get()) return;
        lastReceived = System.currentTimeMillis();
        switch (msg.getType()) {
            case LOGIN_OK -> {
                if (reconnecting) {
                    if (roomCode != null) joinReqId = requestQuietly(MessageType.JOIN_ROOM, new JoinRoomRequest(roomCode));
                    else finishReconnect(0);
                } else {
                    username = pendingUser;
                    password = pendingPass;
                    LoginOk info = msg.dataAs(LoginOk.class);
                    listeners.forEach(l -> l.onLoggedIn(info));
                }
            }
            case JOIN_OK -> {
                JoinOk info = msg.dataAs(JoinOk.class);
                if (!reconnecting) {
                    // không nhập mã phòng: server tự chọn và trả mã thật (để vào lại đúng phòng khi rớt mạng)
                    roomCode = info.roomCode() != null ? info.roomCode() : pendingRoom;
                    listeners.forEach(l -> l.onJoined(info));
                } else if (info.status() == ExamStatus.OPEN) {
                    finishReconnect(0);                   // vẫn đang chờ giám thị bắt đầu
                }
            }
            case EXAM_STARTED -> {
                PaperDto paper = msg.dataAs(PaperDto.class);
                state.setPaper(paper);
                listeners.forEach(l -> l.onExamStarted(paper));
                if (reconnecting) finishReconnect(resendPending());
            }
            case ANSWER_ACK -> {
                answerReqs.remove(msg.getReqId());
                AnswerAck ack = msg.dataAs(AnswerAck.class);
                state.confirmAnswer(ack.questionId(), ack.optionId());
                listeners.forEach(l -> l.onAnswerSaved(ack));
            }
            case FLAG_ACK -> {
                FlagAck ack = msg.dataAs(FlagAck.class);
                state.setFlag(ack.questionId(), ack.flagged());
                listeners.forEach(l -> l.onFlagSaved(ack));
            }
            case TIME_SYNC -> {
                TimeSync sync = msg.dataAs(TimeSync.class);
                state.syncTime(sync.serverTime(), sync.endsAt());
                listeners.forEach(l -> l.onTimeSync(sync));
            }
            case EXAM_ENDED -> {
                String reason = msg.dataAs(ExamEnded.class).reason();
                listeners.forEach(l -> l.onExamEnded(reason));
            }
            case SUBMIT_OK -> {
                SubmitResult r = msg.dataAs(SubmitResult.class);
                state.setResult(r);
                listeners.forEach(l -> l.onSubmitted(r));
                requestQuietly(MessageType.REVIEW_GET, null);      // lấy luôn bảng điểm chi tiết
            }
            case WARNING -> {
                Warning w = msg.dataAs(Warning.class);
                listeners.forEach(l -> l.onWarning(w));
            }
            case REVIEW_RESULT -> {
                ReviewResult rv = msg.dataAs(ReviewResult.class);
                listeners.forEach(l -> l.onReview(rv));
            }
            case KICKED -> {
                Kicked k = msg.dataAs(Kicked.class);
                listeners.forEach(l -> l.onKicked(k.reason(), k.message()));
            }
            case ERROR -> onError(msg);
            default -> { /* PONG: chỉ cần cập nhật lastReceived ở trên */ }
        }
    }

    private void onError(Message msg) {
        ErrorData err = msg.dataAs(ErrorData.class);
        String reqId = msg.getReqId();
        if (reconnecting && reqId != null && reqId.equals(loginReqId)) {
            if (ErrorCode.ALREADY_LOGGED_IN.name().equals(err.code())) {
                // Server chưa kịp phát hiện phiên cũ đã chết (tối đa 15s) -> chờ rồi thử lại
                nextRetryDelay = BUSY_RETRY_DELAY_MS;
                NetClient n = net;
                if (n != null) n.close();
                return;
            }
            stopped = true;                               // vd. mật khẩu bị đổi -> không thử nữa
        }
        if (reconnecting && reqId != null && reqId.equals(joinReqId)) {
            reconnecting = false;                         // vd. kỳ thi đã kết thúc / đã nộp bài
            attempt.set(0);
        }
        Long qid = reqId == null ? null : answerReqs.remove(reqId);
        if (qid != null) state.dropPending(qid);          // server từ chối đáp án -> gửi lại cũng vô ích
        listeners.forEach(l -> l.onError(err));
        if (stopped) {
            NetClient n = net;
            if (n != null) n.close();
        }
    }

    // ================================================================ tiện ích

    private QuestionDto requireQuestion(int index) {
        QuestionDto q = state.question(index);
        if (q == null) throw new IllegalArgumentException("Không có câu " + (index + 1));
        return q;
    }

    private void requireOnline() throws IOException {
        if (reconnecting || !isConnected()) throw new IOException("Đang mất kết nối tới server, vui lòng chờ");
    }

    private void send(MessageType type, Object payload) throws IOException {
        NetClient n = net;
        if (n == null || !n.isConnected()) throw new IOException("Chưa kết nối tới server");
        n.request(type, payload);
    }

    private String requestQuietly(MessageType type, Object payload) {
        try {
            return net.request(type, payload);
        } catch (IOException e) {
            net.close();
            return null;
        }
    }

    private void schedule(Runnable task, long delayMs) {
        if (!timer.isShutdown()) timer.schedule(task, delayMs, TimeUnit.MILLISECONDS);
    }
}
