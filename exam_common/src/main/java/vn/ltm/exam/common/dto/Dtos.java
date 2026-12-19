package vn.ltm.exam.common.dto;

import vn.ltm.exam.common.model.Enums.AttemptStatus;
import vn.ltm.exam.common.model.Enums.ExamStatus;
import vn.ltm.exam.common.model.Enums.Role;

import java.util.List;
import java.util.Map;

/**
 * Payload (phần "data") của các thông điệp, viết dạng record để Gson chuyển đổi trực tiếp.
 * Tên trường khớp 1-1 với docs/protocol.md.
 * Trường của YÊU CẦU dùng kiểu đối tượng (Long, String) để phát hiện client gửi thiếu (null).
 */
public final class Dtos {
    private Dtos() { }

    // ===== Chung =====
    public record LoginRequest(Role role, String username, String password) { }
    /** resumeToken: mã phiên để trang web vào lại sau khi tải lại trang (F5) mà không cần nhập mật khẩu. */
    public record LoginOk(Role role, String username, String fullName, long serverTime, String resumeToken) { }
    public record ResumeRequest(Role role, String token) { }
    public record ErrorData(String code, String message) { }
    public record Pong(long serverTime) { }
    public record Kicked(String reason, String message) { }

    // ===== Thí sinh =====
    public record JoinRoomRequest(String roomCode) { }
    public record JoinOk(long examId, String examName, ExamStatus status,
                         int durationMinutes, int questionCount, AttemptStatus attemptStatus, String roomCode) { }

    public record OptionDto(long optionId, String content) { }
    public record QuestionDto(long questionId, String content, List<OptionDto> options) { }

    /** Đề thi riêng của 1 thí sinh (EXAM_STARTED). answers: questionId -> optionId đã chọn. */
    public record PaperDto(long examId, long serverTime, long endsAt,
                           List<QuestionDto> questions, Map<Long, Long> answers, List<Long> flagged) { }

    /** optionId = null nghĩa là bỏ chọn. */
    public record AnswerRequest(Long questionId, Long optionId) { }
    public record AnswerAck(long questionId, Long optionId, long savedAt) { }

    public record FlagRequest(Long questionId, Boolean flagged) { }
    public record FlagAck(long questionId, boolean flagged) { }
    /** focused = false: cửa sổ làm bài mất tiêu điểm (chuyển sang ứng dụng khác). */
    public record FocusEvent(Boolean focused) { }

    /** Kết quả nộp bài; auto = true khi server tự nộp lúc hết giờ / giám thị kết thúc sớm. */
    public record SubmitResult(boolean auto, long submittedAt, int correctCount, int totalQuestions, double score) { }

    /** reason: PERIODIC | EXTENDED */
    public record TimeSync(long serverTime, long endsAt, String reason) { }

    /** reason: TIME_UP | ENDED_BY_PROCTOR */
    public record ExamEnded(String reason) { }

    // ===== Giám thị: ngân hàng câu hỏi =====
    public record QuestionListRequest(String keyword, String topic, Integer page, Integer pageSize) { }
    public record OptionAdminDto(long optionId, String content, boolean correct) { }
    public record QuestionAdminDto(long questionId, String content, String topic, List<OptionAdminDto> options,
                                   int level) { }
    public record QuestionListResult(int total, List<QuestionAdminDto> items) { }
    /** Dùng cho cả CREATE (questionId = null) và UPDATE. options: nội dung theo thứ tự A, B, C... */
    public record QuestionSaveRequest(Long questionId, String content, String topic,
                                      List<String> options, Integer correctIndex, Integer level) { }
    /** Số câu còn dùng được của một chủ đề (môn) theo mức độ; topic = null là nhóm câu chưa gán chủ đề. */
    public record TopicStat(String topic, int easy, int medium, int hard) { }
    public record TopicListResult(List<TopicStat> items) { }
    public record QuestionIdRequest(Long questionId) { }
    public record QuestionDeleteManyRequest(List<Long> questionIds) { }
    /** skipped: câu thuộc phòng thi đang mở/đang thi nên không xóa */
    public record QuestionsDeleted(int deleted, List<Long> skipped) { }
    /** action: CREATED | UPDATED | DELETED */
    public record QuestionSaved(long questionId, String action) { }
    public record CsvImportRequest(String csv) { }
    public record ImportError(int line, String message) { }
    /** duplicates: số dòng bỏ qua vì trùng (với dữ liệu đã có hoặc trong cùng file); note: tóm tắt thêm, có thể null. */
    public record CsvImportResult(int imported, List<ImportError> errors, int duplicates, String note) {
        public CsvImportResult(int imported, List<ImportError> errors) { this(imported, errors, 0, null); }
    }

