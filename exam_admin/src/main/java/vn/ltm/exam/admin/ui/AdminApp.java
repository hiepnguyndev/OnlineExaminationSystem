package vn.ltm.exam.admin.ui;

import javafx.application.Application;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.util.StringConverter;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import vn.ltm.exam.admin.service.AdminListener;
import vn.ltm.exam.admin.service.AdminService;
import vn.ltm.exam.common.dto.Dtos.CsvImportResult;
import vn.ltm.exam.common.dto.Dtos.ErrorData;
import vn.ltm.exam.common.dto.Dtos.ExamDto;
import vn.ltm.exam.common.dto.Dtos.ExamUpdated;
import vn.ltm.exam.common.dto.Dtos.ImportError;
import vn.ltm.exam.common.dto.Dtos.LoginOk;
import vn.ltm.exam.common.dto.Dtos.MonitorSnapshot;
import vn.ltm.exam.common.dto.Dtos.MonitorUpdate;
import vn.ltm.exam.common.dto.Dtos.QuestionListResult;
import vn.ltm.exam.common.dto.Dtos.QuestionSaved;
import vn.ltm.exam.common.dto.Dtos.Results;
import vn.ltm.exam.common.dto.Dtos.AccountSaved;
import vn.ltm.exam.common.dto.Dtos.ProctorListResult;
import vn.ltm.exam.common.dto.Dtos.RoomAssignResult;
import vn.ltm.exam.common.dto.Dtos.SeriesDto;
import vn.ltm.exam.common.dto.Dtos.SeriesListResult;
import vn.ltm.exam.common.dto.Dtos.SeriesSaved;
import vn.ltm.exam.common.dto.Dtos.TopicListResult;
import vn.ltm.exam.common.dto.Dtos.TopicStat;
import vn.ltm.exam.common.dto.Dtos.StudentListResult;
import vn.ltm.exam.common.dto.Dtos.ViolationEvent;
import vn.ltm.exam.common.model.Enums.Role;
import vn.ltm.exam.common.net.ConnectionConfig;

import java.io.IOException;
import java.util.List;

/**
 * Ứng dụng JavaFX của giám thị: Đăng nhập -> 4 tab (Câu hỏi, Kỳ thi, Theo dõi, Bảng điểm).
 * Nhận sự kiện từ AdminService (luồng mạng) và chuyển sang luồng FX bằng Platform.runLater.
 */
public class AdminApp extends Application implements AdminListener {
    private static final String CSS = "/ui/admin.css";

    private Stage stage;
    private ConnectionConfig config;
    private ConnectionConfig adminConfig;
    private ConnectionConfig proctorConfig;
    private Role loginRole = Role.ADMIN;
    private AdminService service;
    private AccountsTab accounts;
    private AssignTab assign;
    private List<SeriesDto> seriesList = List.of();
    private List<TopicStat> topicList = List.of();
    private TabPane tabs;
    private QuestionsTab questions;
    private ExamsTab exams;
    private MonitorTab monitor;
    private ResultsTab results;
    private final Label statusBar = new Label("Sẵn sàng");
    private Label loginStatus;
    private Button loginBtn;
    private LoginOk me;
    private long wantMonitor = -1;     // kỳ thi vừa bấm "Theo dõi" -> chuyển tab khi có snapshot
    private long wantResults = -1;

    @Override
    public void start(Stage primary) {
        stage = primary;
        Parameters p = getParameters();
        String[] args = p == null ? new String[0] : p.getRaw().toArray(new String[0]);
        adminConfig = ConnectionConfig.load(args, Role.ADMIN);
        proctorConfig = ConnectionConfig.load(args, Role.PROCTOR);
        config = adminConfig;
        stage.setTitle("Thi trắc nghiệm – Quản trị / Giám thị");
        stage.getIcons().add(logoImage());
        showLogin();
        stage.show();
    }

    @Override
    public void stop() {
        if (service != null) service.close();
    }

    // ------------------------------------------------------------ đăng nhập

    private Image logoImage() {
        return new Image(getClass().getResource("/ui/logo.png").toExternalForm());
    }

