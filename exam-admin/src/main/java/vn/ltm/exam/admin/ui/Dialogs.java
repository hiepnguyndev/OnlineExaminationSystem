package vn.ltm.exam.admin.ui;

import javafx.event.ActionEvent;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.RadioButton;
import javafx.scene.control.Spinner;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import vn.ltm.exam.common.dto.Dtos.ExamCreateRequest;
import vn.ltm.exam.common.dto.Dtos.QuestionAdminDto;
import vn.ltm.exam.common.dto.Dtos.QuestionSaveRequest;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Hộp thoại nhập liệu. Chỉ kiểm tra cơ bản; server kiểm tra đầy đủ và báo lỗi lại. */
final class Dialogs {
    private static final int OPTION_ROWS = 6;

    private Dialogs() { }

    /** question == null: thêm mới. */
    static Optional<QuestionSaveRequest> question(QuestionAdminDto question) {
        Dialog<QuestionSaveRequest> d = new Dialog<>();
        d.setTitle(question == null ? "Thêm câu hỏi" : "Sửa câu hỏi #" + question.questionId());
        d.setHeaderText("Nhập nội dung, các phương án (A, B... để trống phương án thừa) và chọn đáp án đúng");
        d.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);

        TextArea content = new TextArea(question == null ? "" : question.content());
        content.setPrefRowCount(3);
        content.setWrapText(true);
        TextField topic = new TextField(question == null || question.topic() == null ? "" : question.topic());
        ToggleGroup correct = new ToggleGroup();
        List<TextField> options = new ArrayList<>();
        VBox optBox = new VBox(6);
        for (int i = 0; i < OPTION_ROWS; i++) {
            RadioButton rb = new RadioButton(String.valueOf((char) ('A' + i)));
            rb.setToggleGroup(correct);
            rb.setUserData(i);
            TextField tf = new TextField();
            HBox.setHgrow(tf, Priority.ALWAYS);
            if (question != null && i < question.options().size()) {
                tf.setText(question.options().get(i).content());
                if (question.options().get(i).correct()) rb.setSelected(true);
            }
            options.add(tf);
            optBox.getChildren().add(new HBox(8, rb, tf));
        }
        Label error = new Label();
        error.getStyleClass().add("error");
        Label hint = new Label("Chấm tròn = đáp án đúng");
        hint.getStyleClass().add("muted");

        VBox box = new VBox(8, new Label("Nội dung câu hỏi"), content, new Label("Chủ đề"), topic,
                new Label("Phương án"), hint, optBox, error);
        box.setPadding(new Insets(10));
        box.setPrefWidth(560);
        d.getDialogPane().setContent(box);

        Node ok = d.getDialogPane().lookupButton(ButtonType.OK);
        ok.addEventFilter(ActionEvent.ACTION, ev -> {
            String msg = null;
            int filled = (int) options.stream().filter(t -> !t.getText().isBlank()).count();
            int lastFilled = -1;
            for (int i = 0; i < options.size(); i++) if (!options.get(i).getText().isBlank()) lastFilled = i;
            if (content.getText().isBlank()) msg = "Nội dung không được trống";
            else if (filled < 2) msg = "Cần ít nhất 2 phương án";
            else if (filled != lastFilled + 1) msg = "Các phương án phải liền nhau từ A (không để trống xen giữa)";
            else if (correct.getSelectedToggle() == null) msg = "Chọn đáp án đúng";
            else if ((Integer) correct.getSelectedToggle().getUserData() >= filled) msg = "Đáp án đúng đang trỏ vào phương án trống";
            if (msg != null) {
                error.setText(msg);
                ev.consume();     // giữ hộp thoại mở
            }
        });
        d.setResultConverter(bt -> {
            if (bt != ButtonType.OK) return null;
            List<String> opts = new ArrayList<>();
            for (TextField t : options) if (!t.getText().isBlank()) opts.add(t.getText().trim());
            return new QuestionSaveRequest(question == null ? null : question.questionId(), content.getText().trim(),
                    topic.getText().trim(), opts, (Integer) correct.getSelectedToggle().getUserData());
        });
        return d.showAndWait();
    }

    static Optional<ExamCreateRequest> exam() {
        Dialog<ExamCreateRequest> d = new Dialog<>();
        d.setTitle("Tạo kỳ thi");
        d.setHeaderText("Câu hỏi được rút ngẫu nhiên từ ngân hàng khi tạo kỳ thi");
        d.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);

        TextField name = new TextField();
        name.setPromptText("VD: Giữa kỳ Lập trình mạng");
        TextField room = new TextField();
        room.setPromptText("VD: P201");
        Spinner<Integer> minutes = new Spinner<>(1, 600, 45);
        minutes.setEditable(true);
        Spinner<Integer> count = new Spinner<>(1, 500, 10);
        count.setEditable(true);
        TextField topic = new TextField();
        topic.setPromptText("Để trống = mọi chủ đề");
        CheckBox shuffle = new CheckBox("Xáo thứ tự câu hỏi và đáp án cho từng thí sinh");
        shuffle.setSelected(true);
        CheckBox late = new CheckBox("Cho phép vào muộn sau khi đã bắt đầu");
        late.setSelected(true);
        Label error = new Label();
        error.getStyleClass().add("error");

        GridPane g = new GridPane();
        g.setHgap(10);
        g.setVgap(10);
        g.setPadding(new Insets(10));
        int r = 0;
        g.addRow(r++, new Label("Tên kỳ thi"), name);
        g.addRow(r++, new Label("Mã phòng"), room);
        g.addRow(r++, new Label("Thời lượng (phút)"), minutes);
        g.addRow(r++, new Label("Số câu"), count);
        g.addRow(r++, new Label("Chủ đề"), topic);
        g.add(shuffle, 0, r++, 2, 1);
        g.add(late, 0, r++, 2, 1);
        g.add(error, 0, r, 2, 1);
        d.getDialogPane().setContent(g);

        d.getDialogPane().lookupButton(ButtonType.OK).addEventFilter(ActionEvent.ACTION, ev -> {
            if (name.getText().isBlank() || room.getText().isBlank()) {
                error.setText("Nhập tên kỳ thi và mã phòng");
                ev.consume();
            }
        });
        d.setResultConverter(bt -> bt != ButtonType.OK ? null : new ExamCreateRequest(name.getText().trim(),
                room.getText().trim(), minutes.getValue(), count.getValue(), shuffle.isSelected(), shuffle.isSelected(),
                late.isSelected(), topic.getText().isBlank() ? null : topic.getText().trim()));
        return d.showAndWait();
    }
}
