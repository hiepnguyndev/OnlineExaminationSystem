package vn.ltm.exam.common.protocol;

/** Mã lỗi trả về trong thông điệp ERROR: {"code":"...","message":"..."} */
public enum ErrorCode {
    BAD_REQUEST,          // JSON sai / thiếu trường
    UNAUTHORIZED,         // chưa đăng nhập
    FORBIDDEN,            // sai vai trò (thí sinh gọi lệnh giám thị...)
    INVALID_CREDENTIALS,  // sai tài khoản / mật khẩu
    TOO_MANY_ATTEMPTS,    // sai mật khẩu quá nhiều lần, phải chờ
    ACCOUNT_LOCKED,       // tài khoản bị quản trị khóa
    ALREADY_LOGGED_IN,    // tài khoản đang có phiên khác còn sống
    ROOM_NOT_FOUND,       // mã phòng không tồn tại hoặc chưa mở
    NOT_ASSIGNED,         // thí sinh/giám thị không được phân vào phòng này
    LATE_JOIN_DENIED,     // không cho vào muộn, hoặc đã quá 15 phút từ khi bắt đầu
    EXAM_NOT_RUNNING,     // gửi đáp án khi chưa bắt đầu / đã kết thúc
    ALREADY_SUBMITTED,    // đã nộp bài
    INVALID_ANSWER,       // questionId/optionId không thuộc đề của thí sinh
    INVALID_STATE,        // thao tác không hợp lệ với trạng thái kỳ thi
    VALIDATION_FAILED,    // dữ liệu câu hỏi/kỳ thi không hợp lệ
    INTERNAL_ERROR
}
