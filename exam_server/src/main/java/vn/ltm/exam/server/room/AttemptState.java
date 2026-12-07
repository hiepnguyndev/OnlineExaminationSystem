package vn.ltm.exam.server.room;

import vn.ltm.exam.common.model.Enums.AttemptStatus;
import vn.ltm.exam.server.net.ClientHandler;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Trạng thái trong bộ nhớ của 1 thí sinh trong 1 phòng thi (bản sao "nóng" của bảng attempts + answers).
 * Các trường có thể bị nhiều luồng truy cập đều là volatile, Atomic hoặc cấu trúc concurrent.
 */
public class AttemptState {
    final long attemptId;
    final long studentId;
    final String studentCode;
    final String fullName;

    volatile AttemptStatus status;
    /** Thứ tự câu hỏi riêng của thí sinh (danh sách questionId). */
    volatile List<Long> questionOrder = List.of();
    /** Thứ tự phương án riêng: questionId -> danh sách optionId. */
    volatile Map<Long, List<Long>> optionOrder = Map.of();
    /** Đáp án đã lưu: questionId -> optionId. ConcurrentHashMap không nhận null -> bỏ chọn = remove. */
    final ConcurrentHashMap<Long, Long> answers = new ConcurrentHashMap<>();
    /** Các câu thí sinh đánh dấu để xem lại. */
    final Set<Long> flagged = ConcurrentHashMap.newKeySet();
    /** Số lần cửa sổ làm bài mất tiêu điểm. */
    final AtomicInteger focusLost = new AtomicInteger();
    /** Điểm sau khi nộp (null = chưa nộp). */
    volatile Double score;
    /** Kết nối hiện tại; null = offline. Đổi khi thí sinh vào lại từ máy/kết nối mới. */
    volatile ClientHandler handler;

    AttemptState(long attemptId, long studentId, String studentCode, String fullName, AttemptStatus status) {
        this.attemptId = attemptId;
        this.studentId = studentId;
        this.studentCode = studentCode;
        this.fullName = fullName;
        this.status = status;
    }

    boolean isOnline() {
        ClientHandler h = handler;
        return h != null && h.isAlive();
    }

    boolean hasQuestion(long questionId) {
        return optionOrder.containsKey(questionId);
    }

    boolean isSubmitted() {
        return status == AttemptStatus.SUBMITTED || status == AttemptStatus.AUTO_SUBMITTED;
    }
}
