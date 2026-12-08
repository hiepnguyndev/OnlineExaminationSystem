package vn.ltm.exam.admin.ui;

import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Tab;
import javafx.scene.control.TableRow;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.stage.FileChooser;
import javafx.stage.Window;
import vn.ltm.exam.admin.csv.QuestionFiles;
import vn.ltm.exam.admin.service.AdminService;
import vn.ltm.exam.common.dto.Dtos.OptionAdminDto;
import vn.ltm.exam.common.dto.Dtos.QuestionAdminDto;
import vn.ltm.exam.common.dto.Dtos.QuestionListResult;
import vn.ltm.exam.common.util.Levels;

import java.io.File;
import java.io.IOException;

/** Tab quản lý ngân hàng câu hỏi: tìm kiếm, thêm, sửa, xóa, nhập CSV. */
class QuestionsTab {
    final Tab tab = new Tab("Ngân hàng câu hỏi");
    private final AdminService service;
    private final ObservableList<QuestionAdminDto> items = FXCollections.observableArrayList();
    private final TableView<QuestionAdminDto> table = new TableView<>(items);
    private final TextField search = new TextField();
    private final Label count = new Label();

    QuestionsTab(AdminService service, Window owner) {
        this.service = service;
        tab.setClosable(false);

        search.setPromptText("Tìm theo nội dung...");
        search.setPrefWidth(260);
        search.setOnAction(e -> refresh());
        Button find = new Button("Tìm");
        find.setOnAction(e -> refresh());
        Button add = new Button("+ Thêm");
        add.getStyleClass().add("primary");
        add.setOnAction(e -> Dialogs.question(null).ifPresent(req -> Ui.call(() -> service.saveQuestion(req))));
        Button edit = new Button("Sửa");
        edit.setOnAction(e -> editSelected());
        Button delete = new Button("Xóa");
        delete.getStyleClass().add("danger");
        delete.setOnAction(e -> {
            QuestionAdminDto q = table.getSelectionModel().getSelectedItem();
            if (q != null && Ui.confirm("Xóa câu hỏi #" + q.questionId() + "?",
                    "Câu hỏi sẽ không được rút vào kỳ thi mới. Kỳ thi cũ vẫn giữ nguyên.")) {
                Ui.call(() -> service.deleteQuestion(q.questionId()));
            }
        });
        Button importCsv = new Button("Nhập từ file...");
        importCsv.setOnAction(e -> importCsv(owner));
        edit.disableProperty().bind(table.getSelectionModel().selectedItemProperty().isNull());
        delete.disableProperty().bind(table.getSelectionModel().selectedItemProperty().isNull());

        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);
        HBox toolbar = new HBox(8, search, find, sp, add, edit, delete, importCsv);
        toolbar.setPadding(new Insets(10));

        table.getColumns().add(Ui.col("ID", q -> String.valueOf(q.questionId()), 60));
        table.getColumns().add(Ui.col("Nội dung", QuestionAdminDto::content, 430));
        table.getColumns().add(Ui.col("Chủ đề", q -> q.topic() == null ? "" : q.topic(), 110));
        table.getColumns().add(Ui.col("Mức độ", q -> Levels.label(q.level()), 90));
        table.getColumns().add(Ui.col("Số PA", q -> String.valueOf(q.options().size()), 60));
        table.getColumns().add(Ui.col("Đáp án đúng", QuestionsTab::correctText, 230));
        table.getColumns().get(0).setMaxWidth(70);   // ID
        table.getColumns().get(4).setMaxWidth(70);   // Số PA
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
        table.setPlaceholder(new Label("Chưa có câu hỏi"));
        table.setRowFactory(tv -> {
            TableRow<QuestionAdminDto> row = new TableRow<>();
            row.setOnMouseClicked(e -> { if (e.getClickCount() == 2 && !row.isEmpty()) editSelected(); });
            return row;
        });

        HBox bottom = new HBox(count);
        bottom.setPadding(new Insets(6, 10, 6, 10));
        BorderPane root = new BorderPane(table, toolbar, null, bottom, null);
        tab.setContent(root);
    }

    void setItems(QuestionListResult r) {
        items.setAll(r.items());
        count.setText("Tổng: " + r.total() + " câu" + (r.items().size() < r.total() ? " (đang hiện " + r.items().size() + ")" : ""));
    }

    void refresh() {
        Ui.call(() -> service.listQuestions(search.getText().isBlank() ? null : search.getText().trim(), null));
        Ui.call(service::listTopics);
    }

    private void editSelected() {
        QuestionAdminDto q = table.getSelectionModel().getSelectedItem();
        if (q != null) Dialogs.question(q).ifPresent(req -> Ui.call(() -> service.saveQuestion(req)));
    }

    private void importCsv(Window owner) {
        FileChooser fc = new FileChooser();
        fc.setTitle("Chọn file câu hỏi (CSV, Word, PDF, TXT)");
        fc.getExtensionFilters().addAll(
                new FileChooser.ExtensionFilter("Câu hỏi (*.csv, *.docx, *.pdf, *.txt)", "*.csv", "*.docx", "*.pdf", "*.txt"),
                new FileChooser.ExtensionFilter("CSV (UTF-8)", "*.csv"),
                new FileChooser.ExtensionFilter("Word", "*.docx"),
                new FileChooser.ExtensionFilter("PDF", "*.pdf"),
                new FileChooser.ExtensionFilter("Văn bản", "*.txt"));
        File f = fc.showOpenDialog(owner);
        if (f == null) return;
        try {
            QuestionFiles.Loaded l = QuestionFiles.load(f.toPath());
            if (l.questions() >= 0) {      // Word/PDF/TXT: cho giám thị xem trước trước khi nhập
                StringBuilder sb = new StringBuilder("Nhận dạng được " + l.questions() + " câu hỏi từ file " + l.kind() + ".");
                if (!l.problems().isEmpty()) {
                    sb.append("\n\n").append(l.problems().size()).append(" đoạn không nhận dạng được (sẽ bị bỏ qua):");
                    l.problems().stream().limit(10).forEach(p -> sb.append("\n• Dòng ").append(p.line()).append(": ").append(p.message()));
                }
                sb.append("\n\nNhập các câu này vào ngân hàng?");
                if (l.questions() == 0) {
                    Ui.error("Không nhận dạng được câu hỏi nào.\nĐịnh dạng cần: \"Câu 1: ...\", các dòng \"A. ...\" đến \"D. ...\", rồi \"Đáp án: B\".");
                    return;
                }
                if (!Ui.confirm("Xem trước nhập " + l.kind(), sb.toString())) return;
            }
            Ui.call(() -> service.importCsv(l.csv()));
        } catch (IOException e) {
            Ui.error("Không đọc được file: " + e.getMessage());
        }
    }

    private static String correctText(QuestionAdminDto q) {
        for (int i = 0; i < q.options().size(); i++) {
            OptionAdminDto o = q.options().get(i);
            if (o.correct()) return (char) ('A' + i) + ". " + o.content();
        }
        return "";
    }
}
