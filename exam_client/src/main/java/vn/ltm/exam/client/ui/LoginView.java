package vn.ltm.exam.client.ui;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import vn.ltm.exam.common.net.ConnectionConfig;

/** Màn hình đăng nhập của thí sinh: địa chỉ server, mã SV, mật khẩu, mã phòng. */
public class LoginView {

    /** Hành động khi bấm "Vào phòng thi". */
    public interface Submit {
        void login(String host, int port, String studentCode, String password, String roomCode);
    }

    private final VBox root = new VBox(14);
    private final TextField host = new TextField();
    private final TextField port = new TextField();
    private final TextField code = new TextField();
    private final PasswordField password = new PasswordField();
    private final TextField room = new TextField();
    private final Button enter = new Button("Vào phòng thi");
    private final Label status = new Label();

    public LoginView(ConnectionConfig cfg, Submit onSubmit) {
        root.getStyleClass().add("login");
        root.setPadding(new Insets(28));
        root.setAlignment(Pos.TOP_CENTER);

        Label title = new Label("THI TRẮC NGHIỆM TRỰC TUYẾN");
        title.getStyleClass().add("title");
        Label sub = new Label("Dành cho thí sinh");
        sub.getStyleClass().add("subtitle");

        host.setText(cfg.host());
        port.setText(String.valueOf(cfg.port()));
        code.setPromptText("VD: SV001");
        password.setPromptText("Mật khẩu");
        room.setPromptText("VD: P101");

        GridPane form = new GridPane();
        form.setHgap(10);
        form.setVgap(10);
        ColumnConstraints c0 = new ColumnConstraints(110);
        ColumnConstraints c1 = new ColumnConstraints();
        c1.setHgrow(Priority.ALWAYS);
        form.getColumnConstraints().addAll(c0, c1);
        int r = 0;
        form.addRow(r++, new Label("Máy chủ"), host);
        form.addRow(r++, new Label("Cổng"), port);
        form.addRow(r++, new Label("Mã sinh viên"), code);
        form.addRow(r++, new Label("Mật khẩu"), password);
        form.addRow(r, new Label("Mã phòng thi"), room);

        Label security = new Label(cfg.tls() ? "🔒 Kết nối được mã hóa TLS" : "⚠ Kết nối không mã hóa");
        security.getStyleClass().add(cfg.tls() ? "ok" : "warn");

        enter.setDefaultButton(true);
        enter.setMaxWidth(Double.MAX_VALUE);
        enter.getStyleClass().add("primary");
        enter.setOnAction(e -> {
            String err = validate();
            if (err != null) {
                showError(err);
                return;
            }
            setBusy(true, "Đang kết nối...");
            onSubmit.login(host.getText().trim(), Integer.parseInt(port.getText().trim()),
                    code.getText().trim(), password.getText(), room.getText().trim());
        });
        status.setWrapText(true);

        ImageView logo = new ImageView(new Image(getClass().getResource("/ui/logo.png").toExternalForm()));
        logo.setFitWidth(96);
        logo.setFitHeight(96);

        root.getChildren().addAll(logo, title, sub, form, security, enter, status);
    }

    private String validate() {
        if (host.getText().isBlank()) return "Nhập địa chỉ máy chủ";
        try {
            int p = Integer.parseInt(port.getText().trim());
            if (p < 1 || p > 65535) return "Cổng phải từ 1 đến 65535";
        } catch (NumberFormatException e) {
            return "Cổng phải là số";
        }
        if (code.getText().isBlank()) return "Nhập mã sinh viên";
        if (password.getText().isEmpty()) return "Nhập mật khẩu";
        if (room.getText().isBlank()) return "Nhập mã phòng thi";
        return null;
    }

    public void setBusy(boolean busy, String message) {
        enter.setDisable(busy);
        status.getStyleClass().removeAll("error");
        status.setText(message == null ? "" : message);
    }

    public void showError(String message) {
        enter.setDisable(false);
        status.getStyleClass().remove("error");
        status.getStyleClass().add("error");
        status.setText("✗ " + message);
    }

    public Parent root() {
        return root;
    }

    // Dùng cho kiểm thử giao diện tự động
    TextField codeField()     { return code; }
    PasswordField passField() { return password; }
    TextField roomField()     { return room; }
    Button enterButton()      { return enter; }
}
