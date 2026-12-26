package vn.ltm.exam.admin.ui;

import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonType;
import javafx.scene.control.TableColumn;
import vn.ltm.exam.common.model.Enums.AttemptStatus;
import vn.ltm.exam.common.model.Enums.ExamStatus;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Optional;
import java.util.function.Function;

/** Tiện ích giao diện dùng chung cho các tab của giám thị. */
final class Ui {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss dd/MM").withZone(ZoneId.systemDefault());

    private Ui() { }

    static <T> TableColumn<T, String> col(String title, Function<T, String> value, double width) {
        TableColumn<T, String> c = new TableColumn<>(title);
        c.setCellValueFactory(cd -> new ReadOnlyStringWrapper(value.apply(cd.getValue())));
        c.setPrefWidth(width);
        return c;
    }

    static String time(Long epochMs) {
        return epochMs == null ? "" : TIME.format(Instant.ofEpochMilli(epochMs));
    }

    static String mmss(long seconds) {
        long s = Math.max(0, seconds);
        return String.format("%02d:%02d", s / 60, s % 60);
    }

    static String text(ExamStatus s) {
        return switch (s) {
            case DRAFT -> "Nháp";
            case OPEN -> "Đang mở phòng";
            case RUNNING -> "Đang thi";
            case ENDED -> "Đã kết thúc";
        };
    }

    static String text(AttemptStatus s) {
        return switch (s) {
            case WAITING -> "Đang chờ";
            case IN_PROGRESS -> "Đang làm";
            case SUBMITTED -> "Đã nộp";
            case AUTO_SUBMITTED -> "Tự động nộp";
        };
    }

    /** Thao tác mạng có thể ném IOException (mất kết nối). */
    @FunctionalInterface
    interface NetAction {
        void run() throws java.io.IOException;
    }

    static void call(NetAction action) {
        try {
            action.run();
        } catch (java.io.IOException e) {
            error("Lỗi kết nối: " + e.getMessage());
        }
    }

    static void error(String message) {
        Alert a = new Alert(Alert.AlertType.ERROR, message, ButtonType.OK);
        a.setHeaderText(null);
        a.setTitle("Lỗi");
        a.show();
    }

    /** Mật khẩu server vừa sinh chỉ hiện đúng một lần: dạng CSV để chép sang Excel. */
    static void showPasswords(java.util.List<vn.ltm.exam.common.dto.Dtos.Credential> list) {
        StringBuilder sb = new StringBuilder("ma_dang_nhap,ho_ten,lop,mat_khau\n");
        for (var c : list) {
            sb.append(c.username()).append(',').append(c.fullName()).append(',')
                    .append(c.className() == null ? "" : c.className()).append(',').append(c.password()).append('\n');
        }
        javafx.scene.control.TextArea area = new javafx.scene.control.TextArea(sb.toString());
        area.setEditable(false);
        Alert a = new Alert(Alert.AlertType.INFORMATION, "", ButtonType.OK);
        a.setTitle("Mật khẩu vừa cấp");
        a.setHeaderText("Chép lại ngay: mật khẩu chỉ hiện một lần này (" + list.size() + " tài khoản)");
        a.getDialogPane().setContent(area);
        a.show();
    }

    static boolean confirm(String header, String message) {
        Alert a = new Alert(Alert.AlertType.CONFIRMATION, message, ButtonType.OK, ButtonType.CANCEL);
        a.setHeaderText(header);
        Optional<ButtonType> r = a.showAndWait();
        return r.isPresent() && r.get() == ButtonType.OK;
    }
}
