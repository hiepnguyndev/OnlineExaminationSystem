package vn.ltm.exam.admin.ui;

import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.SplitPane;
import javafx.scene.control.Tab;
import javafx.scene.control.TableView;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;
import vn.ltm.exam.admin.service.AdminService;
import vn.ltm.exam.common.dto.Dtos.ExamDto;
import vn.ltm.exam.common.dto.Dtos.ProctorDto;
import vn.ltm.exam.common.dto.Dtos.ProctorListResult;
import vn.ltm.exam.common.dto.Dtos.RoomAssignRequest;
import vn.ltm.exam.common.dto.Dtos.RoomAssignResult;
import vn.ltm.exam.common.dto.Dtos.StudentDto;

import java.util.List;

/** Tab phân công (chỉ quản trị): chọn phòng thi -> chọn giám thị phụ trách và thí sinh dự thi. */
class AssignTab {
    final Tab tab = new Tab("Phân công phòng thi");
    private final AdminService service;
    private final ComboBox<ExamDto> rooms = new ComboBox<>();
    private final ObservableList<ProctorDto> assignedProctors = FXCollections.observableArrayList();
    private final ObservableList<StudentDto> assignedStudents = FXCollections.observableArrayList();
    private final Label studentCount = new Label();
    private List<ProctorDto> allProctors = List.of();
    private final Button pickProctors = new Button("Chọn giám thị...");
    private final Button addStudents = new Button("+ Thêm thí sinh...");

    AssignTab(AdminService service) {
        this.service = service;
        tab.setClosable(false);

        rooms.setPrefWidth(420);
        rooms.setPromptText("Chọn phòng thi");
        rooms.setConverter(new StringConverter<>() {
            @Override public String toString(ExamDto x) {
                return x == null ? "" : (x.seriesName() == null ? "" : x.seriesName() + " › ") + x.name() + " (" + x.roomCode() + ")";
            }
            @Override public ExamDto fromString(String s) { return null; }
        });
        rooms.valueProperty().addListener((o, a, b) -> load());
        Button reload = new Button("Làm mới");
        reload.setOnAction(e -> load());
        HBox top = new HBox(10, new Label("Phòng thi:"), rooms, reload);
        top.setPadding(new Insets(10));

        pickProctors.setOnAction(e -> {
            ExamDto x = rooms.getValue();
            if (x == null) return;
            Dialogs.pickProctors(allProctors, assignedProctors).ifPresent(ids -> Ui.call(
                    () -> service.assign(new RoomAssignRequest(x.examId(), ids, null, null, false))));
        });
        addStudents.setOnAction(e -> {
            ExamDto x = rooms.getValue();
            if (x == null) return;
            Dialogs.assignStudents(x.examId()).ifPresent(req -> Ui.call(() -> service.assign(req)));
        });
        pickProctors.setDisable(true);
        addStudents.setDisable(true);

        Label pTitle = new Label("Giám thị phụ trách");
        pTitle.getStyleClass().add("h2");
        ListView<ProctorDto> pList = new ListView<>(assignedProctors);
        pList.setCellFactory(lv -> new javafx.scene.control.ListCell<>() {
            @Override protected void updateItem(ProctorDto p, boolean empty) {
                super.updateItem(p, empty);
                setText(empty || p == null ? null : p.fullName() + "  (" + p.username() + ")");
            }
        });
        pList.setPlaceholder(new Label("Chưa phân giám thị – giám thị sẽ không thấy phòng này"));
        VBox left = new VBox(8, new HBox(10, pTitle, spacer(), pickProctors), pList);
        VBox.setVgrow(pList, Priority.ALWAYS);
        left.setPadding(new Insets(10));

        Label sTitle = new Label("Thí sinh trong phòng");
        sTitle.getStyleClass().add("h2");
        TableView<StudentDto> sTable = new TableView<>(assignedStudents);
        sTable.getColumns().add(Ui.col("Mã SV", StudentDto::studentCode, 90));
        sTable.getColumns().add(Ui.col("Họ tên", StudentDto::fullName, 200));
        sTable.getColumns().add(Ui.col("Lớp", s -> s.className() == null ? "" : s.className(), 110));
        sTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
        sTable.setPlaceholder(new Label("Chưa có thí sinh – thí sinh chỉ vào được phòng đã được phân"));
        VBox right = new VBox(8, new HBox(10, sTitle, spacer(), addStudents), sTable, studentCount);
        VBox.setVgrow(sTable, Priority.ALWAYS);
        right.setPadding(new Insets(10));

        SplitPane split = new SplitPane(left, right);
        split.setDividerPositions(0.38);
        tab.setContent(new BorderPane(split, top, null, null, null));
    }

    private static Region spacer() {
        Region r = new Region();
        HBox.setHgrow(r, Priority.ALWAYS);
        return r;
    }

    void setRooms(List<ExamDto> exams) {
        ExamDto sel = rooms.getValue();
        rooms.getItems().setAll(exams);
        if (sel != null) {
            for (ExamDto x : exams) {
                if (x.examId() == sel.examId()) {
                    rooms.setValue(x);
                    return;
                }
            }
            rooms.setValue(null);
            assignedProctors.clear();
            assignedStudents.clear();
        }
    }

    void setProctors(ProctorListResult r) {
        allProctors = r.items();
    }

    void showAssignment(RoomAssignResult r) {
        ExamDto x = rooms.getValue();
        if (x == null || x.examId() != r.examId()) return;
        assignedProctors.setAll(r.proctors());
        assignedStudents.setAll(r.students());
        studentCount.setText("Tổng: " + r.students().size() + " thí sinh");
    }

    private void load() {
        ExamDto x = rooms.getValue();
        pickProctors.setDisable(x == null);
        addStudents.setDisable(x == null);
        if (x == null) return;
        Ui.call(() -> service.getAssignment(x.examId()));
        Ui.call(service::listProctors);
    }
}