    private void showLogin() {
        Label title = new Label("QUẢN TRỊ / GIÁM THỊ");
        title.getStyleClass().add("title");
        ComboBox<Role> roleBox = new ComboBox<>();
        roleBox.getItems().addAll(Role.ADMIN, Role.PROCTOR);
        roleBox.setValue(loginRole);
        roleBox.setConverter(new StringConverter<>() {
            @Override public String toString(Role r) { return r == Role.ADMIN ? "Quản trị (cổng 2203)" : "Giám thị (cổng 1702)"; }
            @Override public Role fromString(String s) { return null; }
        });
        ConnectionConfig shown = loginRole == Role.ADMIN ? adminConfig : proctorConfig;
        TextField host = new TextField(shown.host());
        TextField port = new TextField(String.valueOf(shown.port()));
        roleBox.valueProperty().addListener((o, a, b) -> {
            loginRole = b;
            ConnectionConfig c = b == Role.ADMIN ? adminConfig : proctorConfig;
            host.setText(c.host());
            port.setText(String.valueOf(c.port()));
        });
        TextField user = new TextField();
        PasswordField pass = new PasswordField();
        GridPane g = new GridPane();
        g.setHgap(10);
        g.setVgap(10);
        int r = 0;
        g.addRow(r++, new Label("Đăng nhập với tư cách"), roleBox);
        g.addRow(r++, new Label("Máy chủ"), host);
        g.addRow(r++, new Label("Cổng"), port);
        g.addRow(r++, new Label("Tài khoản"), user);
        g.addRow(r, new Label("Mật khẩu"), pass);
        Label sec = new Label(shown.tls() ? "🔒 Kết nối được mã hóa TLS" : "⚠ Kết nối không mã hóa");
        sec.getStyleClass().add(shown.tls() ? "ok" : "warn");
        loginBtn = new Button("Đăng nhập");
        loginBtn.getStyleClass().add("primary");
        loginBtn.setDefaultButton(true);
        loginStatus = new Label();
        loginStatus.setWrapText(true);
        loginBtn.setOnAction(e -> {
            int portNo;
            try {
                portNo = Integer.parseInt(port.getText().trim());
            } catch (NumberFormatException ex) {
                loginStatus.setText("✗ Cổng phải là số");
                return;
            }
            loginBtn.setDisable(true);
            loginStatus.setText("Đang kết nối...");
            config = loginRole == Role.ADMIN ? adminConfig : proctorConfig;
            doLogin(host.getText().trim(), portNo, user.getText().trim(), pass.getText());
        });
        ImageView logo = new ImageView(logoImage());
        logo.setFitWidth(96);
        logo.setFitHeight(96);
        VBox box = new VBox(14, logo, title, g, sec, loginBtn, loginStatus);
        box.setAlignment(Pos.TOP_CENTER);
        box.setPadding(new Insets(30));
        setScene(box, 500, 580);
    }

    private void doLogin(String host, int port, String user, String pass) {
        Thread t = new Thread(() -> {
            try {
                if (service == null || !service.isConnected()) {
                    service = new AdminService();
                    service.setRole(loginRole);
                    service.addListener(this);
                    service.connect(config.withHostPort(host, port));
                }
                service.login(user, pass);
            } catch (IOException | RuntimeException e) {
                service = null;
                Platform.runLater(() -> loginFailed("Không kết nối được máy chủ: " + e.getMessage()));
            }
        }, "admin-login");
        t.setDaemon(true);
        t.start();
    }

    private void loginFailed(String msg) {
        if (loginBtn != null) loginBtn.setDisable(false);
        if (loginStatus != null) loginStatus.setText("✗ " + msg);
    }

    // ------------------------------------------------------------ màn hình chính

    private void showMain() {
        boolean admin = me.role() == Role.ADMIN;
        exams = new ExamsTab(service, admin, () -> seriesList, () -> topicList, this::openMonitor, this::openResults);
        monitor = new MonitorTab(service);
        results = new ResultsTab(service, stage, this::info);
        tabs = new TabPane();
        tabs.getTabs().add(exams.tab);
        if (admin) {
            // Quản trị: kỳ thi/phòng, tài khoản, phân công, ngân hàng câu hỏi. Giám thị KHÔNG có ngân hàng câu hỏi.
            accounts = new AccountsTab(service, stage);
            assign = new AssignTab(service);
            questions = new QuestionsTab(service, stage);
            tabs.getTabs().addAll(accounts.tab, assign.tab, questions.tab);
        } else {
            accounts = null;
            assign = null;
            questions = null;
        }
        tabs.getTabs().addAll(monitor.tab, results.tab);
        Label who = new Label((admin ? "Quản trị: " : "Giám thị: ") + me.fullName() + (config.tls() ? "   🔒 TLS" : ""));
        HBox bar = new HBox(20, who, statusBar);
        bar.setPadding(new Insets(6, 10, 6, 10));
        bar.getStyleClass().add("statusbar");
        setScene(new BorderPane(tabs, null, null, bar, null), 1080, 680);
        exams.refresh();
        if (admin) {
            Ui.call(service::listSeries);
            Ui.call(service::listProctors);
            questions.refresh();
            accounts.refresh();
        }
    }

