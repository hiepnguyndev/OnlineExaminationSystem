package vn.ltm.exam.admin.ui;

import javafx.event.ActionEvent;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.PasswordField;
import javafx.util.StringConverter;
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
import vn.ltm.exam.common.dto.Dtos.ProctorCreateRequest;
import vn.ltm.exam.common.dto.Dtos.ProctorDto;
import vn.ltm.exam.common.dto.Dtos.RoomAssignRequest;
import vn.ltm.exam.common.dto.Dtos.SeriesDto;
import vn.ltm.exam.common.dto.Dtos.StudentCreateRequest;
import vn.ltm.exam.common.dto.Dtos.QuestionAdminDto;
import vn.ltm.exam.common.dto.Dtos.QuestionSaveRequest;
import vn.ltm.exam.common.dto.Dtos.TopicStat;
import vn.ltm.exam.common.util.Levels;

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
        ComboBox<String> level = new ComboBox<>();
        level.getItems().addAll(Levels.label(Levels.EASY), Levels.label(Levels.MEDIUM), Levels.label(Levels.HARD));
        level.getSelectionModel().select(question == null ? Levels.MEDIUM - 1 : question.level() - 1);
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
                new Label("Mức độ"), level, new Label("Phương án"), hint, optBox, error);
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
                    topic.getText().trim(), opts, (Integer) correct.getSelectedToggle().getUserData(),
                    level.getSelectionModel().getSelectedIndex() + 1);
        });
        return d.showAndWait();
    }

    static Optional<ExamCreateRequest> exam(List<SeriesDto> series, Long preselectSeries, List<TopicStat> topics) {
        Dialog<ExamCreateRequest> d = new Dialog<>();
        d.setTitle("Tạo phòng thi");
        d.setHeaderText("Mỗi phòng thi có giờ bắt đầu riêng; đề được rút ngẫu nhiên từ ngân hàng khi tạo phòng");
        d.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);

        TextField name = new TextField();
        name.setPromptText("VD: Phòng 201 – ca sáng");
        ComboBox<SeriesDto> seriesBox = new ComboBox<>();
        seriesBox.getItems().addAll(series);
        for (SeriesDto s : series) if (preselectSeries != null && s.seriesId() == preselectSeries) seriesBox.setValue(s);
        if (seriesBox.getValue() == null && !series.isEmpty()) seriesBox.setValue(series.get(0));
        seriesBox.setConverter(new StringConverter<>() {
            @Override public String toString(SeriesDto s) { return s == null ? "" : s.name(); }
            @Override public SeriesDto fromString(String s) { return null; }
        });
        seriesBox.setPrefWidth(260);
        TextField room = new TextField();
        room.setPromptText("VD: P201");
        Spinner<Integer> minutes = new Spinner<>(1, 600, 45);
        minutes.setEditable(true);
        Spinner<Integer> count = new Spinner<>(1, 500, 10);
        count.setEditable(true);
        String anyTopic = "Tất cả môn";
        ComboBox<String> topic = new ComboBox<>();
        topic.getItems().add(anyTopic);
        for (TopicStat t : topics) if (t.topic() != null) topic.getItems().add(t.topic());
        topic.setValue(anyTopic);
        Label available = new Label();
        available.getStyleClass().add("muted");
        Runnable showAvailable = () -> {
            int easy = 0, medium = 0, hard = 0;
            for (TopicStat t : topics) {
                if (!anyTopic.equals(topic.getValue()) && !topic.getValue().equals(t.topic())) continue;
                easy += t.easy();
                medium += t.medium();
                hard += t.hard();
            }
            available.setText("Đang có: " + easy + " dễ · " + medium + " trung bình · " + hard + " khó");
        };
        topic.setOnAction(e -> showAvailable.run());
        showAvailable.run();
        CheckBox byLevel = new CheckBox("Chia theo mức độ (Dễ / Trung bình / Khó)");
        List<Spinner<Integer>> levels = new ArrayList<>();
        HBox levelBox = new HBox(8);
        for (int i = 0; i < 3; i++) {
            Spinner<Integer> sp = new Spinner<>(0, 500, 0);
            sp.setEditable(true);
            sp.setPrefWidth(75);
            sp.disableProperty().bind(byLevel.selectedProperty().not());
            levels.add(sp);
            levelBox.getChildren().add(sp);
        }
        Runnable split = () -> {
            int[] parts = Levels.splitEvenly(count.getValue());
            for (int i = 0; i < 3; i++) levels.get(i).getValueFactory().setValue(parts[i]);
        };
        byLevel.setOnAction(e -> split.run());
        count.valueProperty().addListener((o, a, b) -> { if (byLevel.isSelected()) split.run(); });
        CheckBox shuffle = new CheckBox("Xáo thứ tự câu hỏi và đáp án cho từng thí sinh");
        shuffle.setSelected(true);
        CheckBox late = new CheckBox("Cho phép vào muộn (tối đa 15 phút sau khi bắt đầu)");
        late.setSelected(true);
        Label error = new Label();
        error.getStyleClass().add("error");

        GridPane g = new GridPane();
        g.setHgap(10);
        g.setVgap(10);
        g.setPadding(new Insets(10));
        int r = 0;
        g.addRow(r++, new Label("Kỳ thi"), seriesBox);
        g.addRow(r++, new Label("Tên phòng thi"), name);
        g.addRow(r++, new Label("Mã phòng"), room);
        g.addRow(r++, new Label("Thời lượng (phút)"), minutes);
        g.addRow(r++, new Label("Số câu"), count);
        g.addRow(r++, new Label("Môn / chủ đề"), topic);
        g.add(available, 1, r++);
        g.add(byLevel, 0, r++, 2, 1);
        g.addRow(r++, new Label("Dễ / TB / Khó"), levelBox);
        g.add(shuffle, 0, r++, 2, 1);
        g.add(late, 0, r++, 2, 1);
        g.add(error, 0, r, 2, 1);
        d.getDialogPane().setContent(g);

        d.getDialogPane().lookupButton(ButtonType.OK).addEventFilter(ActionEvent.ACTION, ev -> {
            if (name.getText().isBlank() || room.getText().isBlank()) {
                error.setText("Nhập tên phòng thi và mã phòng");
                ev.consume();
            } else if (seriesBox.getValue() == null) {
                error.setText("Hãy tạo kỳ thi trước rồi chọn kỳ thi cho phòng");
                ev.consume();
            }
        });
        d.setResultConverter(bt -> bt != ButtonType.OK ? null : new ExamCreateRequest(name.getText().trim(),
                room.getText().trim(), minutes.getValue(), count.getValue(), shuffle.isSelected(), shuffle.isSelected(),
                late.isSelected(), anyTopic.equals(topic.getValue()) ? null : topic.getValue(),
                seriesBox.getValue().seriesId(),
                byLevel.isSelected() ? levels.get(0).getValue() : null,
                byLevel.isSelected() ? levels.get(1).getValue() : null,
                byLevel.isSelected() ? levels.get(2).getValue() : null, null, null, null));
        return d.showAndWait();
    }

    static Optional<String> series() {
        javafx.scene.control.TextInputDialog d = new javafx.scene.control.TextInputDialog();
        d.setTitle("Tạo kỳ thi");
        d.setHeaderText("Kỳ thi là nhóm các phòng thi, VD: \"Cuối kỳ Lập trình mạng – HK1\"");
        d.setContentText("Tên kỳ thi:");
        return d.showAndWait().map(String::trim).filter(x -> !x.isEmpty());
    }

    static Optional<ProctorCreateRequest> proctor() {
        Dialog<ProctorCreateRequest> d = new Dialog<>();
        d.setTitle("Tạo tài khoản giám thị");
        d.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        TextField user = new TextField();
        user.setPromptText("VD: giamthi2");
        TextField name = new TextField();
        PasswordField pass = new PasswordField();
        pass.setPromptText("Tối thiểu 6 ký tự");
        Label error = new Label();
        error.getStyleClass().add("error");
        GridPane g = grid();
        g.addRow(0, new Label("Tên đăng nhập"), user);
        g.addRow(1, new Label("Họ tên"), name);
        g.addRow(2, new Label("Mật khẩu"), pass);
        g.add(error, 0, 3, 2, 1);
        d.getDialogPane().setContent(g);
        d.getDialogPane().lookupButton(ButtonType.OK).addEventFilter(ActionEvent.ACTION, ev -> {
            String msg = user.getText().isBlank() || name.getText().isBlank() ? "Nhập tên đăng nhập và họ tên"
                    : pass.getText().length() < 6 ? "Mật khẩu tối thiểu 6 ký tự" : null;
            if (msg != null) {
                error.setText(msg);
                ev.consume();
            }
        });
        d.setResultConverter(bt -> bt != ButtonType.OK ? null
                : new ProctorCreateRequest(user.getText().trim(), name.getText().trim(), pass.getText()));
        return d.showAndWait();
    }

    static Optional<StudentCreateRequest> student() {
        Dialog<StudentCreateRequest> d = new Dialog<>();
        d.setTitle("Tạo / cập nhật thí sinh");
        d.setHeaderText("Mã SV đã tồn tại thì cập nhật họ tên, lớp (và mật khẩu nếu nhập)");
        d.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        TextField code = new TextField();
        TextField name = new TextField();
        TextField cls = new TextField();
        PasswordField pass = new PasswordField();
        pass.setPromptText("Để trống = tự sinh (SV mới) / giữ nguyên (SV cũ)");
        Label error = new Label();
        error.getStyleClass().add("error");
        GridPane g = grid();
        g.addRow(0, new Label("Mã sinh viên"), code);
        g.addRow(1, new Label("Họ tên"), name);
        g.addRow(2, new Label("Lớp"), cls);
        g.addRow(3, new Label("Mật khẩu"), pass);
        g.add(error, 0, 4, 2, 1);
        d.getDialogPane().setContent(g);
        d.getDialogPane().lookupButton(ButtonType.OK).addEventFilter(ActionEvent.ACTION, ev -> {
            String msg = code.getText().isBlank() || name.getText().isBlank() ? "Nhập mã sinh viên và họ tên"
                    : !pass.getText().isEmpty() && pass.getText().length() < 6 ? "Mật khẩu tối thiểu 6 ký tự" : null;
            if (msg != null) {
                error.setText(msg);
                ev.consume();
            }
        });
        d.setResultConverter(bt -> bt != ButtonType.OK ? null : new StudentCreateRequest(code.getText().trim(),
                name.getText().trim(), cls.getText().trim(), pass.getText()));
        return d.showAndWait();
    }

    /** Chọn giám thị phụ trách phòng (thay thế danh sách cũ). */
    static Optional<List<Long>> pickProctors(List<ProctorDto> all, List<ProctorDto> current) {
        Dialog<List<Long>> d = new Dialog<>();
        d.setTitle("Phân công giám thị");
        d.setHeaderText("Chọn các giám thị được vào giám sát phòng này");
        d.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        VBox box = new VBox(6);
        List<CheckBox> checks = new ArrayList<>();
        for (ProctorDto p : all) {
            CheckBox cb = new CheckBox(p.fullName() + "  (" + p.username() + ")");
            cb.setUserData(p.proctorId());
            cb.setSelected(current.stream().anyMatch(c -> c.proctorId() == p.proctorId()));
            checks.add(cb);
            box.getChildren().add(cb);
        }
        if (all.isEmpty()) box.getChildren().add(new Label("Chưa có giám thị nào – hãy tạo ở tab Tài khoản"));
        box.setPadding(new Insets(10));
        javafx.scene.control.ScrollPane sp = new javafx.scene.control.ScrollPane(box);
        sp.setPrefSize(380, 280);
        d.getDialogPane().setContent(sp);
        d.setResultConverter(bt -> {
            if (bt != ButtonType.OK) return null;
            List<Long> ids = new ArrayList<>();
            for (CheckBox cb : checks) if (cb.isSelected()) ids.add((Long) cb.getUserData());
            return ids;
        });
        return d.showAndWait();
    }

    /** Thêm thí sinh vào phòng theo danh sách mã SV và/hoặc theo lớp. */
    static Optional<RoomAssignRequest> assignStudents(long examId) {
        Dialog<RoomAssignRequest> d = new Dialog<>();
        d.setTitle("Phân thí sinh vào phòng");
        d.setHeaderText("Nhập mã sinh viên (cách nhau bằng dấu phẩy, khoảng trắng hoặc xuống dòng) và/hoặc tên lớp");
        d.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        TextArea codes = new TextArea();
        codes.setPrefRowCount(6);
        codes.setPromptText("SV001, SV002\nSV003");
        TextField cls = new TextField();
        cls.setPromptText("VD: DHTI15A1 (thêm cả lớp)");
        CheckBox replace = new CheckBox("Thay thế danh sách cũ (chỉ khi phòng chưa bắt đầu; thí sinh đã vào thi được giữ lại)");
        replace.setWrapText(true);
        Label error = new Label();
        error.getStyleClass().add("error");
        VBox box = new VBox(8, new Label("Mã sinh viên"), codes, new Label("Lớp"), cls, replace, error);
        box.setPadding(new Insets(10));
        box.setPrefWidth(480);
        d.getDialogPane().setContent(box);
        d.getDialogPane().lookupButton(ButtonType.OK).addEventFilter(ActionEvent.ACTION, ev -> {
            if (codes.getText().isBlank() && cls.getText().isBlank() && !replace.isSelected()) {
                error.setText("Nhập mã sinh viên hoặc tên lớp");
                ev.consume();
            }
        });
        d.setResultConverter(bt -> {
            if (bt != ButtonType.OK) return null;
            List<String> list = new ArrayList<>();
            for (String c : codes.getText().split("[\\s,;]+")) if (!c.isBlank()) list.add(c.trim());
            return new RoomAssignRequest(examId, null, list, cls.getText().isBlank() ? null : cls.getText().trim(),
                    replace.isSelected());
        });
        return d.showAndWait();
    }

    private static GridPane grid() {
        GridPane g = new GridPane();
        g.setHgap(10);
        g.setVgap(10);
        g.setPadding(new Insets(10));
        return g;
    }
}
