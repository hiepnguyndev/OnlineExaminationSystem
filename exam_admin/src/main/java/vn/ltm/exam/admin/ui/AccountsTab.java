package vn.ltm.exam.admin.ui;

import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.SplitPane;
import javafx.scene.control.Tab;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Window;
import vn.ltm.exam.admin.csv.CsvFiles;
import vn.ltm.exam.admin.service.AdminService;
import vn.ltm.exam.common.dto.Dtos.ProctorDto;
import vn.ltm.exam.common.dto.Dtos.ProctorListResult;
import vn.ltm.exam.common.dto.Dtos.StudentDto;
import vn.ltm.exam.common.dto.Dtos.StudentListResult;

import java.io.File;
import java.io.IOException;

/** Tab tài khoản (chỉ quản trị): tạo giám thị; tạo / nhập danh sách thí sinh. */
class AccountsTab {
    final Tab tab = new Tab("Tài khoản");
    private final AdminService service;
    private final ObservableList<ProctorDto> proctors = FXCollections.observableArrayList();
    private final ObservableList<StudentDto> students = FXCollections.observableArrayList();
    private final TextField search = new TextField();
    private final Label studentCount = new Label();

    AccountsTab(AdminService service, Window owner) {
        this.service = service;
        tab.setClosable(false);

        // --- giám thị
        Label pTitle = new Label("Giám thị");
        pTitle.getStyleClass().add("h2");
        Button addProctor = new Button("+ Tạo giám thị");
        addProctor.getStyleClass().add("primary");
        addProctor.setOnAction(e -> Dialogs.proctor().ifPresent(
                r -> Ui.call(() -> service.createProctor(r.username(), r.fullName(), r.password()))));
        TableView<ProctorDto> pTable = new TableView<>(proctors);
        pTable.getColumns().add(Ui.col("Tên đăng nhập", ProctorDto::username, 130));
        pTable.getColumns().add(Ui.col("Họ tên", ProctorDto::fullName, 200));
        pTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
        pTable.setPlaceholder(new Label("Chưa có giám thị"));
        VBox left = new VBox(8, new HBox(10, pTitle, spacer(), addProctor), pTable);
        VBox.setVgrow(pTable, Priority.ALWAYS);
        left.setPadding(new Insets(10));

        // --- thí sinh
        Label sTitle = new Label("Thí sinh");
        sTitle.getStyleClass().add("h2");
        search.setPromptText("Tìm theo mã SV, họ tên hoặc lớp...");
        search.setPrefWidth(240);
        search.setOnAction(e -> refreshStudents());
        Button find = new Button("Tìm");
        find.setOnAction(e -> refreshStudents());
        Button add = new Button("+ Tạo thí sinh");
        add.getStyleClass().add("primary");
        add.setOnAction(e -> Dialogs.student().ifPresent(r -> Ui.call(
                () -> service.createStudent(r.studentCode(), r.fullName(), r.className(), r.password()))));
        Button importCsv = new Button("Nhập danh sách CSV...");
        importCsv.setOnAction(e -> importStudents(owner));
        Label hint = new Label("CSV: student_code,full_name,class_name[,password] – bỏ trống mật khẩu = server tự sinh");
        hint.getStyleClass().add("muted");
        TableView<StudentDto> sTable = new TableView<>(students);
        sTable.getColumns().add(Ui.col("Mã SV", StudentDto::studentCode, 90));
        sTable.getColumns().add(Ui.col("Họ tên", StudentDto::fullName, 200));
        sTable.getColumns().add(Ui.col("Lớp", s -> s.className() == null ? "" : s.className(), 110));
        sTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
        sTable.setPlaceholder(new Label("Chưa có thí sinh"));
        VBox right = new VBox(8, new HBox(10, sTitle, spacer(), search, find, add, importCsv), hint, sTable, studentCount);
        VBox.setVgrow(sTable, Priority.ALWAYS);
        right.setPadding(new Insets(10));

        SplitPane split = new SplitPane(left, right);
        split.setDividerPositions(0.34);
        tab.setContent(new BorderPane(split));
    }

    private static Region spacer() {
        Region r = new Region();
        HBox.setHgrow(r, Priority.ALWAYS);
        return r;
    }

    void refresh() {
        Ui.call(service::listProctors);
        refreshStudents();
    }

    void refreshStudents() {
        String k = search.getText().isBlank() ? null : search.getText().trim();
        Ui.call(() -> service.listStudents(k, null));
    }

    void setProctors(ProctorListResult r) {
        proctors.setAll(r.items());
    }

    void setStudents(StudentListResult r) {
        students.setAll(r.items());
        studentCount.setText("Tổng: " + r.total() + " thí sinh"
                + (r.items().size() < r.total() ? " (đang hiện " + r.items().size() + " – hãy tìm kiếm để thu hẹp)" : ""));
    }

    private void importStudents(Window owner) {
        FileChooser fc = new FileChooser();
        fc.setTitle("Chọn file CSV danh sách thí sinh");
        fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("CSV (UTF-8)", "*.csv"));
        File f = fc.showOpenDialog(owner);
        if (f == null) return;
        try {
            String text = CsvFiles.readText(f.toPath());
            Ui.call(() -> service.importStudents(text));
        } catch (IOException e) {
            Ui.error("Không đọc được file: " + e.getMessage());
        }
    }
}