    private void openMonitor(long examId) {
        wantMonitor = examId;
        Ui.call(() -> service.monitor(examId));
    }

    private void openResults(long examId) {
        wantResults = examId;
        Ui.call(() -> service.results(examId));
    }

    private void info(String text) {
        statusBar.setText(text);
    }

    private Scene setScene(Parent root, double w, double h) {
        Scene scene = new Scene(root, w, h);
        scene.getStylesheets().add(getClass().getResource(CSS).toExternalForm());
        stage.setScene(scene);
        return scene;
    }

    // ------------------------------------------------------------ sự kiện từ server (luồng mạng -> FX)

    @Override public void onLoggedIn(LoginOk info) {
        Platform.runLater(() -> {
            me = info;
            showMain();
        });
    }

    @Override public void onExams(List<ExamDto> list) {
        Platform.runLater(() -> {
            if (exams != null) exams.setItems(list);
            if (assign != null) assign.setRooms(list);
        });
    }

    @Override public void onExamUpdated(ExamUpdated u) {
        Platform.runLater(() -> {
            info("Phòng thi #" + u.examId() + ": " + Ui.text(u.status())
                    + (u.endsAt() != null ? ", kết thúc lúc " + Ui.time(u.endsAt()) : ""));
            exams.refresh();
            exams.select(u.examId());
        });
    }

    @Override public void onQuestions(QuestionListResult r) {
        Platform.runLater(() -> { if (questions != null) questions.setItems(r); });
    }

    @Override public void onTopics(TopicListResult r) {
        Platform.runLater(() -> topicList = r.items());
    }

    @Override public void onQuestionSaved(QuestionSaved s) {
        Platform.runLater(() -> {
            String action = switch (s.action()) {
                case "CREATED" -> "Đã thêm";
                case "UPDATED" -> "Đã sửa";
                default -> "Đã xóa";
            };
            info(action + " câu hỏi #" + s.questionId());
            questions.refresh();
        });
    }

    @Override public void onImportResult(CsvImportResult r) {
        Platform.runLater(() -> {
            StringBuilder sb = new StringBuilder("Đã nhập " + r.imported() + " câu hỏi."
                    + (r.duplicates() > 0 ? " Bỏ qua " + r.duplicates() + " câu trùng." : ""));
            if (!r.errors().isEmpty()) {
                sb.append("\n\n").append(r.errors().size()).append(" dòng bị bỏ qua:");
                int shown = 0;
                for (ImportError e : r.errors()) {
                    if (shown++ == 15) {
                        sb.append("\n...");
                        break;
                    }
                    sb.append("\n• Dòng ").append(e.line()).append(": ").append(e.message());
                }
            }
            Alert a = new Alert(r.errors().isEmpty() ? Alert.AlertType.INFORMATION : Alert.AlertType.WARNING,
                    sb.toString(), ButtonType.OK);
            a.setHeaderText("Kết quả nhập CSV");
            a.show();
            info("Nhập CSV: " + r.imported() + " câu, " + r.errors().size() + " dòng lỗi");
            questions.refresh();
        });
    }

    @Override public void onMonitorSnapshot(MonitorSnapshot s) {
        Platform.runLater(() -> {
            // Chỉ hiển thị kỳ thi đang theo dõi (server vẫn có thể đẩy snapshot của kỳ thi theo dõi trước đó)
            if (s.examId() == wantMonitor) {
                monitor.setSnapshot(s);
                tabs.getSelectionModel().select(monitor.tab);
                wantMonitor = -1;
            } else if (s.examId() == monitor.examId()) {
                monitor.setSnapshot(s);
            }
        });
    }

