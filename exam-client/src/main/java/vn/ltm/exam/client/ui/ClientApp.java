package vn.ltm.exam.client.ui;

import javafx.application.Application;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.stage.WindowEvent;
import vn.ltm.exam.client.service.ClientListener;
import vn.ltm.exam.client.service.ExamClientService;
import vn.ltm.exam.common.dto.Dtos.AnswerAck;
import vn.ltm.exam.common.dto.Dtos.ErrorData;
import vn.ltm.exam.common.dto.Dtos.FlagAck;
import vn.ltm.exam.common.dto.Dtos.JoinOk;
import vn.ltm.exam.common.dto.Dtos.LoginOk;
import vn.ltm.exam.common.dto.Dtos.PaperDto;
import vn.ltm.exam.common.dto.Dtos.SubmitResult;
import vn.ltm.exam.common.dto.Dtos.TimeSync;
import vn.ltm.exam.common.model.Enums.ExamStatus;
import vn.ltm.exam.common.net.ConnectionConfig;

import java.io.IOException;
import java.util.Optional;

/**
 * Ứng dụng JavaFX của thí sinh: điều phối các màn hình Đăng nhập -> Chờ -> Làm bài -> Kết quả.
 *
 * Mọi sự kiện từ ExamClientService đến trên LUỒNG MẠNG, nên mỗi callback đều được chuyển sang
 * luồng giao diện bằng Platform.runLater (JavaFX chỉ cho phép sửa giao diện trên luồng FX).
 * Thao tác mạng có thể chặn (kết nối, bắt tay TLS) chạy trên luồng nền để giao diện không bị đơ.
 */
public class ClientApp extends Application implements ClientListener {
    private static final String CSS = "/ui/client.css";

    private Stage stage;
    private ConnectionConfig config;
    private ExamClientService service;
    private LoginView loginView;
    private ExamView examView;
    private Label waitingConn;
    private boolean loggedIn;
    private boolean finished;
    private String pendingRoom;
    private LoginOk me;
    private JoinOk exam;

    @Override
    public void start(Stage primary) {
        this.stage = primary;
        Parameters params = getParameters();   // null khi được khởi tạo trực tiếp (kiểm thử)
        config = ConnectionConfig.load(params == null ? new String[0] : params.getRaw().toArray(new String[0]));
        stage.setTitle("Thi trắc nghiệm – Thí sinh");
        stage.setOnCloseRequest(this::onCloseRequest);
        // Báo server khi cửa sổ làm bài mất / lấy lại tiêu điểm (chuyển sang ứng dụng khác)
        stage.focusedProperty().addListener((obs, was, now) -> {
            if (examView != null && examView.isActive() && service != null) service.focusChanged(now);
        });
        showLogin();
        stage.show();
    }

    @Override
    public void stop() {
        if (service != null) service.logout();
    }

    // ------------------------------------------------------------ màn hình

    private void showLogin() {
        examView = null;
        loginView = new LoginView(config, this::doLogin);
        setScene(loginView.root(), 520, 520);
    }

    private void showWaiting() {
        Label title = new Label(exam.examName());
        title.getStyleClass().add("title");
        Label info = new Label(exam.questionCount() + " câu  •  " + exam.durationMinutes() + " phút");
        Label who = new Label("Thí sinh: " + me.fullName() + " (" + me.username() + ")");
        Label wait = new Label("Đang chờ giám thị bắt đầu kỳ thi...");
        waitingConn = new Label("● Đã kết nối");
        waitingConn.getStyleClass().add("ok");
        VBox box = new VBox(16, title, info, who, new ProgressIndicator(), wait, waitingConn);
        box.setAlignment(Pos.CENTER);
        box.setPadding(new Insets(30));
        setScene(box, 560, 420);
    }

    private void showExam() {
        String studentLabel = me.fullName() + " – " + me.username();
        examView = new ExamView(service, studentLabel, exam.examName());
        Scene scene = setScene(examView.root(), 1000, 660);
        examView.installShortcuts(scene);
    }

    private void showResult(SubmitResult r) {
        finished = true;
        if (examView != null) examView.stop();
        Label head = new Label(r.auto() ? "Hệ thống đã tự động nộp bài" : "Bạn đã nộp bài thành công");
        head.getStyleClass().add("title");
        Label score = new Label(String.format("%.2f", r.score()));
        score.getStyleClass().add("score");
        Label detail = new Label("Đúng " + r.correctCount() + "/" + r.totalQuestions() + " câu  •  thang điểm 10");
        Button exit = new Button("Thoát");
        exit.getStyleClass().add("primary");
        exit.setOnAction(e -> Platform.exit());
        VBox box = new VBox(18, head, score, detail, exit);
        box.setAlignment(Pos.CENTER);
        box.setPadding(new Insets(30));
        setScene(box, 520, 400);
    }

    private Scene setScene(Parent root, double w, double h) {
        Scene scene = new Scene(root, w, h);
        scene.getStylesheets().add(getClass().getResource(CSS).toExternalForm());
        stage.setScene(scene);
        return scene;
    }

    // ------------------------------------------------------------ đăng nhập (luồng nền)

    private void doLogin(String host, int port, String code, String password, String room) {
        pendingRoom = room;
        Thread t = new Thread(() -> {
            try {
                boolean sameUser = me != null && me.username().equalsIgnoreCase(code.trim());
                if (service == null || !service.isActive() || (loggedIn && !sameUser)) {
                    if (service != null) service.logout();
                    service = new ExamClientService();
                    service.addListener(this);
                    loggedIn = false;
                    service.connect(config.withHostPort(host, port));
                }
                if (!loggedIn) service.login(code, password);
                else service.joinRoom(room);
            } catch (IOException | RuntimeException e) {
                Platform.runLater(() -> loginView.showError("Không kết nối được máy chủ: " + e.getMessage()));
            }
        }, "login");
        t.setDaemon(true);
        t.start();
    }

