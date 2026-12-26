package vn.ltm.exam.common.protocol;

/**
 * Toàn bộ loại thông điệp trong giao thức. Chi tiết payload + ví dụ: docs/protocol.md
 * Quy ước hướng: C2S = client -> server, S2C = server -> client.
 */
public enum MessageType {
    // ===== Chung (cả thí sinh và giám thị) =====
    LOGIN,              // C2S
    LOGIN_OK,           // S2C
    RESUME,             // C2S, vào lại bằng mã phiên (trang web tải lại); trả LOGIN_OK hoặc ERROR
    LOGOUT,             // C2S
    PING,               // C2S, mỗi 5 giây
    PONG,               // S2C
    PASSWORD_CHANGE,    // C2S, tự đổi mật khẩu (cần mật khẩu cũ)
    PASSWORD_CHANGED,   // S2C
    ERROR,              // S2C, trả lời lỗi cho 1 yêu cầu (có reqId) hoặc lỗi chung
    KICKED,             // S2C, server chủ động đóng phiên

    // ===== Thí sinh =====
    JOIN_ROOM,          // C2S
    JOIN_OK,            // S2C, chỉ thông tin kỳ thi, KHÔNG có câu hỏi
    EXAM_STARTED,       // S2C push: đề thi của riêng thí sinh (sau khi giám thị bấm Bắt đầu / khi vào lại)
    ANSWER,             // C2S, chọn/đổi/bỏ chọn đáp án (auto-save)
    ANSWER_ACK,         // S2C
    FLAG,               // C2S, đánh dấu câu
    FLAG_ACK,           // S2C
    SUBMIT,             // C2S, nộp bài thủ công
    SUBMIT_OK,          // S2C, kết quả nộp (thủ công hoặc tự động)
    TIME_SYNC,          // S2C push, đồng bộ đồng hồ (định kỳ + khi gia hạn)
    EXAM_ENDED,         // S2C push, kỳ thi kết thúc (hết giờ / giám thị kết thúc sớm)
    FOCUS_EVENT,        // C2S, cửa sổ mất/lấy lại tiêu điểm
    FULLSCREEN_EVENT,   // C2S, trang web vào/thoát toàn màn hình
    CAMERA_STATUS,      // C2S, camera của thí sinh bật/tắt
    CAMERA_FRAME,       // C2S, một ảnh JPEG nhỏ (chỉ khi có giám thị đang xem)
    CAMERA_ALERT,       // C2S, AI trong trình duyệt phát hiện bất thường
    CAMERA_RATE,        // S2C push, bao lâu gửi một ảnh (0 = không gửi)
    SUSPENDED,          // S2C push, bị giám thị đình chỉ (sau đó là SUBMIT_OK)

    // ===== Giám thị: ngân hàng câu hỏi =====
    QUESTION_LIST,          // C2S
    QUESTION_LIST_RESULT,   // S2C
    QUESTION_CREATE,        // C2S
    QUESTION_UPDATE,        // C2S
    QUESTION_DELETE,        // C2S
    QUESTION_DELETE_MANY,   // C2S, xóa nhiều câu đã chọn
    QUESTIONS_DELETED,      // S2C, phản hồi cho QUESTION_DELETE_MANY và QUESTION_DEDUP
    QUESTION_DEDUP,         // C2S, dọn câu trùng trong ngân hàng (giữ bản cũ nhất)
    QUESTION_IMPORT_CSV,    // C2S
    QUESTION_IMPORT_RESULT, // S2C
    QUESTION_SAVED,         // S2C, phản hồi cho CREATE/UPDATE/DELETE
    TOPIC_LIST,             // C2S, danh sách chủ đề (môn) kèm số câu theo mức độ
    TOPIC_LIST_RESULT,      // S2C
    UPLOAD_TOKEN,           // C2S, trang web xin mã dùng một lần để tải file qua HTTP POST /api/import
    UPLOAD_TOKEN_RESULT,    // S2C