    // ===== Giám thị: kỳ thi =====
    /** Tạo PHÒNG THI thuộc một kỳ thi (seriesId). Mỗi phòng tự rút bộ đề riêng và có giờ bắt đầu riêng. */
    public record ExamCreateRequest(String name, String roomCode, Integer durationMinutes, Integer questionCount,
                                    Boolean shuffleQuestions, Boolean shuffleOptions, Boolean allowLateJoin,
                                    String topic, Long seriesId,
                                    /** Số câu từng mức; cả ba null = rút ngẫu nhiên không phân mức. */
                                    Integer easyCount, Integer mediumCount, Integer hardCount) { }
    public record ExamExtendRequest(Long examId, Integer extraMinutes) { }
    public record ExamIdRequest(Long examId) { }
    public record ExamDto(long examId, String name, String roomCode, ExamStatus status,
                          int durationMinutes, int questionCount, Long startedAt, Long endsAt,
                          Long seriesId, String seriesName) { }
    public record ExamListResult(List<ExamDto> items) { }
    public record ExamUpdated(long examId, ExamStatus status, Long startedAt, Long endsAt, long serverTime) { }

    // ===== Giám thị: theo dõi =====
    public record StudentProgress(String studentCode, String fullName, boolean online, AttemptStatus attemptStatus,
                                  int answered, int total, int flagged, int focusLost, Double score) { }
    public record MonitorSnapshot(long examId, String examName, ExamStatus status, Long endsAt, long serverTime,
                                  List<StudentProgress> students, List<ViolationEvent> violations) { }
    public record MonitorUpdate(long examId, StudentProgress student) { }

    // ===== Giám thị: kết quả =====
    public record ResultRow(String studentCode, String fullName, String className, AttemptStatus attemptStatus,
                            Integer correctCount, Integer totalQuestions, Double score, Long submittedAt) { }
    public record Results(long examId, String examName, List<ResultRow> rows) { }

    // ===== Cảnh báo / thông báo vi phạm =====
    /** Gửi cho THÍ SINH khi rời khỏi màn hình làm bài. kind: FOCUS_LOST. count = số lần vi phạm đến lúc này. */
    public record Warning(String kind, int count, String message) { }

    /**
     * Thông báo cho GIÁM THỊ. kind: FOCUS_LOST | FOCUS_GAINED | DISCONNECT | RECONNECT.
     * count: số lần mất tiêu điểm đến lúc này (với FOCUS_*).
     */
    public record ViolationEvent(long examId, String studentCode, String fullName, String kind,
                                 int count, long at, String detail) { }

    // ===== Kết quả chi tiết cho thí sinh =====
    public record ReviewOption(long optionId, String content) { }
    /**
     * status: CORRECT | WRONG | UNANSWERED.
     * correctOptionId chỉ có giá trị khi cả phòng thi đã kết thúc (answersRevealed = true) để tránh lộ đáp án
     * cho bạn còn đang làm bài.
     */
    public record ReviewItem(int no, long questionId, String content, List<ReviewOption> options,
                             Long selectedOptionId, Long correctOptionId, String status) { }
    public record ReviewResult(long examId, String examName, int correct, int wrong, int unanswered, int total,
                               double score, boolean answersRevealed, List<ReviewItem> items) { }

    // ===== Quản trị: kỳ thi, tài khoản, phân công =====
    public record SeriesCreateRequest(String name) { }
    public record SeriesDto(long seriesId, String name, int roomCount, long createdAt) { }
    public record SeriesListResult(List<SeriesDto> items) { }
    public record SeriesSaved(long seriesId, String name) { }

    public record ProctorCreateRequest(String username, String fullName, String password) { }
    public record ProctorDto(long proctorId, String username, String fullName) { }
    public record ProctorListResult(List<ProctorDto> items) { }

    public record StudentCreateRequest(String studentCode, String fullName, String className, String password) { }
    public record StudentListRequest(String keyword, String className) { }
    public record StudentDto(String studentCode, String fullName, String className) { }
    /** classes: mọi lớp đang có (không phụ thuộc bộ lọc), dùng cho danh sách lọc theo lớp. */
    public record StudentListResult(int total, List<StudentDto> items, List<String> classes) { }
    public record ProctorDeleteRequest(List<Long> proctorIds) { }
    public record StudentDeleteRequest(List<String> studentCodes) { }
    /** kind: PROCTOR | STUDENT; skipped: thí sinh đã có bài làm nên không xóa */
    public record AccountDeleted(String kind, List<String> deleted, List<String> skipped) { }
    /** kind: PROCTOR | STUDENT; action: CREATED | UPDATED */
    public record AccountSaved(String kind, String username, String action) { }

    /**
     * Phân công cho một phòng thi. Trường null = giữ nguyên.
     *  - proctorIds: danh sách giám thị của phòng (THAY THẾ toàn bộ).
     *  - studentCodes: các mã SV thêm vào phòng; replaceStudents = true thì thay thế toàn bộ danh sách cũ.
     *  - className: thêm cả lớp vào phòng.
     */
    public record RoomAssignRequest(Long examId, List<Long> proctorIds, List<String> studentCodes,
                                    String className, Boolean replaceStudents) { }
    public record RoomAssignResult(long examId, List<ProctorDto> proctors, List<StudentDto> students) { }
}
