package vn.ltm.exam.client.service;

import vn.ltm.exam.common.dto.Dtos.PaperDto;
import vn.ltm.exam.common.dto.Dtos.QuestionDto;
import vn.ltm.exam.common.dto.Dtos.SubmitResult;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Trạng thái bài làm phía client. Nguồn sự thật là server; client giữ thêm "pending" –
 * các lựa chọn đã bấm nhưng CHƯA được server xác nhận (ACK) – để gửi lại sau khi kết nối lại.
 * Các method synchronized vì luồng mạng ghi, luồng giao diện đọc.
 */
public class ExamSessionState {
    private PaperDto paper;
    private final Map<Long, Long> answers = new HashMap<>();          // đã được server ACK
    private final Map<Long, Long> pending = new LinkedHashMap<>();    // đã bấm, chưa ACK (value null = bỏ chọn)
    private final Set<Long> flagged = new HashSet<>();
    private long endsAt;
    private long serverOffsetMs;                                       // serverTime - giờ máy client
    private SubmitResult result;

    /** Nhận đề (lần đầu hoặc sau khi vào lại). Đáp án server gửi về là chuẩn; pending vẫn giữ để gửi lại. */
    public synchronized void setPaper(PaperDto p) {
        this.paper = p;
        answers.clear();
        if (p.answers() != null) answers.putAll(p.answers());
        flagged.clear();
        if (p.flagged() != null) flagged.addAll(p.flagged());
        result = null;
        syncTime(p.serverTime(), p.endsAt());
    }

    /**
     * Không tin đồng hồ máy thí sinh: lưu độ lệch so với server rồi tính giờ còn lại theo giờ server.
     * (Thí sinh chỉnh giờ máy cũng không kéo dài được thời gian làm bài.)
     */
    public synchronized void syncTime(long serverTime, long newEndsAt) {
        this.serverOffsetMs = serverTime - System.currentTimeMillis();
        this.endsAt = newEndsAt;
    }

    public synchronized void addPending(long questionId, Long optionId) {
        pending.put(questionId, optionId);
    }

    /** Server xác nhận đã lưu: cập nhật đáp án chuẩn; xóa pending nếu đúng là giá trị vừa ACK. */
    public synchronized void confirmAnswer(long questionId, Long optionId) {
        if (optionId == null) answers.remove(questionId);
        else answers.put(questionId, optionId);
        if (pending.containsKey(questionId) && Objects.equals(pending.get(questionId), optionId)) {
            pending.remove(questionId);
        }
    }

    /** Server từ chối (vd. hết giờ) -> gửi lại cũng vô ích, bỏ pending. */
    public synchronized void dropPending(long questionId) {
        pending.remove(questionId);
    }

    public synchronized Map<Long, Long> pendingSnapshot() {
        return new LinkedHashMap<>(pending);
    }

    public synchronized int pendingCount() {
        return pending.size();
    }

    public synchronized void setFlag(long questionId, boolean f) {
        if (f) flagged.add(questionId);
        else flagged.remove(questionId);
    }

    public synchronized boolean isFlagged(long questionId) {
        return flagged.contains(questionId);
    }

    public synchronized void setResult(SubmitResult r) {
        this.result = r;
        pending.clear();
    }

    public synchronized SubmitResult result()   { return result; }
    public synchronized boolean hasPaper()      { return paper != null; }
    public synchronized boolean isFinished()    { return result != null; }

    public synchronized List<QuestionDto> questions() {
        return paper == null ? List.of() : paper.questions();
    }

    /** Câu thứ index (0-based) hoặc null. */
    public synchronized QuestionDto question(int index) {
        List<QuestionDto> qs = questions();
        return index >= 0 && index < qs.size() ? qs.get(index) : null;
    }

    /** Lựa chọn đang hiển thị: ưu tiên lựa chọn mới nhất chưa ACK, nếu không thì giá trị server đã lưu. */
    public synchronized Long selectedOption(long questionId) {
        return pending.containsKey(questionId) ? pending.get(questionId) : answers.get(questionId);
    }

    public synchronized boolean isPending(long questionId) {
        return pending.containsKey(questionId);
    }

    public synchronized int answeredCount() {
        int n = 0;
        for (QuestionDto q : questions()) if (selectedOption(q.questionId()) != null) n++;
        return n;
    }

    /** Số giây còn lại, tính theo đồng hồ SERVER. */
    public synchronized long remainingSeconds() {
        if (paper == null || result != null) return 0;
        long serverNow = System.currentTimeMillis() + serverOffsetMs;
        return Math.max(0, (endsAt - serverNow) / 1000);
    }
}