    // ===== Giám thị: kỳ thi =====
    EXAM_CREATE,        // C2S
    EXAM_LIST,          // C2S
    EXAM_LIST_RESULT,   // S2C
    EXAM_OPEN,          // C2S, mở phòng cho thí sinh vào chờ
    EXAM_START,         // C2S
    EXAM_END,           // C2S, kết thúc sớm
    EXAM_EXTEND,        // C2S, gia hạn
    STUDENT_EXTEND,     // C2S, cộng giờ riêng cho một thí sinh
    STUDENT_SUSPEND,    // C2S, đình chỉ một thí sinh (nộp ngay bài đã lưu)
    STUDENT_CONTROLLED, // S2C, phản hồi cho STUDENT_EXTEND / STUDENT_SUSPEND
    CAMERA_WATCH,       // C2S, giám thị bật/tắt xem camera
    CAMERA_SHOTS,       // S2C push, các ảnh mới nhất
    EXAM_REGRADE,       // C2S, chấm các bài còn kẹt của phòng đã kết thúc
    EXAM_REGRADED,      // S2C
    EXAM_UPDATED,       // S2C, trạng thái kỳ thi sau mỗi thao tác trên

    // ===== Giám thị: theo dõi & kết quả =====
    MONITOR_SUBSCRIBE,  // C2S
    MONITOR_SNAPSHOT,   // S2C, danh sách đầy đủ
    MONITOR_UPDATE,     // S2C push, 1 thí sinh thay đổi
    RESULTS_GET,        // C2S
    RESULTS,            // S2C, bảng điểm (giám thị tự ghi ra CSV)
    RESULTS_EXPORT,     // C2S, xin bảng điểm dạng Excel
    RESULTS_FILE,       // S2C
    STATS_GET,          // C2S, thống kê phổ điểm + độ khó từng câu (chỉ quản trị)
    STATS_RESULT,       // S2C

    // ===== Thí sinh: cảnh báo & xem lại bài =====
    WARNING,            // S2C push, cảnh báo thí sinh (vd. rời khỏi màn hình làm bài)
    REVIEW_GET,         // C2S, xin bảng kết quả chi tiết sau khi nộp bài
    REVIEW_RESULT,      // S2C, số câu đúng/sai/bỏ trống + từng câu

    // ===== Giám thị: thông báo vi phạm =====
    VIOLATION,          // S2C push, một sự kiện vi phạm/bất thường của thí sinh trong phòng đang theo dõi

    // ===== Quản trị: kỳ thi (nhóm các phòng thi) =====
    SERIES_CREATE,      // C2S
    SERIES_LIST,        // C2S
    SERIES_LIST_RESULT, // S2C
    SERIES_SAVED,       // S2C

    // ===== Quản trị: tài khoản =====
    PROCTOR_CREATE,     // C2S
    PROCTOR_LIST,       // C2S
    PROCTOR_LIST_RESULT,// S2C
    STUDENT_CREATE,     // C2S
    STUDENT_LIST,       // C2S
    STUDENT_LIST_RESULT,// S2C
    STUDENT_IMPORT_CSV, // C2S, nhập danh sách thí sinh từ CSV
    STUDENT_IMPORT_RESULT, // S2C
    ACCOUNT_SAVED,      // S2C, phản hồi cho PROCTOR_CREATE / STUDENT_CREATE
    PROCTOR_DELETE,     // C2S, xóa nhiều giám thị
    STUDENT_DELETE,     // C2S, xóa nhiều thí sinh
    ACCOUNT_DELETED,    // S2C, phản hồi cho PROCTOR_DELETE / STUDENT_DELETE
    PASSWORD_RESET,     // C2S, cấp lại mật khẩu ngẫu nhiên
    PASSWORDS_ISSUED,   // S2C
    ACCOUNT_LOCK,       // C2S, khóa / mở khóa tài khoản
    ACCOUNTS_LOCKED,    // S2C

    // ===== Quản trị: phân công phòng thi =====
    ROOM_ASSIGN_SET,    // C2S, gán giám thị / thí sinh vào phòng
    ROOM_ASSIGN_GET,    // C2S
    ROOM_ASSIGN_RESULT  // S2C
}
