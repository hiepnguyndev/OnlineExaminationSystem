package vn.ltm.exam.client.service;

import vn.ltm.exam.common.dto.Dtos.AnswerAck;
import vn.ltm.exam.common.dto.Dtos.ErrorData;
import vn.ltm.exam.common.dto.Dtos.FlagAck;
import vn.ltm.exam.common.dto.Dtos.JoinOk;
import vn.ltm.exam.common.dto.Dtos.LoginOk;
import vn.ltm.exam.common.dto.Dtos.PaperDto;
import vn.ltm.exam.common.dto.Dtos.SubmitResult;
import vn.ltm.exam.common.dto.Dtos.ReviewResult;
import vn.ltm.exam.common.dto.Dtos.TimeSync;
import vn.ltm.exam.common.dto.Dtos.Warning;

/**
 * Sự kiện từ ExamClientService gửi ra tầng giao diện (CLI ở GĐ 2-4, JavaFX ở GĐ 5).
 * LƯU Ý: được gọi trên luồng mạng/luồng hẹn giờ; JavaFX phải chuyển sang luồng UI bằng Platform.runLater.
 */
public interface ClientListener {
    default void onLoggedIn(LoginOk info) { }
    default void onJoined(JoinOk info) { }
    default void onExamStarted(PaperDto paper) { }
    default void onAnswerSaved(AnswerAck ack) { }
    default void onFlagSaved(FlagAck ack) { }
    default void onTimeSync(TimeSync sync) { }
    /** reason: TIME_UP | ENDED_BY_PROCTOR */
    default void onExamEnded(String reason) { }
    default void onSubmitted(SubmitResult result) { }
    /** Server cảnh báo thí sinh (vd. rời khỏi cửa sổ làm bài). */
    default void onWarning(Warning warning) { }
    /** Kết quả chi tiết: số câu đúng/sai và từng câu. */
    default void onReview(ReviewResult review) { }
    default void onError(ErrorData error) { }
    /** Server chủ động ngắt (vd. HEARTBEAT_TIMEOUT). */
    default void onKicked(String reason, String message) { }
    /** Mất kết nối, đang tự kết nối lại (attempt = lần thử thứ mấy). */
    default void onReconnecting(int attempt, String reason) { }
    /** Đã vào lại phòng; pendingResent = số đáp án chưa lưu đã được gửi lại. */
    default void onReconnected(int pendingResent) { }
    /** Mất kết nối hẳn (đăng xuất, hoặc không thể vào lại). */
    default void onDisconnected(String reason) { }
}
