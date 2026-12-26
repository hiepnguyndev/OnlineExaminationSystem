package vn.ltm.exam.admin.service;

import vn.ltm.exam.common.dto.Dtos.AccountSaved;
import vn.ltm.exam.common.dto.Dtos.CsvImportRequest;
import vn.ltm.exam.common.dto.Dtos.ProctorCreateRequest;
import vn.ltm.exam.common.dto.Dtos.ProctorListResult;
import vn.ltm.exam.common.dto.Dtos.RoomAssignRequest;
import vn.ltm.exam.common.dto.Dtos.RoomAssignResult;
import vn.ltm.exam.common.dto.Dtos.SeriesCreateRequest;
import vn.ltm.exam.common.dto.Dtos.SeriesListResult;
import vn.ltm.exam.common.dto.Dtos.SeriesSaved;
import vn.ltm.exam.common.dto.Dtos.StudentCreateRequest;
import vn.ltm.exam.common.dto.Dtos.StudentListRequest;
import vn.ltm.exam.common.dto.Dtos.StudentListResult;
import vn.ltm.exam.common.dto.Dtos.ViolationEvent;
import vn.ltm.exam.common.dto.Dtos.CsvImportResult;
import vn.ltm.exam.common.dto.Dtos.ErrorData;
import vn.ltm.exam.common.dto.Dtos.ExamCreateRequest;
import vn.ltm.exam.common.dto.Dtos.ExamExtendRequest;
import vn.ltm.exam.common.dto.Dtos.ExamIdRequest;
import vn.ltm.exam.common.dto.Dtos.ExamListResult;
import vn.ltm.exam.common.dto.Dtos.ExamUpdated;
import vn.ltm.exam.common.dto.Dtos.LoginOk;
import vn.ltm.exam.common.dto.Dtos.LoginRequest;
import vn.ltm.exam.common.dto.Dtos.MonitorSnapshot;
import vn.ltm.exam.common.dto.Dtos.MonitorUpdate;
import vn.ltm.exam.common.dto.Dtos.QuestionIdRequest;
import vn.ltm.exam.common.dto.Dtos.QuestionListRequest;
import vn.ltm.exam.common.dto.Dtos.QuestionListResult;
import vn.ltm.exam.common.dto.Dtos.QuestionSaveRequest;
import vn.ltm.exam.common.dto.Dtos.QuestionSaved;
import vn.ltm.exam.common.dto.Dtos.TopicListResult;
import vn.ltm.exam.common.dto.Dtos.Results;
import vn.ltm.exam.common.model.Enums.Role;
import vn.ltm.exam.common.net.ConnectionConfig;
import vn.ltm.exam.common.net.NetClient;
import vn.ltm.exam.common.protocol.Message;
import vn.ltm.exam.common.protocol.MessageType;

import java.io.Closeable;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Nghiệp vụ phía giám thị: gửi yêu cầu, chuyển phản hồi thành sự kiện có kiểu (AdminListener).
 * Không phụ thuộc giao diện -> dùng chung cho CLI (AdminMain) và JavaFX (AdminApp).
 */
public class AdminService implements Closeable {
    private static final long PING_INTERVAL_MS = 5_000;

