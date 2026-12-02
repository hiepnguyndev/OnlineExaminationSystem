package vn.ltm.exam.admin.ui;

import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Tab;
import javafx.scene.control.TableRow;
import javafx.scene.control.TableView;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.util.Duration;
import vn.ltm.exam.admin.service.AdminService;
import vn.ltm.exam.common.dto.Dtos.MonitorSnapshot;
import vn.ltm.exam.common.dto.Dtos.MonitorUpdate;
import vn.ltm.exam.common.dto.Dtos.StudentProgress;
import vn.ltm.exam.common.model.Enums.AttemptStatus;
import vn.ltm.exam.common.model.Enums.ExamStatus;

/**
 * Tab theo dõi thời gian thực: nhận MONITOR_SNAPSHOT (toàn bộ) và MONITOR_UPDATE (từng thí sinh, tối đa 1 lần/giây).
 * Đồng hồ tính theo giờ server (bù độ lệch bằng serverTime trong snapshot).
 */
class MonitorTab {
    final Tab tab = new Tab("Theo dõi");
    private final ObservableList<StudentProgress> items = FXCollections.observableArrayList();
    private final TableView<StudentProgress> table = new TableView<>(items);
    private final Label title = new Label("Chưa chọn kỳ thi – vào tab Kỳ thi, chọn kỳ thi và bấm \"Theo dõi\"");
    private final Label status = new Label();
    private final Label clock = new Label();
    private final Label summary = new Label();
    private final Button extend = new Button("Gia hạn...");
    private final Button end = new Button("Kết thúc sớm");

    private long examId = -1;
    private ExamStatus examStatus;
    private Long endsAt;
    private long serverOffsetMs;

    MonitorTab(AdminService service) {
        tab.setClosable(false);
        title.getStyleClass().add("h2");
        clock.getStyleClass().add("clock");
        extend.setOnAction(e -> { if (examId > 0) ExamsTab.askExtend(service, examId); });
        end.getStyleClass().add("danger");
        end.setOnAction(e -> {
            if (examId > 0 && Ui.confirm("Kết thúc sớm kỳ thi?", "Mọi bài đang làm sẽ được tự động nộp ngay.")) {
                Ui.call(() -> service.endExam(examId));
            }
        });

        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);
        HBox head = new HBox(14, new VBox(4, title, status), sp, clock, extend, end);
        head.setAlignment(Pos.CENTER_LEFT);
        head.setPadding(new Insets(10));

        table.getColumns().add(Ui.col("Mã SV", StudentProgress::studentCode, 80));
        table.getColumns().add(Ui.col("Họ tên", StudentProgress::fullName, 170));
        table.getColumns().add(Ui.col("Kết nối", p -> p.online() ? "● Online" : "○ Offline", 90));
        table.getColumns().add(Ui.col("Trạng thái", p -> Ui.text(p.attemptStatus()), 110));
        table.getColumns().add(Ui.col("Tiến độ", p -> p.answered() + "/" + p.total()
                + "  (" + (p.total() == 0 ? 0 : p.answered() * 100 / p.total()) + "%)", 110));
        table.getColumns().add(Ui.col("Đánh dấu", p -> String.valueOf(p.flagged()), 80));
        table.getColumns().add(Ui.col("Mất tiêu điểm", p -> p.focusLost() == 0 ? "" : p.focusLost() + " lần", 110));
        table.getColumns().add(Ui.col("Điểm", p -> p.score() == null ? "" : String.format("%.2f", p.score()), 70));
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
        table.setPlaceholder(new Label("Chưa có thí sinh vào phòng"));
        // Tô màu dòng: offline (đỏ nhạt), đã nộp (xanh), có mất tiêu điểm (cam)
        table.setRowFactory(tv -> new TableRow<>() {
            @Override
            protected void updateItem(StudentProgress p, boolean empty) {
                super.updateItem(p, empty);
                getStyleClass().removeAll("row-offline", "row-done", "row-focus");
                if (empty || p == null) return;
                if (p.attemptStatus() == AttemptStatus.SUBMITTED || p.attemptStatus() == AttemptStatus.AUTO_SUBMITTED) {
                    getStyleClass().add("row-done");
                } else if (!p.online()) {
                    getStyleClass().add("row-offline");
                } else if (p.focusLost() > 0) {
                    getStyleClass().add("row-focus");
                }
            }
        });

        HBox bottom = new HBox(summary);
        bottom.setPadding(new Insets(6, 10, 6, 10));
        tab.setContent(new BorderPane(table, head, null, bottom, null));

        Timeline t = new Timeline(new KeyFrame(Duration.seconds(1), e -> tick()));
        t.setCycleCount(Timeline.INDEFINITE);
        t.play();
        updateButtons();
    }

    long examId() {
        return examId;
    }

    void setSnapshot(MonitorSnapshot s) {
        examId = s.examId();
        examStatus = s.status();
        endsAt = s.endsAt();
        serverOffsetMs = s.serverTime() - System.currentTimeMillis();
        title.setText("Kỳ thi #" + s.examId() + ": " + s.examName());
        items.setAll(s.students());
        updateButtons();
        refreshSummary();
        tick();
    }

    void update(MonitorUpdate u) {
        if (u.examId() != examId) return;
        StudentProgress p = u.student();
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).studentCode().equals(p.studentCode())) {
                items.set(i, p);
                refreshSummary();
                return;
            }
        }
        items.add(p);           // thí sinh mới vào phòng
        items.sort((a, b) -> a.studentCode().compareTo(b.studentCode()));
        refreshSummary();
    }

    private void refreshSummary() {
        long online = items.stream().filter(StudentProgress::online).count();
        long doing = items.stream().filter(p -> p.attemptStatus() == AttemptStatus.IN_PROGRESS).count();
        long done = items.stream().filter(p -> p.attemptStatus() == AttemptStatus.SUBMITTED
                || p.attemptStatus() == AttemptStatus.AUTO_SUBMITTED).count();
        long focus = items.stream().filter(p -> p.focusLost() > 0).count();
        summary.setText("Tổng " + items.size() + " thí sinh  •  Online " + online + "  •  Đang làm " + doing
                + "  •  Đã nộp " + done + "  •  Có mất tiêu điểm " + focus);
    }

    private void tick() {
        if (examStatus == null) {
            clock.setText("");
            return;
        }
        status.setText(Ui.text(examStatus) + (endsAt != null ? "  •  kết thúc lúc " + Ui.time(endsAt) : ""));
        if (examStatus == ExamStatus.RUNNING && endsAt != null) {
            long serverNow = System.currentTimeMillis() + serverOffsetMs;
            clock.setText("⏱ " + Ui.mmss((endsAt - serverNow) / 1000));
        } else {
            clock.setText("");
        }
    }

    private void updateButtons() {
        boolean running = examStatus == ExamStatus.RUNNING;
        extend.setDisable(!running);
        end.setDisable(!running);
    }
}
