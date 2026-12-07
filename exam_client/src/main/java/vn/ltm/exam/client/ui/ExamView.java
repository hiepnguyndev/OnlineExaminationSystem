package vn.ltm.exam.client.ui;

import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.RadioButton;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Toggle;
import javafx.scene.control.ToggleGroup;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.TilePane;
import javafx.scene.layout.VBox;
import javafx.util.Duration;
import vn.ltm.exam.client.service.ExamClientService;
import vn.ltm.exam.client.service.ExamSessionState;
import vn.ltm.exam.common.dto.Dtos.OptionDto;
import vn.ltm.exam.common.dto.Dtos.QuestionDto;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Màn hình làm bài. Chỉ hiển thị trạng thái từ ExamSessionState và gọi ExamClientService;
 * mọi lưu/gửi/kết nối lại do service đảm nhận.
 *
 * Bố cục: trên = tên kỳ thi, trạng thái mạng, đồng hồ | trái = bảng số câu | giữa = câu hỏi | dưới = nút điều hướng.
 * Phím tắt: ← → chuyển câu, A–F chọn đáp án, F2 đánh dấu.
 */
public class ExamView {
    private static final int WARN_SECONDS = 5 * 60;

    private final ExamClientService service;
    private final ExamSessionState state;
    private final BorderPane root = new BorderPane();

    private final Label timeLabel = new Label();
    private final Label connLabel = new Label();
    private final Label header = new Label();
    private final Label questionText = new Label();
    private final Label saveStatus = new Label();
    private final Label notice = new Label();
    private final VBox optionsBox = new VBox(10);
    private final ToggleGroup group = new ToggleGroup();
    private final TilePane nav = new TilePane(6, 6);
    private final Label progressLabel = new Label();
    private final List<Button> navButtons = new ArrayList<>();
    private final Button prev = new Button("◀ Câu trước");
    private final Button next = new Button("Câu sau ▶");
    private final Button flagBtn = new Button("⚑ Đánh dấu");
    private final Button clearBtn = new Button("Bỏ chọn");
    private final Button submitBtn = new Button("Nộp bài");
    private final Timeline clock;

    private int current;
    private boolean updating;      // đang cập nhật radio bằng code -> không coi là người dùng chọn
    private boolean ended;

    public ExamView(ExamClientService service, String studentLabel, String examName) {
        this.service = service;
        this.state = service.state();
        root.getStyleClass().add("exam");

        // ---- thanh trên
        Label exam = new Label(examName);
        exam.getStyleClass().add("exam-name");
        Label student = new Label(studentLabel);
        student.getStyleClass().add("muted");
        VBox titleBox = new VBox(2, exam, student);
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        timeLabel.getStyleClass().add("clock");
        HBox top = new HBox(16, titleBox, spacer, connLabel, timeLabel);
        top.setAlignment(Pos.CENTER_LEFT);
        top.setPadding(new Insets(12, 18, 12, 18));
        top.getStyleClass().add("topbar");
        root.setTop(top);

        // ---- bảng câu hỏi bên trái
        nav.setPrefColumns(5);
        nav.setPadding(new Insets(4));
        VBox legend = new VBox(4, legendItem("answered", "Đã lưu"), legendItem("pending", "Đang lưu / chờ mạng"),
                legendItem("flagged", "Đánh dấu xem lại"));
        VBox left = new VBox(10, new Label("Danh sách câu"), nav, progressLabel, legend);
        left.setPadding(new Insets(14));
        left.setPrefWidth(230);
        left.getStyleClass().add("sidebar");
        root.setLeft(left);

        // ---- câu hỏi ở giữa
        header.getStyleClass().add("q-header");
        questionText.setWrapText(true);
        questionText.getStyleClass().add("q-text");
        saveStatus.getStyleClass().add("muted");
        notice.setWrapText(true);
        notice.getStyleClass().add("notice");
        notice.setVisible(false);
        notice.setManaged(false);
        VBox center = new VBox(14, notice, header, questionText, optionsBox, saveStatus);
        center.setPadding(new Insets(20, 26, 20, 26));
        ScrollPane scroll = new ScrollPane(center);
        scroll.setFitToWidth(true);
        root.setCenter(scroll);

        // ---- nút dưới
        submitBtn.getStyleClass().add("danger");
        Region sp2 = new Region();
        HBox.setHgrow(sp2, Priority.ALWAYS);
        HBox bottom = new HBox(10, prev, flagBtn, clearBtn, next, sp2, submitBtn);
        bottom.setPadding(new Insets(12, 18, 12, 18));
        bottom.getStyleClass().add("bottombar");
        root.setBottom(bottom);

        prev.setOnAction(e -> show(current - 1));
        next.setOnAction(e -> show(current + 1));
        clearBtn.setOnAction(e -> choose(null));
        flagBtn.setOnAction(e -> toggleFlag());
        submitBtn.setOnAction(e -> confirmSubmit());
        group.selectedToggleProperty().addListener((obs, old, sel) -> {
            if (!updating && sel != null) choose((Integer) sel.getUserData());
        });

        rebuildNav();
        show(0);
        clock = new Timeline(new KeyFrame(Duration.seconds(1), e -> tick()));
        clock.setCycleCount(Timeline.INDEFINITE);
        clock.play();
        tick();
    }

