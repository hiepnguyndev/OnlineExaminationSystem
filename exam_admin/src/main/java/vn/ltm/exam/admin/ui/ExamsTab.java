package vn.ltm.exam.admin.ui;

import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Tab;
import javafx.scene.control.TableView;
import javafx.scene.control.TextInputDialog;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import vn.ltm.exam.admin.service.AdminService;
import vn.ltm.exam.common.dto.Dtos.ExamDto;
import vn.ltm.exam.common.dto.Dtos.SeriesDto;
import vn.ltm.exam.common.dto.Dtos.TopicStat;
import vn.ltm.exam.common.model.Enums.ExamStatus;

import java.util.List;
import java.util.function.LongConsumer;
import java.util.function.Supplier;

/** Tab kỳ thi/phòng thi: tạo (quản trị), mở phòng, bắt đầu, gia hạn, kết thúc sớm, mở theo dõi / bảng điểm. */
class ExamsTab {
    final Tab tab = new Tab("Kỳ thi & phòng thi");
    private final AdminService service;
    private final ObservableList<ExamDto> items = FXCollections.observableArrayList();
    private final TableView<ExamDto> table = new TableView<>(items);
    private final Button open = new Button("Mở phòng");
    private final Button start = new Button("▶ Bắt đầu");
    private final Button extend = new Button("Gia hạn...");
    private final Button end = new Button("Kết thúc sớm");
    private final Button monitor = new Button("Theo dõi");
    private final Button results = new Button("Bảng điểm");

    /** @param admin true: được tạo kỳ thi/phòng thi (cổng quản trị); false: giám thị chỉ thấy phòng được phân công */
    ExamsTab(AdminService service, boolean admin, Supplier<List<SeriesDto>> series, Supplier<List<TopicStat>> topics,
             LongConsumer onMonitor, LongConsumer onResults) {
        this.service = service;
        tab.setClosable(false);

        Button newSeries = new Button("+ Kỳ thi");
        newSeries.setOnAction(e -> Dialogs.series().ifPresent(n -> Ui.call(() -> service.createSeries(n))));
        Button create = new Button("+ Phòng thi");
        create.getStyleClass().add("primary");
        create.setOnAction(e -> {
            if (series.get().isEmpty()) {
                Ui.error("Chưa có kỳ thi nào. Bấm \"+ Kỳ thi\" để tạo kỳ thi trước.");
                return;
            }
            ExamDto sel = table.getSelectionModel().getSelectedItem();
            Dialogs.exam(series.get(), sel == null ? null : sel.seriesId(), topics.get())
                    .ifPresent(req -> Ui.call(() -> service.createExam(req)));
        });
        Button reload = new Button("Làm mới");
        reload.setOnAction(e -> refresh());
        open.setOnAction(e -> withSelected(x -> Ui.call(() -> service.openExam(x.examId()))));
        start.getStyleClass().add("primary");
        start.setOnAction(e -> withSelected(x -> {
            if (Ui.confirm("Bắt đầu phòng thi \"" + x.name() + "\"?",
                    "Chỉ phòng này bắt đầu (các phòng khác của cùng kỳ thi không bị ảnh hưởng). Đề được phát cho thí sinh trong phòng và tính giờ "
                            + x.durationMinutes() + " phút.")) {
                Ui.call(() -> service.startExam(x.examId()));
            }
        }));
        extend.setOnAction(e -> withSelected(x -> askExtend(service, x.examId())));
        end.getStyleClass().add("danger");
        end.setOnAction(e -> withSelected(x -> {
            if (Ui.confirm("Kết thúc sớm phòng \"" + x.name() + "\"?", "Mọi bài đang làm sẽ được tự động nộp ngay.")) {
                Ui.call(() -> service.endExam(x.examId()));
            }
        }));
        monitor.setOnAction(e -> withSelected(x -> onMonitor.accept(x.examId())));
        results.setOnAction(e -> withSelected(x -> onResults.accept(x.examId())));

        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);
        HBox toolbar = new HBox(8);
        if (admin) toolbar.getChildren().addAll(newSeries, create);
        toolbar.getChildren().addAll(reload, sp, open, start, extend, end, monitor, results);
        toolbar.setPadding(new Insets(10));

        table.getColumns().add(Ui.col("ID", x -> String.valueOf(x.examId()), 50));
        table.getColumns().add(Ui.col("Kỳ thi", x -> x.seriesName() == null ? "" : x.seriesName(), 200));
        table.getColumns().add(Ui.col("Tên phòng thi", ExamDto::name, 200));
        table.getColumns().add(Ui.col("Mã phòng", ExamDto::roomCode, 80));
        table.getColumns().add(Ui.col("Trạng thái", x -> Ui.text(x.status()), 120));
        table.getColumns().add(Ui.col("Phút", x -> String.valueOf(x.durationMinutes()), 60));
        table.getColumns().add(Ui.col("Số câu", x -> String.valueOf(x.questionCount()), 70));
        table.getColumns().add(Ui.col("Bắt đầu", x -> Ui.time(x.startedAt()), 130));
        table.getColumns().add(Ui.col("Kết thúc", x -> Ui.time(x.endsAt()), 130));
        table.getColumns().get(0).setMaxWidth(60);   // ID
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
        table.setPlaceholder(new Label(admin ? "Chưa có phòng thi – tạo kỳ thi rồi tạo phòng thi" : "Bạn chưa được phân công phòng thi nào"));
        table.getSelectionModel().selectedItemProperty().addListener((o, a, b) -> updateButtons());

        tab.setContent(new BorderPane(table, toolbar, null, null, null));
        updateButtons();
    }

    static void askExtend(AdminService service, long examId) {
        TextInputDialog d = new TextInputDialog("5");
        d.setTitle("Gia hạn");
        d.setHeaderText("Gia hạn thêm bao nhiêu phút cho tất cả thí sinh?");
        d.setContentText("Số phút:");
        d.showAndWait().ifPresent(v -> {
            try {
                int m = Integer.parseInt(v.trim());
                Ui.call(() -> service.extendExam(examId, m));
            } catch (NumberFormatException ex) {
                Ui.error("Số phút phải là số nguyên");
            }
        });
    }

    /** Cập nhật danh sách, giữ nguyên dòng đang chọn. */
    void setItems(List<ExamDto> exams) {
        ExamDto sel = table.getSelectionModel().getSelectedItem();
        items.setAll(exams);
        if (sel != null) {
            for (ExamDto x : items) {
                if (x.examId() == sel.examId()) {
                    table.getSelectionModel().select(x);
                    break;
                }
            }
        }
        updateButtons();
    }

    void refresh() {
        Ui.call(service::listExams);
    }

    void select(long examId) {
        for (ExamDto x : items) if (x.examId() == examId) table.getSelectionModel().select(x);
    }

    private void updateButtons() {
        ExamDto x = table.getSelectionModel().getSelectedItem();
        ExamStatus s = x == null ? null : x.status();
        open.setDisable(s != ExamStatus.DRAFT);
        start.setDisable(s != ExamStatus.OPEN);
        extend.setDisable(s != ExamStatus.RUNNING);
        end.setDisable(s != ExamStatus.RUNNING);
        monitor.setDisable(s == null || s == ExamStatus.DRAFT);
        results.setDisable(s == null || s == ExamStatus.DRAFT);
    }

    private void withSelected(java.util.function.Consumer<ExamDto> action) {
        ExamDto x = table.getSelectionModel().getSelectedItem();
        if (x != null) action.accept(x);
    }
}