    @Override public void onSeries(SeriesListResult r) {
        Platform.runLater(() -> seriesList = r.items());
    }

    @Override public void onSeriesSaved(SeriesSaved s) {
        Platform.runLater(() -> {
            info("Đã tạo kỳ thi \"" + s.name() + "\" – hãy tạo các phòng thi cho kỳ thi này");
            Ui.call(service::listSeries);
        });
    }

    @Override public void onProctors(ProctorListResult r) {
        Platform.runLater(() -> {
            if (accounts != null) accounts.setProctors(r);
            if (assign != null) assign.setProctors(r);
        });
    }

    @Override public void onStudents(StudentListResult r) {
        Platform.runLater(() -> { if (accounts != null) accounts.setStudents(r); });
    }

    @Override public void onAccountSaved(AccountSaved s) {
        Platform.runLater(() -> {
            info((s.kind().equals("PROCTOR") ? "Giám thị " : "Thí sinh ") + s.username()
                    + (s.action().equals("CREATED") ? " đã được tạo" : " đã được cập nhật"));
            if (s.issuedPassword() != null) {
                Ui.showPasswords(java.util.List.of(new vn.ltm.exam.common.dto.Dtos.Credential(s.username(), "", "", s.issuedPassword())));
            }
            if (accounts != null) accounts.refresh();
        });
    }

    @Override public void onStudentImport(CsvImportResult r) {
        Platform.runLater(() -> {
            if (r.issued() != null && !r.issued().isEmpty()) Ui.showPasswords(r.issued());
            StringBuilder sb = new StringBuilder(r.note() != null ? "Nhập thí sinh: " + r.note() + "."
                    : "Đã nhập/cập nhật " + r.imported() + " thí sinh.");
            if (!r.errors().isEmpty()) {
                sb.append("\n\n").append(r.errors().size()).append(" dòng bị bỏ qua:");
                int shown = 0;
                for (ImportError e : r.errors()) {
                    if (shown++ == 15) {
                        sb.append("\n...");
                        break;
                    }
                    sb.append("\n• Dòng ").append(e.line()).append(": ").append(e.message());
                }
            }
            Alert a = new Alert(r.errors().isEmpty() ? Alert.AlertType.INFORMATION : Alert.AlertType.WARNING,
                    sb.toString(), ButtonType.OK);
            a.setHeaderText("Kết quả nhập danh sách thí sinh");
            a.show();
            info("Nhập thí sinh: " + r.imported() + " thành công, " + r.errors().size() + " dòng lỗi");
            if (accounts != null) accounts.refresh();
        });
    }

    @Override public void onAssignment(RoomAssignResult r) {
        Platform.runLater(() -> {
            if (assign != null) assign.showAssignment(r);
            info("Phòng #" + r.examId() + ": " + r.proctors().size() + " giám thị, " + r.students().size() + " thí sinh");
        });
    }

    @Override public void onViolation(ViolationEvent v) {
        Platform.runLater(() -> { if (monitor != null) monitor.addViolation(v); });
    }

    @Override public void onMonitorUpdate(MonitorUpdate u) {
        Platform.runLater(() -> monitor.update(u));
    }

    @Override public void onResults(Results r) {
        Platform.runLater(() -> {
            results.setResults(r);
            if (r.examId() == wantResults) {
                tabs.getSelectionModel().select(results.tab);
                wantResults = -1;
            }
        });
    }

    @Override public void onError(ErrorData e) {
        Platform.runLater(() -> {
            if (me == null) loginFailed(e.message());
            else Ui.error(e.message());
        });
    }

    @Override public void onDisconnected(String reason) {
        Platform.runLater(() -> {
            if (service == null) return;
            service = null;
            if (me == null) {
                loginFailed(reason);
                return;
            }
            me = null;
            Ui.error("Mất kết nối tới máy chủ: " + reason + "\nHãy đăng nhập lại.");
            showLogin();
        });
    }

    // Dùng cho kiểm thử giao diện tự động
    Stage stage()             { return stage; }
    AdminService service()    { return service; }
    TabPane tabs()            { return tabs; }
    void testLogin(String host, int port, String user, String pass) { doLogin(host, port, user, pass); }
    void testMonitor(long id) { openMonitor(id); }
    void testResults(long id) { openResults(id); }
}