    // ------------------------------------------------------------ sự kiện từ service (luồng mạng -> FX)

    @Override public void onLoggedIn(LoginOk info) {
        Platform.runLater(() -> {
            loggedIn = true;
            me = info;
            loginView.setBusy(true, "Đăng nhập thành công, đang vào phòng...");
            try {
                service.joinRoom(pendingRoom);
            } catch (IOException e) {
                loginView.showError(e.getMessage());
            }
        });
    }

    @Override public void onJoined(JoinOk info) {
        Platform.runLater(() -> {
            exam = info;
            if (info.status() == ExamStatus.OPEN) showWaiting();
            // RUNNING: server gửi ngay EXAM_STARTED sau JOIN_OK -> onExamStarted
        });
    }

    @Override public void onExamStarted(PaperDto paper) {
        Platform.runLater(() -> {
            if (examView == null) showExam();
            else {
                examView.refreshAll();
                if (!paper.answers().isEmpty()) examView.showNotice("✓ Đã khôi phục bài làm: " + paper.answers().size() + " câu đã lưu");
            }
        });
    }

    @Override public void onAnswerSaved(AnswerAck ack) {
        Platform.runLater(() -> { if (examView != null) examView.refreshStatus(); });
    }

    @Override public void onFlagSaved(FlagAck ack) {
        Platform.runLater(() -> { if (examView != null) examView.refreshStatus(); });
    }

    @Override public void onTimeSync(TimeSync sync) {
        if ("EXTENDED".equals(sync.reason())) {
            Platform.runLater(() -> { if (examView != null) examView.showNotice("⏰ Giám thị đã gia hạn thời gian làm bài."); });
        }
    }

    @Override public void onExamEnded(String reason) {
        Platform.runLater(() -> { if (examView != null) examView.onExamEnded(reason); });
    }

    @Override public void onSubmitted(SubmitResult result) {
        Platform.runLater(() -> showResult(result));
    }

    @Override public void onError(ErrorData e) {
        Platform.runLater(() -> {
            if (examView != null) examView.showError(e.message());
            else if (loginView != null && stage.getScene().getRoot() == loginView.root()) loginView.showError(e.message());
            else alert(Alert.AlertType.ERROR, e.message());
        });
    }

    @Override public void onKicked(String reason, String message) {
        Platform.runLater(() -> { if (examView != null) examView.showNotice("Máy chủ ngắt kết nối: " + message + ". Đang kết nối lại..."); });
    }

    @Override public void onReconnecting(int attempt, String reason) {
        Platform.runLater(() -> {
            if (waitingConn != null) {
                waitingConn.setText("● Mất kết nối – đang kết nối lại (lần " + attempt + ")...");
                waitingConn.getStyleClass().setAll("label", "warn");
            }
            if (examView != null && attempt == 1) {
                examView.showNotice("Mất kết nối tới máy chủ. Bạn vẫn có thể tiếp tục làm bài – đáp án sẽ được gửi khi có mạng.");
            }
        });
    }

    @Override public void onReconnected(int resent) {
        Platform.runLater(() -> {
            if (waitingConn != null) {
                waitingConn.setText("● Đã kết nối");
                waitingConn.getStyleClass().setAll("label", "ok");
            }
            if (examView != null) {
                examView.refreshAll();
                examView.showNotice("✓ Đã kết nối lại" + (resent > 0 ? ", đã gửi " + resent + " đáp án chưa lưu" : ""));
            }
        });
    }

    @Override public void onDisconnected(String reason) {
        Platform.runLater(() -> {
            if (finished) return;
            if (examView != null) examView.stop();
            boolean wasOnLogin = loginView != null && stage.getScene() != null && stage.getScene().getRoot() == loginView.root();
            loggedIn = false;
            service = null;
            if (wasOnLogin) {
                loginView.showError(reason);
            } else {
                alert(Alert.AlertType.WARNING, "Mất kết nối: " + reason + "\nHãy đăng nhập lại để tiếp tục.");
                showLogin();
            }
        });
    }

    // ------------------------------------------------------------ tiện ích

    private void onCloseRequest(WindowEvent e) {
        if (examView == null || finished || !examView.isActive()) return;
        Alert a = new Alert(Alert.AlertType.CONFIRMATION,
                "Bạn chưa nộp bài. Đóng cửa sổ sẽ KHÔNG nộp bài; đáp án đã lưu vẫn còn, "
                        + "bạn có thể đăng nhập lại để làm tiếp nếu còn giờ.\n\nVẫn đóng?",
                ButtonType.OK, ButtonType.CANCEL);
        a.setHeaderText("Thoát khi đang làm bài");
        Optional<ButtonType> r = a.showAndWait();
        if (r.isEmpty() || r.get() != ButtonType.OK) e.consume();
    }

    private void alert(Alert.AlertType type, String text) {
        Alert a = new Alert(type, text, ButtonType.OK);
        a.setHeaderText(null);
        a.show();
    }

    // Dùng cho kiểm thử giao diện tự động
    LoginView loginView()          { return loginView; }
    ExamView examView()            { return examView; }
    ExamClientService service()    { return service; }
    Stage stage()                  { return stage; }
}
