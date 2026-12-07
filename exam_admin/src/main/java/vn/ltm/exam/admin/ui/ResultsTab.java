package vn.ltm.exam.admin.ui;

import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Tab;
import javafx.scene.control.TableView;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Window;
import vn.ltm.exam.admin.csv.CsvFiles;
import vn.ltm.exam.admin.service.AdminService;
import vn.ltm.exam.common.dto.Dtos.ResultRow;
import vn.ltm.exam.common.dto.Dtos.Results;

import java.io.File;
import java.io.IOException;
import java.util.DoubleSummaryStatistics;
import java.util.Objects;
import java.util.function.Consumer;

/** Tab bảng điểm: xem kết quả, thống kê nhanh, xuất CSV. */
class ResultsTab {
    final Tab tab = new Tab("Bảng điểm");
    private final ObservableList<ResultRow> items = FXCollections.observableArrayList();
    private final TableView<ResultRow> table = new TableView<>(items);
    private final Label title = new Label("Chọn kỳ thi trong tab Kỳ thi rồi bấm \"Bảng điểm\"");
    private final Label stats = new Label();
    private final Button export = new Button("Xuất CSV...");
    private Results current;

    ResultsTab(AdminService service, Window owner, Consumer<String> info) {
        tab.setClosable(false);
        title.getStyleClass().add("h2");
        Button reload = new Button("Làm mới");
        reload.setOnAction(e -> { if (current != null) Ui.call(() -> service.results(current.examId())); });
        export.getStyleClass().add("primary");
        export.setDisable(true);
        export.setOnAction(e -> exportCsv(owner, info));

        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);
        HBox head = new HBox(10, new VBox(4, title, stats), sp, reload, export);
        head.setAlignment(Pos.CENTER_LEFT);
        head.setPadding(new Insets(10));

        table.getColumns().add(Ui.col("Mã SV", ResultRow::studentCode, 80));
        table.getColumns().add(Ui.col("Họ tên", ResultRow::fullName, 180));
        table.getColumns().add(Ui.col("Lớp", r -> r.className() == null ? "" : r.className(), 100));
        table.getColumns().add(Ui.col("Trạng thái", CsvFiles::statusText, 110));
        table.getColumns().add(Ui.col("Đúng", r -> r.correctCount() == null ? "" : r.correctCount() + "/" + r.totalQuestions(), 70));
        table.getColumns().add(Ui.col("Điểm", r -> r.score() == null ? "" : String.format("%.2f", r.score()), 70));
        table.getColumns().add(Ui.col("Nộp lúc", r -> Ui.time(r.submittedAt()), 130));
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
        table.setPlaceholder(new Label("Chưa có dữ liệu"));
        tab.setContent(new BorderPane(table, head, null, null, null));
    }

    void setResults(Results r) {
        current = r;
        title.setText("Bảng điểm: " + r.examName() + " (#" + r.examId() + ")");
        items.setAll(r.rows());
        DoubleSummaryStatistics st = r.rows().stream().map(ResultRow::score).filter(Objects::nonNull)
                .mapToDouble(Double::doubleValue).summaryStatistics();
        stats.setText(st.getCount() == 0 ? r.rows().size() + " thí sinh, chưa có bài được chấm"
                : String.format("%d thí sinh  •  %d đã chấm  •  TB %.2f  •  Cao nhất %.2f  •  Thấp nhất %.2f",
                r.rows().size(), st.getCount(), st.getAverage(), st.getMax(), st.getMin()));
        export.setDisable(r.rows().isEmpty());
    }

    private void exportCsv(Window owner, Consumer<String> info) {
        if (current == null) return;
        FileChooser fc = new FileChooser();
        fc.setTitle("Lưu bảng điểm");
        fc.setInitialFileName("bang-diem-" + current.examId() + ".csv");
        fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("CSV", "*.csv"));
        File f = fc.showSaveDialog(owner);
        if (f == null) return;
        try {
            int n = CsvFiles.exportResults(current, f.toPath());
            info.accept("Đã xuất " + n + " dòng ra " + f.getAbsolutePath());
        } catch (IOException e) {
            Ui.error("Không ghi được file: " + e.getMessage());
        }
    }
}