    private final List<AdminListener> listeners = new CopyOnWriteArrayList<>();
    private volatile Consumer<Message> rawListener;
    private volatile NetClient net;
    private volatile boolean closing;
    /** Heartbeat: server ngắt kết nối nào im lặng quá 15 giây, kể cả giám thị đang để yên màn hình. */
    private final ScheduledExecutorService heartbeat = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "admin-heartbeat");
        t.setDaemon(true);
        return t;
    });

    public void addListener(AdminListener l) {
        listeners.add(l);
    }

    /** CLI dùng: nhận thông điệp thô. */
    public void connect(String host, int port, Consumer<Message> onMessage, Consumer<String> onClosed) throws IOException {
        rawListener = onMessage;
        addListener(new AdminListener() {
            @Override public void onDisconnected(String reason) { onClosed.accept(reason); }
        });
        connect(new ConnectionConfig(host, port, null, null));
    }

    public void connect(ConnectionConfig cfg, Consumer<Message> onMessage, Consumer<String> onClosed) throws IOException {
        rawListener = onMessage;
        addListener(new AdminListener() {
            @Override public void onDisconnected(String reason) { onClosed.accept(reason); }
        });
        connect(cfg);
    }

    /** Kết nối theo cấu hình (có thể bật TLS). */
    public void connect(ConnectionConfig cfg) throws IOException {
        net = NetClient.connect(cfg.host(), cfg.port(), cfg.sslContext(), "a-", this::dispatch,
                reason -> {
                    heartbeat.shutdownNow();
                    listeners.forEach(l -> l.onDisconnected(closing ? "Đã đăng xuất" : reason));
                });
        heartbeat.scheduleAtFixedRate(() -> {
            try {
                send(MessageType.PING, null);
            } catch (IOException ignored) {
                // mất kết nối: NetClient đã báo qua onClosed
            }
        }, PING_INTERVAL_MS, PING_INTERVAL_MS, TimeUnit.MILLISECONDS);
    }

    public boolean isConnected() {
        NetClient n = net;
        return n != null && n.isConnected();
    }

    // ------------------------------------------------------------ yêu cầu

    /** Vai trò đăng nhập: ADMIN (cổng 2203) hoặc PROCTOR (cổng 1702). Server từ chối nếu sai cổng. */
    private volatile Role role = Role.ADMIN;

    public void setRole(Role role) {
        this.role = role;
    }

    public Role role() {
        return role;
    }

    public void login(String username, String password) throws IOException {
        send(MessageType.LOGIN, new LoginRequest(role, username, password));
    }

    public void createSeries(String name) throws IOException      { send(MessageType.SERIES_CREATE, new SeriesCreateRequest(name)); }
    public void listSeries() throws IOException                    { send(MessageType.SERIES_LIST, null); }
    public void listProctors() throws IOException                  { send(MessageType.PROCTOR_LIST, null); }
    public void createProctor(String username, String fullName, String password) throws IOException {
        send(MessageType.PROCTOR_CREATE, new ProctorCreateRequest(username, fullName, password));
    }
    public void createStudent(String code, String name, String className, String password) throws IOException {
        send(MessageType.STUDENT_CREATE, new StudentCreateRequest(code, name, className, password));
    }
    public void listStudents(String keyword, String className) throws IOException {
        send(MessageType.STUDENT_LIST, new StudentListRequest(keyword, className));
    }
    public void importStudents(String csv) throws IOException     { send(MessageType.STUDENT_IMPORT_CSV, new CsvImportRequest(csv)); }
    public void getAssignment(long examId) throws IOException     { send(MessageType.ROOM_ASSIGN_GET, new ExamIdRequest(examId)); }
    public void assign(RoomAssignRequest req) throws IOException  { send(MessageType.ROOM_ASSIGN_SET, req); }

    public void listExams() throws IOException             { send(MessageType.EXAM_LIST, null); }
    public void openExam(long examId) throws IOException   { send(MessageType.EXAM_OPEN, new ExamIdRequest(examId)); }
    public void startExam(long examId) throws IOException  { send(MessageType.EXAM_START, new ExamIdRequest(examId)); }
    public void endExam(long examId) throws IOException    { send(MessageType.EXAM_END, new ExamIdRequest(examId)); }
    public void results(long examId) throws IOException    { send(MessageType.RESULTS_GET, new ExamIdRequest(examId)); }
    public void monitor(long examId) throws IOException    { send(MessageType.MONITOR_SUBSCRIBE, new ExamIdRequest(examId)); }

    public void extendExam(long examId, int minutes) throws IOException {
        send(MessageType.EXAM_EXTEND, new ExamExtendRequest(examId, minutes));
    }

    public void createExam(ExamCreateRequest req) throws IOException {
        send(MessageType.EXAM_CREATE, req);
    }

    public void createExam(String name, String roomCode, int minutes, int questionCount,
                           boolean shuffle, boolean allowLateJoin) throws IOException {
        createExam(new ExamCreateRequest(name, roomCode, minutes, questionCount, shuffle, shuffle, allowLateJoin, null, null,
                null, null, null, null, null, null));
    }

    public void listQuestions(String keyword, String topic) throws IOException {
        send(MessageType.QUESTION_LIST, new QuestionListRequest(keyword, topic, 1, 500));
    }

    public void listTopics() throws IOException {
        send(MessageType.TOPIC_LIST, null);
    }

    /** questionId == null -> tạo mới, ngược lại -> sửa. */
    public void saveQuestion(QuestionSaveRequest req) throws IOException {
        send(req.questionId() == null ? MessageType.QUESTION_CREATE : MessageType.QUESTION_UPDATE, req);
    }

    public void deleteQuestion(long questionId) throws IOException {
        send(MessageType.QUESTION_DELETE, new QuestionIdRequest(questionId));
    }

    /** Gửi NỘI DUNG file CSV lên server; server phân tích và báo lỗi theo từng dòng. */
    public void importCsv(String csvContent) throws IOException {
        send(MessageType.QUESTION_IMPORT_CSV, new CsvImportRequest(csvContent));
    }

    private void send(MessageType type, Object payload) throws IOException {
        NetClient n = net;
        if (n == null || !n.isConnected()) throw new IOException("Chưa kết nối tới server");
        n.request(type, payload);
    }

    // ------------------------------------------------------------ phản hồi (luồng mạng)

    private void dispatch(Message msg) {
        Consumer<Message> raw = rawListener;
        if (raw != null) raw.accept(msg);
        switch (msg.getType()) {
            case LOGIN_OK -> {
                LoginOk v = msg.dataAs(LoginOk.class);
                listeners.forEach(l -> l.onLoggedIn(v));
            }
            case EXAM_LIST_RESULT -> {
                ExamListResult v = msg.dataAs(ExamListResult.class);
                listeners.forEach(l -> l.onExams(v.items()));
            }
            case EXAM_UPDATED -> {
                ExamUpdated v = msg.dataAs(ExamUpdated.class);
                listeners.forEach(l -> l.onExamUpdated(v));
            }
            case QUESTION_LIST_RESULT -> {
                QuestionListResult v = msg.dataAs(QuestionListResult.class);
                listeners.forEach(l -> l.onQuestions(v));
            }
            case TOPIC_LIST_RESULT -> {
                TopicListResult v = msg.dataAs(TopicListResult.class);
                listeners.forEach(l -> l.onTopics(v));
            }
            case QUESTION_SAVED -> {
                QuestionSaved v = msg.dataAs(QuestionSaved.class);
                listeners.forEach(l -> l.onQuestionSaved(v));
            }
            case QUESTION_IMPORT_RESULT -> {
                CsvImportResult v = msg.dataAs(CsvImportResult.class);
                listeners.forEach(l -> l.onImportResult(v));
            }
            case MONITOR_SNAPSHOT -> {
                MonitorSnapshot v = msg.dataAs(MonitorSnapshot.class);
                listeners.forEach(l -> l.onMonitorSnapshot(v));
            }
            case MONITOR_UPDATE -> {
                MonitorUpdate v = msg.dataAs(MonitorUpdate.class);
                listeners.forEach(l -> l.onMonitorUpdate(v));
            }
            case RESULTS -> {
                Results v = msg.dataAs(Results.class);
                listeners.forEach(l -> l.onResults(v));
            }
            case SERIES_LIST_RESULT -> {
                SeriesListResult v = msg.dataAs(SeriesListResult.class);
                listeners.forEach(l -> l.onSeries(v));
            }
            case SERIES_SAVED -> {
                SeriesSaved v = msg.dataAs(SeriesSaved.class);
                listeners.forEach(l -> l.onSeriesSaved(v));
            }
            case PROCTOR_LIST_RESULT -> {
                ProctorListResult v = msg.dataAs(ProctorListResult.class);
                listeners.forEach(l -> l.onProctors(v));
            }
            case STUDENT_LIST_RESULT -> {
                StudentListResult v = msg.dataAs(StudentListResult.class);
                listeners.forEach(l -> l.onStudents(v));
            }
            case STUDENT_IMPORT_RESULT -> {
                CsvImportResult v = msg.dataAs(CsvImportResult.class);
                listeners.forEach(l -> l.onStudentImport(v));
            }
            case ACCOUNT_SAVED -> {
                AccountSaved v = msg.dataAs(AccountSaved.class);
                listeners.forEach(l -> l.onAccountSaved(v));
            }
            case ROOM_ASSIGN_RESULT -> {
                RoomAssignResult v = msg.dataAs(RoomAssignResult.class);
                listeners.forEach(l -> l.onAssignment(v));
            }
            case VIOLATION -> {
                ViolationEvent v = msg.dataAs(ViolationEvent.class);
                listeners.forEach(l -> l.onViolation(v));
            }
            case ERROR -> {
                ErrorData v = msg.dataAs(ErrorData.class);
                listeners.forEach(l -> l.onError(v));
            }
            default -> { /* PONG */ }
        }
    }

    @Override
    public void close() {
        closing = true;
        heartbeat.shutdownNow();
        NetClient n = net;
        if (n != null) {
            try {
                n.request(MessageType.LOGOUT, null);
            } catch (IOException ignored) { }
            n.close();
        }
    }
}
