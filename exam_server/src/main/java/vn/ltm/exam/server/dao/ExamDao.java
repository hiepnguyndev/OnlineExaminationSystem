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
            "SELECT e.id, e.name, e.room_code, e.duration_minutes, e.question_count, e.shuffle_questions, "
            + "e.shuffle_options, e.allow_late_join, e.status, e.started_at, e.ends_at, e.series_id, s.name, "
            + "e.unique_papers, e.easy_count, e.medium_count, e.hard_count, e.require_fullscreen, e.require_camera "
            + "FROM exams e LEFT JOIN exam_series s ON s.id = e.series_id ";

    /** Kho câu hỏi của phòng "mỗi thí sinh một đề" lớn gấp mấy lần số câu của một đề. */
    public static final int POOL_FACTOR = 4;

    private final Database db;

    public ExamDao(Database db) {
        this.db = db;
    }

    public Optional<ExamRow> findById(long id) {
        return findOne(SELECT_EXAM + "WHERE e.id = ?", id);
    }

    public Optional<ExamRow> findByRoomCode(String roomCode) {
        return findOne(SELECT_EXAM + "WHERE e.room_code = ?", roomCode);
    }

    public List<ExamRow> findAll() {
        try (Connection c = db.getConnection();
             PreparedStatement ps = c.prepareStatement(SELECT_EXAM + "ORDER BY e.id DESC");
             ResultSet rs = ps.executeQuery()) {
            List<ExamRow> list = new ArrayList<>();
            while (rs.next()) list.add(map(rs));
            return list;
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    /** Các phòng thi mà giám thị được phân công. */
    public List<ExamRow> findForProctor(long proctorId) {
        String sql = SELECT_EXAM + "JOIN room_proctors rp ON rp.exam_id = e.id WHERE rp.proctor_id = ? ORDER BY e.id DESC";
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, proctorId);
            try (ResultSet rs = ps.executeQuery()) {
                List<ExamRow> list = new ArrayList<>();
                while (rs.next()) list.add(map(rs));
                return list;
            }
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

    /** Số câu hỏi còn dùng được trong ngân hàng (lọc theo chủ đề và mức độ nếu có). */
    public int countAvailableQuestions(String topic, Integer level) {
        String sql = "SELECT COUNT(*) FROM questions WHERE is_deleted = 0 AND (? IS NULL OR topic = ?) "
                + "AND (? IS NULL OR difficulty = ?)";
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, topic);
            ps.setString(2, topic);
            ps.setObject(3, level, java.sql.Types.INTEGER);
            ps.setObject(4, level, java.sql.Types.INTEGER);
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
                       String topic, int[] perLevel, Long seriesId, long adminId, long now,
                       boolean uniquePapers, boolean requireFullscreen, boolean requireCamera) {
        return db.inTransaction(c -> {
            long examId;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO exams(name, room_code, duration_minutes, question_count, shuffle_questions, "
                            + "shuffle_options, allow_late_join, status, created_by, created_at, series_id, "
                            + "unique_papers, easy_count, medium_count, hard_count, require_fullscreen, require_camera) "
                            + "VALUES (?,?,?,?,?,?,?,'DRAFT',?,?,?,?,?,?,?,?,?)", java.sql.Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, name);
                ps.setString(2, roomCode);
                ps.setInt(3, durationMinutes);
                ps.setInt(4, questionCount);
                ps.setInt(5, shuffleQuestions ? 1 : 0);
                ps.setInt(6, shuffleOptions ? 1 : 0);
                ps.setInt(7, allowLateJoin ? 1 : 0);
                ps.setLong(8, adminId);
                ps.setLong(9, now);
                if (seriesId == null) ps.setNull(10, java.sql.Types.BIGINT);
                else ps.setLong(10, seriesId);
                ps.setInt(11, uniquePapers ? 1 : 0);
                for (int i = 0; i < 3; i++) {
                    ps.setObject(12 + i, perLevel == null ? null : perLevel[i], java.sql.Types.INTEGER);
                }
                ps.setInt(15, requireFullscreen ? 1 : 0);
                ps.setInt(16, requireCamera ? 1 : 0);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    examId = keys.getLong(1);
                }
            }
            try (PreparedStatement pick = c.prepareStatement(
                         "SELECT TOP (?) id FROM questions WHERE is_deleted = 0 AND (? IS NULL OR topic = ?) "
                                 + "AND (? IS NULL OR difficulty = ?) "
                                 + "ORDER BY NEWID()");                 // NEWID(): thứ tự ngẫu nhiên trong SQL Server
                 PreparedStatement ins = c.prepareStatement(
                         "INSERT INTO exam_questions(exam_id, question_id, order_no) VALUES (?,?,?)")) {
                int order = 0;
                // Không phân mức: 1 lượt rút; có phân mức: mỗi mức một lượt (đề gốc xếp dễ -> khó)
                for (int i = 0; i < (perLevel == null ? 1 : perLevel.length); i++) {
                    int need = perLevel == null ? questionCount : perLevel[i];
                    if (need == 0) continue;
                    Integer level = perLevel == null ? null : i + 1;
                    // Đề khác nhau: lấy kho gấp POOL_FACTOR lần (hoặc ít hơn nếu ngân hàng không đủ) để từng thí sinh rút riêng
                    pick.setInt(1, uniquePapers ? need * POOL_FACTOR : need);
                    pick.setString(2, topic);
                    pick.setString(3, topic);
                    pick.setObject(4, level, java.sql.Types.INTEGER);
                    pick.setObject(5, level, java.sql.Types.INTEGER);
                    try (ResultSet rs = pick.executeQuery()) {
                        while (rs.next()) {
                            ins.setLong(1, examId);
                            ins.setLong(2, rs.getLong(1));
                            ins.setInt(3, order++);
                            ins.addBatch();
                        }
                    }
                }
                ins.executeBatch();
            }
            return examId;
        });
    }

    /** Bộ câu hỏi của kỳ thi theo thứ tự gốc, mỗi câu kèm phương án theo vị trí gốc (A,B,C,D). */
    public List<QuestionItem> loadQuestions(long examId) {
        String sql = "SELECT q.id, q.content, o.id, o.content, o.is_correct, q.difficulty "
                + "FROM exam_questions eq "
                + "JOIN questions q ON q.id = eq.question_id "
                + "JOIN question_options o ON o.question_id = q.id "
                + "WHERE eq.exam_id = ? ORDER BY eq.order_no, o.position";
        Map<Long, String> contents = new LinkedHashMap<>();
        Map<Long, List<OptionItem>> options = new LinkedHashMap<>();
        Map<Long, Integer> levels = new LinkedHashMap<>();
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, examId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long qid = rs.getLong(1);
                    contents.putIfAbsent(qid, rs.getString(2));
                    levels.putIfAbsent(qid, rs.getInt(6));
                    options.computeIfAbsent(qid, k -> new ArrayList<>())
                           .add(new OptionItem(rs.getLong(3), rs.getString(4), rs.getInt(5) == 1));
                }
            }
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
        List<QuestionItem> result = new ArrayList<>();
        contents.forEach((qid, content) -> result.add(new QuestionItem(qid, content, List.copyOf(options.get(qid)), levels.get(qid))));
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
        long sid = rs.getLong(12);
        Long seriesId = rs.wasNull() ? null : sid;
        return new ExamRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getInt(4), rs.getInt(5),
                rs.getInt(6) == 1, rs.getInt(7) == 1, rs.getInt(8) == 1,
                ExamStatus.valueOf(rs.getString(9)), started, ends, seriesId, rs.getString(13),
                rs.getInt(14) == 1, nullableInt(rs, 15), nullableInt(rs, 16), nullableInt(rs, 17), rs.getInt(18) == 1, rs.getInt(19) == 1);
    }

    private static Integer nullableInt(ResultSet rs, int col) throws SQLException {
        int v = rs.getInt(col);
        return rs.wasNull() ? null : v;
    }
}
