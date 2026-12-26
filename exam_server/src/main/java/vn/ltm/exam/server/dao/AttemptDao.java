package vn.ltm.exam.server.dao;

import vn.ltm.exam.common.dto.Dtos.ResultRow;
import vn.ltm.exam.common.model.Enums.AttemptStatus;
import vn.ltm.exam.server.dao.Rows.AttemptRow;
import vn.ltm.exam.server.dao.Rows.AttemptWithStudent;
import vn.ltm.exam.server.db.DataAccessException;
import vn.ltm.exam.server.db.Database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Lượt thi (attempts) và đáp án (answers). */
public class AttemptDao {
    private final Database db;

    public AttemptDao(Database db) {
        this.db = db;
    }

    public Optional<AttemptRow> find(long examId, long studentId) {
        String sql = "SELECT id, exam_id, student_id, status, question_order, option_order, "
                + "extra_minutes, suspended_reason FROM attempts WHERE exam_id = ? AND student_id = ?";
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, examId);
            ps.setLong(2, studentId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return Optional.empty();
                return Optional.of(new AttemptRow(rs.getLong(1), rs.getLong(2), rs.getLong(3),
                        AttemptStatus.valueOf(rs.getString(4)), rs.getString(5), rs.getString(6),
                            rs.getInt("extra_minutes"), rs.getString("suspended_reason")));
            }
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    /**
     * Tạo lượt thi WAITING. Ràng buộc UNIQUE(exam_id, student_id) đảm bảo dù 2 luồng cùng tạo
     * thì vẫn chỉ có 1 bản ghi: luồng chậm hơn gặp lỗi trùng khóa -> bỏ qua và đọc bản ghi đã có.
     */
    public AttemptRow create(long examId, long studentId, long now) {
        String sql = "INSERT INTO attempts(exam_id, student_id, status, joined_at) VALUES (?, ?, 'WAITING', ?)";
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, examId);
            ps.setLong(2, studentId);
            ps.setLong(3, now);
            ps.executeUpdate();
        } catch (SQLException e) {
            if (!Database.isDuplicateKey(e)) throw new DataAccessException(e);
        }
        return find(examId, studentId).orElseThrow();
    }

    /** WAITING -> IN_PROGRESS, lưu thứ tự câu/đáp án của riêng thí sinh. */
    public boolean markInProgress(long attemptId, long startedAt, String questionOrderJson, String optionOrderJson) {
        String sql = "UPDATE attempts SET status = 'IN_PROGRESS', started_at = ?, question_order = ?, "
                + "option_order = ? WHERE id = ? AND status = 'WAITING'";
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, startedAt);
            ps.setString(2, questionOrderJson);
            ps.setString(3, optionOrderJson);
            ps.setLong(4, attemptId);
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    /**
     * Auto-save: chọn/đổi/bỏ chọn đáp án, giữ nguyên cờ đánh dấu.
     * "Upsert" kiểu UPDATE trước, chưa có dòng thì INSERT – chạy được trên mọi CSDL.
     * Không có tranh chấp vì ExamRoom đã tuần tự hóa mọi thao tác của cùng một bài làm (synchronized).
     */
    public void upsertAnswer(long attemptId, long questionId, Long optionId, long now) {
        upsert("UPDATE answers SET selected_option_id = ?, updated_at = ? WHERE attempt_id = ? AND question_id = ?",
                "INSERT INTO answers(selected_option_id, updated_at, attempt_id, question_id, flagged) VALUES (?, ?, ?, ?, 0)",
                optionId, now, attemptId, questionId);
    }

    /** Các lượt thi đang làm dở của kỳ thi (dùng khi tự nộp hàng loạt). */
    public List<AttemptRow> findInProgress(long examId) {
        String sql = "SELECT id, exam_id, student_id, status, question_order, option_order, "
                + "extra_minutes, suspended_reason FROM attempts WHERE exam_id = ? AND status = 'IN_PROGRESS'";
        List<AttemptRow> list = new ArrayList<>();
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, examId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new AttemptRow(rs.getLong(1), rs.getLong(2), rs.getLong(3),
                            AttemptStatus.valueOf(rs.getString(4)), rs.getString(5), rs.getString(6),
                            rs.getInt("extra_minutes"), rs.getString("suspended_reason")));
                }
            }
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
        return list;
    }

    /** Dữ liệu chấm của 1 lượt thi để ghi xuống CSDL. */
    public record Submission(long attemptId, int correctCount, int totalQuestions, double score) { }

    /**
     * Ghi kết quả nộp bài cho NHIỀU lượt thi trong MỘT transaction (dùng cho cả nộp tay – danh sách 1 phần tử).
     * Điều kiện "AND status = 'IN_PROGRESS'" đảm bảo mỗi lượt chỉ được chấm đúng một lần,
     * kể cả khi nộp tay và tự nộp xảy ra cùng lúc.
     * @return tập attemptId thực sự được cập nhật
     */
    public Set<Long> submitAll(List<Submission> subs, AttemptStatus newStatus, long submittedAt) {
        String sql = "UPDATE attempts SET status = ?, submitted_at = ?, correct_count = ?, total_questions = ?, "
                + "score = ? WHERE id = ? AND status = 'IN_PROGRESS'";
        return db.inTransaction(c -> {
            Set<Long> done = new HashSet<>();
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                for (Submission s : subs) {
                    ps.setString(1, newStatus.name());
                    ps.setLong(2, submittedAt);
                    ps.setInt(3, s.correctCount());
                    ps.setInt(4, s.totalQuestions());
                    ps.setDouble(5, s.score());
                    ps.setLong(6, s.attemptId());
                    if (ps.executeUpdate() == 1) done.add(s.attemptId());
                }
            }
            return done;
        });
    }

    /** Bảng điểm: mọi thí sinh đã vào phòng, sắp theo mã SV. */
    public List<ResultRow> results(long examId) {
        String sql = "SELECT s.student_code, s.full_name, s.class_name, a.status, a.correct_count, "
                + "a.total_questions, a.score, a.submitted_at, a.extra_minutes, a.suspended_reason FROM attempts a "
                + "JOIN students s ON s.id = a.student_id WHERE a.exam_id = ? ORDER BY s.student_code";
        List<ResultRow> list = new ArrayList<>();
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, examId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new ResultRow(rs.getString(1), rs.getString(2), rs.getString(3),
                            AttemptStatus.valueOf(rs.getString(4)),
                            rs.getObject(5) == null ? null : rs.getInt(5),
                            rs.getObject(6) == null ? null : rs.getInt(6),
                            rs.getObject(7) == null ? null : rs.getDouble(7),
                            rs.getObject(8) == null ? null : rs.getLong(8), rs.getInt(9), rs.getString(10)));
                }
            }
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
        return list;
    }

    /** Mọi lượt thi của kỳ thi kèm mã SV, họ tên (nạp phòng khi server khởi động lại / giám thị theo dõi). */
    public List<AttemptWithStudent> findAllWithStudents(long examId) {
        String sql = "SELECT a.id, a.exam_id, a.student_id, a.status, a.question_order, a.option_order, "
                + "s.student_code, s.full_name, a.score, a.extra_minutes, a.suspended_reason FROM attempts a JOIN students s ON s.id = a.student_id "
                + "WHERE a.exam_id = ?";
        List<AttemptWithStudent> list = new ArrayList<>();
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, examId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    AttemptRow row = new AttemptRow(rs.getLong(1), rs.getLong(2), rs.getLong(3),
                            AttemptStatus.valueOf(rs.getString(4)), rs.getString(5), rs.getString(6),
                            rs.getInt("extra_minutes"), rs.getString("suspended_reason"));
                    list.add(new AttemptWithStudent(row, rs.getString(7), rs.getString(8),
                            rs.getObject(9) == null ? null : rs.getDouble(9)));
                }
            }
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
        return list;
    }

    /** Đếm sự kiện của thí sinh trong kỳ thi (vd. FOCUS_LOST) – để khôi phục bộ đếm sau khi server khởi động lại. */
    public int countEvents(long examId, String studentCode, String eventType) {
        String sql = "SELECT COUNT(*) FROM event_logs WHERE exam_id = ? AND actor_type = 'STUDENT' "
                + "AND actor_id = ? AND event_type = ?";
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, examId);
            ps.setString(2, studentCode);
            ps.setString(3, eventType);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    /** Đánh dấu / bỏ đánh dấu câu hỏi, giữ nguyên đáp án đã chọn. */
    public void upsertFlag(long attemptId, long questionId, boolean flagged, long now) {
        upsert("UPDATE answers SET flagged = ?, updated_at = ? WHERE attempt_id = ? AND question_id = ?",
                "INSERT INTO answers(flagged, updated_at, attempt_id, question_id, selected_option_id) VALUES (?, ?, ?, ?, NULL)",
                flagged ? 1 : 0, now, attemptId, questionId);
    }

    /**
     * UPDATE với 4 tham số (giá trị, updated_at, attempt_id, question_id); không có dòng nào thì INSERT
     * với cùng 4 tham số theo cùng thứ tự. Gặp lỗi trùng khóa khi INSERT (hiếm) thì UPDATE lại.
     */
    private void upsert(String updateSql, String insertSql, Object value, long now, long attemptId, long questionId) {
        try (Connection c = db.getConnection()) {
            if (run(c, updateSql, value, now, attemptId, questionId) > 0) return;
            try {
                run(c, insertSql, value, now, attemptId, questionId);
            } catch (SQLException e) {
                if (!Database.isDuplicateKey(e)) throw e;
                run(c, updateSql, value, now, attemptId, questionId);
            }
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    private static int run(Connection c, String sql, Object value, long now, long attemptId, long questionId)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            if (value == null) ps.setNull(1, Types.BIGINT);
            else if (value instanceof Long l) ps.setLong(1, l);
            else ps.setInt(1, (Integer) value);
            ps.setLong(2, now);
            ps.setLong(3, attemptId);
            ps.setLong(4, questionId);
            return ps.executeUpdate();
        }
    }

    /** Cộng giờ riêng: ghi TỔNG số phút cộng thêm của lượt thi. */
    public void updateExtraMinutes(long attemptId, int extraMinutes) {
        update("UPDATE attempts SET extra_minutes = ? WHERE id = ?", extraMinutes, attemptId);
    }

    public void updateSuspended(long attemptId, String reason) {
        update("UPDATE attempts SET suspended_reason = ? WHERE id = ?", reason, attemptId);
    }

    private void update(String sql, Object value, long id) {
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setObject(1, value);
            ps.setLong(2, id);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    /** Các phòng ĐÃ KẾT THÚC mà vẫn còn bài dở (tự nộp bị lỗi giữa chừng) – cần chấm bù. */
    public List<Long> endedExamsWithStuckAttempts() {
        String sql = "SELECT DISTINCT a.exam_id FROM attempts a JOIN exams e ON e.id = a.exam_id "
                + "WHERE e.status = 'ENDED' AND a.status = 'IN_PROGRESS'";
        List<Long> list = new ArrayList<>();
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) list.add(rs.getLong(1));
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
        return list;
    }

    /** Mọi đáp án của phòng trong một lượt đọc: attemptId -> (questionId -> optionId). */
    public Map<Long, Map<Long, Long>> loadAllAnswers(long examId) {
        String sql = "SELECT an.attempt_id, an.question_id, an.selected_option_id FROM answers an "
                + "JOIN attempts a ON a.id = an.attempt_id WHERE a.exam_id = ? AND an.selected_option_id IS NOT NULL";
        Map<Long, Map<Long, Long>> map = new HashMap<>();
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, examId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) map.computeIfAbsent(rs.getLong(1), k -> new HashMap<>()).put(rs.getLong(2), rs.getLong(3));
            }
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
        return map;
    }

    public Set<Long> loadFlags(long attemptId) {
        String sql = "SELECT question_id FROM answers WHERE attempt_id = ? AND flagged = 1";
        Set<Long> set = new HashSet<>();
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, attemptId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) set.add(rs.getLong(1));
            }
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
        return set;
    }

    /** questionId -> optionId đã chọn (bỏ qua câu đã bỏ chọn). */
    public Map<Long, Long> loadAnswers(long attemptId) {
        String sql = "SELECT question_id, selected_option_id FROM answers "
                + "WHERE attempt_id = ? AND selected_option_id IS NOT NULL";
        Map<Long, Long> map = new HashMap<>();
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, attemptId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) map.put(rs.getLong(1), rs.getLong(2));
            }
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
        return map;
    }
}
