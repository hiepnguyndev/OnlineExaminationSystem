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
        String sql = "SELECT id, exam_id, student_id, status, question_order, option_order "
                + "FROM attempts WHERE exam_id = ? AND student_id = ?";
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, examId);
            ps.setLong(2, studentId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return Optional.empty();
                return Optional.of(new AttemptRow(rs.getLong(1), rs.getLong(2), rs.getLong(3),
                        AttemptStatus.valueOf(rs.getString(4)), rs.getString(5), rs.getString(6)));
            }
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    /**
     * Tạo lượt thi WAITING. "ON CONFLICT DO NOTHING" + UNIQUE(exam_id, student_id) đảm bảo
     * dù 2 luồng cùng tạo thì vẫn chỉ có 1 bản ghi.
     */
    public AttemptRow create(long examId, long studentId, long now) {
        String sql = "INSERT INTO attempts(exam_id, student_id, status, joined_at) VALUES (?, ?, 'WAITING', ?) "
                + "ON CONFLICT(exam_id, student_id) DO NOTHING";
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, examId);
            ps.setLong(2, studentId);
            ps.setLong(3, now);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new DataAccessException(e);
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

    /** Auto-save: chọn/đổi/bỏ chọn đáp án (UPSERT), giữ nguyên cờ đánh dấu. */
    public void upsertAnswer(long attemptId, long questionId, Long optionId, long now) {
        String sql = "INSERT INTO answers(attempt_id, question_id, selected_option_id, flagged, updated_at) "
                + "VALUES (?, ?, ?, 0, ?) ON CONFLICT(attempt_id, question_id) DO UPDATE SET "
                + "selected_option_id = excluded.selected_option_id, updated_at = excluded.updated_at";
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, attemptId);
            ps.setLong(2, questionId);
            ps.setObject(3, optionId); // null -> NULL
            ps.setLong(4, now);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    /** Các lượt thi đang làm dở của kỳ thi (dùng khi tự nộp hàng loạt). */
    public List<AttemptRow> findInProgress(long examId) {
        String sql = "SELECT id, exam_id, student_id, status, question_order, option_order "
                + "FROM attempts WHERE exam_id = ? AND status = 'IN_PROGRESS'";
        List<AttemptRow> list = new ArrayList<>();
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, examId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new AttemptRow(rs.getLong(1), rs.getLong(2), rs.getLong(3),
                            AttemptStatus.valueOf(rs.getString(4)), rs.getString(5), rs.getString(6)));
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
                + "a.total_questions, a.score, a.submitted_at FROM attempts a "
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
                            rs.getObject(8) == null ? null : rs.getLong(8)));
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
                + "s.student_code, s.full_name, a.score FROM attempts a JOIN students s ON s.id = a.student_id "
                + "WHERE a.exam_id = ?";
        List<AttemptWithStudent> list = new ArrayList<>();
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, examId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    AttemptRow row = new AttemptRow(rs.getLong(1), rs.getLong(2), rs.getLong(3),
                            AttemptStatus.valueOf(rs.getString(4)), rs.getString(5), rs.getString(6));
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
        String sql = "INSERT INTO answers(attempt_id, question_id, selected_option_id, flagged, updated_at) "
                + "VALUES (?, ?, NULL, ?, ?) ON CONFLICT(attempt_id, question_id) DO UPDATE SET "
                + "flagged = excluded.flagged, updated_at = excluded.updated_at";
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, attemptId);
            ps.setLong(2, questionId);
            ps.setInt(3, flagged ? 1 : 0);
            ps.setLong(4, now);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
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
