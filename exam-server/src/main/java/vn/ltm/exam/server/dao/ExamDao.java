package vn.ltm.exam.server.dao;

import vn.ltm.exam.common.model.Enums.ExamStatus;
import vn.ltm.exam.server.dao.Rows.ExamRow;
import vn.ltm.exam.server.dao.Rows.OptionItem;
import vn.ltm.exam.server.dao.Rows.QuestionItem;
import vn.ltm.exam.server.db.DataAccessException;
import vn.ltm.exam.server.db.Database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Truy vấn kỳ thi và bộ câu hỏi của kỳ thi. */
public class ExamDao {
    private static final String SELECT_EXAM =
            "SELECT id, name, room_code, duration_minutes, question_count, shuffle_questions, "
            + "shuffle_options, allow_late_join, status, started_at, ends_at FROM exams ";

    private final Database db;

    public ExamDao(Database db) {
        this.db = db;
    }

    public Optional<ExamRow> findById(long id) {
        return findOne(SELECT_EXAM + "WHERE id = ?", id);
    }

    public Optional<ExamRow> findByRoomCode(String roomCode) {
        return findOne(SELECT_EXAM + "WHERE room_code = ?", roomCode);
    }

    public List<ExamRow> findAll() {
        try (Connection c = db.getConnection();
             PreparedStatement ps = c.prepareStatement(SELECT_EXAM + "ORDER BY id DESC");
             ResultSet rs = ps.executeQuery()) {
            List<ExamRow> list = new ArrayList<>();
            while (rs.next()) list.add(map(rs));
            return list;
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    /** Đổi trạng thái có điều kiện (compare-and-set): chỉ thành công nếu đang ở trạng thái 'from'. */
    public boolean updateStatus(long id, ExamStatus from, ExamStatus to) {
        String sql = "UPDATE exams SET status = ? WHERE id = ? AND status = ?";
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, to.name());
            ps.setLong(2, id);
            ps.setString(3, from.name());
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    public boolean markStarted(long id, long startedAt, long endsAt) {
        String sql = "UPDATE exams SET status = 'RUNNING', started_at = ?, ends_at = ? "
                + "WHERE id = ? AND status = 'OPEN'";
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, startedAt);
            ps.setLong(2, endsAt);
            ps.setLong(3, id);
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    /** Gia hạn: chỉ khi kỳ thi đang chạy. */
    public boolean updateEndsAt(long id, long endsAt) {
        String sql = "UPDATE exams SET ends_at = ? WHERE id = ? AND status = 'RUNNING'";
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, endsAt);
            ps.setLong(2, id);
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    public boolean markEnded(long id, long endedAt) {
        String sql = "UPDATE exams SET status = 'ENDED', ended_at = ? WHERE id = ? AND status = 'RUNNING'";
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, endedAt);
            ps.setLong(2, id);
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    /** Số câu hỏi còn dùng được trong ngân hàng (lọc theo chủ đề nếu có). */
    public int countAvailableQuestions(String topic) {
        String sql = "SELECT COUNT(*) FROM questions WHERE is_deleted = 0 AND (? IS NULL OR topic = ?)";
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, topic);
            ps.setString(2, topic);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    /**
     * Tạo kỳ thi + rút ngẫu nhiên questionCount câu từ ngân hàng, trong CÙNG một transaction
     * (lỗi giữa chừng thì không để lại kỳ thi thiếu câu hỏi).
     */
    public long create(String name, String roomCode, int durationMinutes, int questionCount,
                       boolean shuffleQuestions, boolean shuffleOptions, boolean allowLateJoin,
                       String topic, long adminId, long now) {
        return db.inTransaction(c -> {
            long examId;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO exams(name, room_code, duration_minutes, question_count, shuffle_questions, "
                            + "shuffle_options, allow_late_join, status, created_by, created_at) "
                            + "VALUES (?,?,?,?,?,?,?,'DRAFT',?,?)", java.sql.Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, name);
                ps.setString(2, roomCode);
                ps.setInt(3, durationMinutes);
                ps.setInt(4, questionCount);
                ps.setInt(5, shuffleQuestions ? 1 : 0);
                ps.setInt(6, shuffleOptions ? 1 : 0);
                ps.setInt(7, allowLateJoin ? 1 : 0);
                ps.setLong(8, adminId);
                ps.setLong(9, now);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    examId = keys.getLong(1);
                }
            }
            try (PreparedStatement pick = c.prepareStatement(
                         "SELECT TOP (?) id FROM questions WHERE is_deleted = 0 AND (? IS NULL OR topic = ?) "
                                 + "ORDER BY NEWID()");                 // NEWID(): thứ tự ngẫu nhiên trong SQL Server
                 PreparedStatement ins = c.prepareStatement(
                         "INSERT INTO exam_questions(exam_id, question_id, order_no) VALUES (?,?,?)")) {
                pick.setInt(1, questionCount);
                pick.setString(2, topic);
                pick.setString(3, topic);
                int order = 0;
                try (ResultSet rs = pick.executeQuery()) {
                    while (rs.next()) {
                        ins.setLong(1, examId);
                        ins.setLong(2, rs.getLong(1));
                        ins.setInt(3, order++);
                        ins.addBatch();
                    }
                }
                ins.executeBatch();
            }
            return examId;
        });
    }

    /** Bộ câu hỏi của kỳ thi theo thứ tự gốc, mỗi câu kèm phương án theo vị trí gốc (A,B,C,D). */
    public List<QuestionItem> loadQuestions(long examId) {
        String sql = "SELECT q.id, q.content, o.id, o.content, o.is_correct "
                + "FROM exam_questions eq "
                + "JOIN questions q ON q.id = eq.question_id "
                + "JOIN question_options o ON o.question_id = q.id "
                + "WHERE eq.exam_id = ? ORDER BY eq.order_no, o.position";
        Map<Long, String> contents = new LinkedHashMap<>();
        Map<Long, List<OptionItem>> options = new LinkedHashMap<>();
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, examId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long qid = rs.getLong(1);
                    contents.putIfAbsent(qid, rs.getString(2));
                    options.computeIfAbsent(qid, k -> new ArrayList<>())
                           .add(new OptionItem(rs.getLong(3), rs.getString(4), rs.getInt(5) == 1));
                }
            }
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
        List<QuestionItem> result = new ArrayList<>();
        contents.forEach((qid, content) -> result.add(new QuestionItem(qid, content, List.copyOf(options.get(qid)))));
        return result;
    }

    private Optional<ExamRow> findOne(String sql, Object param) {
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setObject(1, param);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(map(rs)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    private static ExamRow map(ResultSet rs) throws SQLException {
        long startedAt = rs.getLong(10);
        Long started = rs.wasNull() ? null : startedAt;
        long endsAt = rs.getLong(11);
        Long ends = rs.wasNull() ? null : endsAt;
        return new ExamRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getInt(4), rs.getInt(5),
                rs.getInt(6) == 1, rs.getInt(7) == 1, rs.getInt(8) == 1,
                ExamStatus.valueOf(rs.getString(9)), started, ends);
    }
}
