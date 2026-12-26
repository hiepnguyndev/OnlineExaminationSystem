package vn.ltm.exam.server.dao;

import vn.ltm.exam.common.model.Enums.AttemptStatus;
import vn.ltm.exam.common.model.Enums.ExamStatus;

import java.util.List;

/** Các bản ghi đọc từ CSDL (chỉ dùng phía server, có thể chứa dữ liệu nhạy cảm như đáp án đúng). */
public final class Rows {
    private Rows() { }

    public record AdminRow(long id, String username, String passwordHash, String salt, String fullName) { }

    public record ProctorRow(long id, String username, String passwordHash, String salt, String fullName, boolean locked) { }

    public record StudentRow(long id, String studentCode, String fullName, String className,
                             String passwordHash, String salt, boolean locked) { }

    public record ExamRow(long id, String name, String roomCode, int durationMinutes, int questionCount,
                          boolean shuffleQuestions, boolean shuffleOptions, boolean allowLateJoin,
                          ExamStatus status, Long startedAt, Long endsAt, Long seriesId, String seriesName,
                          boolean uniquePapers, Integer easyCount, Integer mediumCount, Integer hardCount,
                          boolean requireFullscreen, boolean requireCamera) { }

    public record AttemptRow(long id, long examId, long studentId, AttemptStatus status,
                             String questionOrderJson, String optionOrderJson,
                             int extraMinutes, String suspendedReason) { }

    /** Lượt thi kèm thông tin thí sinh – dùng để nạp sẵn cả phòng vào bộ nhớ. */
    public record AttemptWithStudent(AttemptRow attempt, String studentCode, String fullName, Double score) { }

    /** Câu hỏi kèm đáp án đúng – KHÔNG BAO GIỜ gửi nguyên bản này cho thí sinh. */
    public record QuestionItem(long id, String content, List<OptionItem> options, int level) {
        public QuestionItem(long id, String content, List<OptionItem> options) { this(id, content, options, 2); }
    }

    public record OptionItem(long id, String content, boolean correct) { }
}