    public Parent root() {
        return root;
    }

    /** Đang làm bài (để ClientApp quyết định có báo mất tiêu điểm hay không). */
    public boolean isActive() {
        return !ended;
    }

    public void installShortcuts(Scene scene) {
        scene.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            if (ended) return;
            KeyCode k = e.getCode();
            if (k == KeyCode.LEFT || k == KeyCode.PAGE_UP) { show(current - 1); e.consume(); }
            else if (k == KeyCode.RIGHT || k == KeyCode.PAGE_DOWN) { show(current + 1); e.consume(); }
            else if (k == KeyCode.F2) { toggleFlag(); e.consume(); }
            else if (k.isLetterKey() && k.getName().length() == 1) {
                int idx = k.getName().charAt(0) - 'A';
                QuestionDto q = state.question(current);
                if (q != null && idx >= 0 && idx < q.options().size()) { choose(idx); e.consume(); }
            }
        });
    }

    // ------------------------------------------------------------ cập nhật từ sự kiện mạng (đã ở luồng FX)

    /** Nhận đề mới (lần đầu / sau khi kết nối lại): vẽ lại toàn bộ. */
    public void refreshAll() {
        if (navButtons.size() != state.questions().size()) rebuildNav();
        show(Math.min(current, Math.max(0, state.questions().size() - 1)));
    }

    /** Server vừa xác nhận lưu/đánh dấu. */
    public void refreshStatus() {
        updateNav();
        updateHeader();
        updateSaveStatus();
    }

    public void showNotice(String text) {
        notice.setText(text);
        notice.setVisible(true);
        notice.setManaged(true);
    }

    public void showError(String text) {
        showNotice("✗ " + text);
    }

    public void onExamEnded(String reason) {
        ended = true;
        setControlsDisabled(true);
        showNotice("TIME_UP".equals(reason) ? "⏰ Hết giờ làm bài. Hệ thống đang nộp bài..."
                : "⏰ Giám thị đã kết thúc kỳ thi. Hệ thống đang nộp bài...");
    }

    public void stop() {
        clock.stop();
    }

    // ------------------------------------------------------------ hành động người dùng

    private void show(int index) {
        List<QuestionDto> qs = state.questions();
        if (qs.isEmpty() || index < 0 || index >= qs.size()) return;
        current = index;
        QuestionDto q = qs.get(index);
        Long selected = state.selectedOption(q.questionId());

        updating = true;
        try {
            group.getToggles().clear();
            optionsBox.getChildren().clear();
            List<OptionDto> opts = q.options();
            for (int i = 0; i < opts.size(); i++) {
                RadioButton rb = new RadioButton((char) ('A' + i) + ".  " + opts.get(i).content());
                rb.setWrapText(true);
                rb.setMaxWidth(Double.MAX_VALUE);
                rb.setUserData(i);
                rb.setToggleGroup(group);
                rb.getStyleClass().add("option");
                rb.setDisable(ended);
                if (selected != null && selected == opts.get(i).optionId()) rb.setSelected(true);
                optionsBox.getChildren().add(rb);
            }
        } finally {
            updating = false;
        }
        questionText.setText(q.content());
        prev.setDisable(index == 0);
        next.setDisable(index == qs.size() - 1);
        updateHeader();
        updateNav();
        updateSaveStatus();
    }

    /** optionIndex = null: bỏ chọn. */
    private void choose(Integer optionIndex) {
        if (ended) return;
        try {
            boolean sent = service.answer(current, optionIndex);
            if (optionIndex == null) show(current);      // vẽ lại để bỏ chọn radio
            else selectRadio(optionIndex);               // trường hợp chọn bằng phím tắt
            updateNav();
            saveStatus.setText(sent ? "Đang lưu..." : "~ Mất kết nối: đã ghi tạm, sẽ tự gửi khi có mạng");
        } catch (RuntimeException ex) {
            showError(ex.getMessage());
        }
    }

    private void selectRadio(int optionIndex) {
        updating = true;
        try {
            for (Toggle t : group.getToggles()) t.setSelected((Integer) t.getUserData() == optionIndex);
        } finally {
            updating = false;
        }
    }

    private void toggleFlag() {
        if (ended) return;
        try {
            service.toggleFlag(current);
        } catch (IOException | RuntimeException ex) {
            showError(ex.getMessage());
        }
    }

    private void confirmSubmit() {
        int total = state.questions().size();
        int unanswered = total - state.answeredCount();
        long flagged = state.questions().stream().filter(q -> state.isFlagged(q.questionId())).count();
        Alert a = new Alert(Alert.AlertType.CONFIRMATION);
        a.setTitle("Nộp bài");
        a.setHeaderText("Bạn chắc chắn muốn nộp bài?");
        a.setContentText("Đã trả lời " + (total - unanswered) + "/" + total + " câu."
                + (unanswered > 0 ? "\nCòn " + unanswered + " câu chưa trả lời." : "")
                + (flagged > 0 ? "\nCòn " + flagged + " câu đang đánh dấu xem lại." : "")
                + "\n\nSau khi nộp sẽ không sửa được nữa.");
        Optional<ButtonType> r = a.showAndWait();
        if (r.isPresent() && r.get() == ButtonType.OK) {
            try {
                service.submit();
                submitBtn.setDisable(true);
                saveStatus.setText("Đang nộp bài...");
            } catch (IOException ex) {
                showError(ex.getMessage());
            }
        }
    }

    // ------------------------------------------------------------ vẽ

    private static HBox legendItem(String styleClass, String text) {
        Label box = new Label();
        box.getStyleClass().addAll("legend-box", styleClass);
        Label l = new Label(text);
        l.getStyleClass().add("legend");
        HBox h = new HBox(6, box, l);
        h.setAlignment(Pos.CENTER_LEFT);
        return h;
    }

    private void rebuildNav() {
        nav.getChildren().clear();
        navButtons.clear();
        for (int i = 0; i < state.questions().size(); i++) {
            final int idx = i;
            Button b = new Button(String.valueOf(i + 1));
            b.getStyleClass().add("nav-btn");
            b.setOnAction(e -> show(idx));
            navButtons.add(b);
            nav.getChildren().add(b);
        }
    }

    private void updateNav() {
        List<QuestionDto> qs = state.questions();
        for (int i = 0; i < navButtons.size() && i < qs.size(); i++) {
            long id = qs.get(i).questionId();
            Button b = navButtons.get(i);
            b.getStyleClass().removeAll("answered", "pending", "flagged", "current");
            if (state.isPending(id)) b.getStyleClass().add("pending");
            else if (state.selectedOption(id) != null) b.getStyleClass().add("answered");
            if (state.isFlagged(id)) b.getStyleClass().add("flagged");
            if (i == current) b.getStyleClass().add("current");
            b.setText((i + 1) + (state.isFlagged(id) ? "⚑" : ""));
        }
        progressLabel.setText("Đã làm " + state.answeredCount() + "/" + qs.size() + " câu");
    }

    private void updateHeader() {
        QuestionDto q = state.question(current);
        if (q == null) return;
        boolean f = state.isFlagged(q.questionId());
        header.setText("Câu " + (current + 1) + "/" + state.questions().size() + (f ? "   ⚑ Đã đánh dấu" : ""));
        flagBtn.setText(f ? "⚑ Bỏ đánh dấu" : "⚑ Đánh dấu");
    }

    private void updateSaveStatus() {
        QuestionDto q = state.question(current);
        if (q == null) return;
        if (state.isPending(q.questionId())) {
            saveStatus.setText(service.isReconnecting() ? "~ Mất kết nối: đã ghi tạm, sẽ tự gửi khi có mạng" : "Đang lưu...");
        } else if (state.selectedOption(q.questionId()) != null) {
            saveStatus.setText("✓ Đã lưu lên máy chủ");
        } else {
            saveStatus.setText("Chưa trả lời");
        }
    }

    /** Mỗi giây: đồng hồ (tính theo giờ server) và trạng thái mạng. */
    private void tick() {
        long s = state.remainingSeconds();
        timeLabel.setText(String.format("⏱ %02d:%02d", s / 60, s % 60));
        timeLabel.getStyleClass().remove("clock-warn");
        if (s <= WARN_SECONDS) timeLabel.getStyleClass().add("clock-warn");

        boolean reconnecting = service.isReconnecting();
        connLabel.setText(reconnecting ? "● Mất kết nối – đang kết nối lại..." : "● Đã kết nối");
        connLabel.getStyleClass().removeAll("ok", "warn");
        connLabel.getStyleClass().add(reconnecting ? "warn" : "ok");
        updateSaveStatus();
        if (s == 0 && !ended && state.hasPaper() && !state.isFinished()) {
            setControlsDisabled(true);
            showNotice("⏰ Hết giờ. Đang chờ máy chủ nộp bài...");
        }
    }

    private void setControlsDisabled(boolean d) {
        for (Toggle t : group.getToggles()) ((RadioButton) t).setDisable(d);
        flagBtn.setDisable(d);
        clearBtn.setDisable(d);
        submitBtn.setDisable(d);
    }

    // Dùng cho kiểm thử giao diện tự động
    void testChoose(int optionIndex) { choose(optionIndex); }
    void testShow(int index)         { show(index); }
    void testToggleFlag()            { toggleFlag(); }
}
