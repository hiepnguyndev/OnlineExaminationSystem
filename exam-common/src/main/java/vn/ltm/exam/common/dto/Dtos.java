package vn.ltm.exam.common.dto;

import vn.ltm.exam.common.model.Enums.AttemptStatus;
import vn.ltm.exam.common.model.Enums.ExamStatus;
import vn.ltm.exam.common.model.Enums.Role;

import java.util.List;
import java.util.Map;

/**
 * Payload (phần "data") của các thông điệp, viết dạng record để Gson chuyển đổi trực tiếp.
 * Tên trường khớp 1-1 với docs/PROTOCOL.md.
 * Trường của YÊU CẦU dùng kiểu đối tượng (Long, String) để phát hiện client gửi thiếu (null).
 */
public final class Dtos {
    private Dtos() { }

    // ===== Chung =====
    public record LoginRequest(Role role, String username, String password) { }
    public record LoginOk(Role role, String username, String fullName, long serverTime) { }
    public record ErrorData(String code, String message) { }
    public record Pong(long serverTime) { }
    public record Kicked(String reason, String message) { }

    // ===== Thí sinh =====
    public record JoinRoomRequest(String roomCode) { }
    public record JoinOk(long examId, String examName, ExamStatus status,
                         int durationMinutes, int questionCount, AttemptStatus attemptStatus) { }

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
    public record QuestionAdminDto(long questionId, String content, String topic, List<OptionAdminDto> options) { }
    public record QuestionListResult(int total, List<QuestionAdminDto> items) { }
    /** Dùng cho cả CREATE (questionId = null) và UPDATE. options: nội dung theo thứ tự A, B, C... */
    public record QuestionSaveRequest(Long questionId, String content, String topic,
                                      List<String> options, Integer correctIndex) { }
    public record QuestionIdRequest(Long questionId) { }
    /** action: CREATED | UPDATED | DELETED */
    public record QuestionSaved(long questionId, String action) { }
    public record CsvImportRequest(String csv) { }
    public record ImportError(int line, String message) { }
    public record CsvImportResult(int imported, List<ImportError> errors) { }

    // ===== Giám thị: kỳ thi =====
    public record ExamCreateRequest(String name, String roomCode, Integer durationMinutes, Integer questionCount,
                                    Boolean shuffleQuestions, Boolean shuffleOptions, Boolean allowLateJoin,
                                    String topic) { }
    public record ExamExtendRequest(Long examId, Integer extraMinutes) { }
    public record ExamIdRequest(Long examId) { }
    public record ExamDto(long examId, String name, String roomCode, ExamStatus status,
                          int durationMinutes, int questionCount, Long startedAt, Long endsAt) { }
    public record ExamListResult(List<ExamDto> items) { }
    public record ExamUpdated(long examId, ExamStatus status, Long startedAt, Long endsAt, long serverTime) { }

    // ===== Giám thị: theo dõi =====
    public record StudentProgress(String studentCode, String fullName, boolean online, AttemptStatus attemptStatus,
                                  int answered, int total, int flagged, int focusLost, Double score) { }
    public record MonitorSnapshot(long examId, String examName, ExamStatus status, Long endsAt, long serverTime,
                                  List<StudentProgress> students) { }
    public record MonitorUpdate(long examId, StudentProgress student) { }

    // ===== Giám thị: kết quả =====
    public record ResultRow(String studentCode, String fullName, String className, AttemptStatus attemptStatus,
                            Integer correctCount, Integer totalQuestions, Double score, Long submittedAt) { }
    public record Results(long examId, String examName, List<ResultRow> rows) { }
}
