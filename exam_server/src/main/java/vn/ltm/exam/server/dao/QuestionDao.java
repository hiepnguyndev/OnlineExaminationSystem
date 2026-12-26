package vn.ltm.exam.server.dao;

import vn.ltm.exam.common.dto.Dtos.OptionAdminDto;
import vn.ltm.exam.common.dto.Dtos.QuestionAdminDto;
import vn.ltm.exam.common.dto.Dtos.TopicStat;
import vn.ltm.exam.server.db.DataAccessException;
import vn.ltm.exam.server.db.Database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Ngân hàng câu hỏi (questions + question_options). */
public class QuestionDao {

    /** Câu hỏi đã kiểm tra hợp lệ, sẵn sàng ghi CSDL. */
    public record NewQuestion(String content, String topic, List<String> options, int correctIndex, int level) { }

    public record Page(int total, List<QuestionAdminDto> items) { }

    private final Database db;

    public QuestionDao(Database db) {
        this.db = db;
    }

    /** Tìm kiếm có phân trang; chỉ lấy câu chưa bị xóa. */
    public Page list(String keyword, String topic, int offset, int limit) {
        String where = " WHERE is_deleted = 0 AND (? IS NULL OR content LIKE ?) AND (? IS NULL OR topic = ?)";
        String like = keyword == null ? null : "%" + keyword + "%";
        try (Connection c = db.getConnection()) {
            int total;
            try (PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM questions" + where)) {
                bindFilter(ps, keyword, like, topic);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    total = rs.getInt(1);
                }
            }
            Map<Long, String[]> rows = new LinkedHashMap<>(); // id -> {content, topic, difficulty}
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, content, topic, difficulty FROM questions" + where
                            + " ORDER BY id DESC OFFSET ? ROWS FETCH NEXT ? ROWS ONLY")) {
                bindFilter(ps, keyword, like, topic);
                ps.setInt(5, offset);
                ps.setInt(6, limit);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) rows.put(rs.getLong(1), new String[]{rs.getString(2), rs.getString(3), rs.getString(4)});
                }
            }
            Map<Long, List<OptionAdminDto>> options = loadOptions(c, new ArrayList<>(rows.keySet()));
            List<QuestionAdminDto> items = new ArrayList<>();
            rows.forEach((id, v) -> items.add(new QuestionAdminDto(id, v[0], v[1], options.getOrDefault(id, List.of()),
                    Integer.parseInt(v[2]))));
            return new Page(total, items);
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    /** Các chủ đề đang có và số câu chưa xóa theo từng mức độ. */
    public List<TopicStat> topicStats() {
        String sql = "SELECT topic, SUM(CASE WHEN difficulty = 1 THEN 1 ELSE 0 END), "
                + "SUM(CASE WHEN difficulty = 2 THEN 1 ELSE 0 END), SUM(CASE WHEN difficulty = 3 THEN 1 ELSE 0 END) "
                + "FROM questions WHERE is_deleted = 0 GROUP BY topic ORDER BY topic";
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            List<TopicStat> list = new ArrayList<>();
            while (rs.next()) list.add(new TopicStat(rs.getString(1), rs.getInt(2), rs.getInt(3), rs.getInt(4)));
            return list;
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    public Optional<QuestionAdminDto> findById(long id) {
        try (Connection c = db.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT content, topic, difficulty FROM questions WHERE id = ? AND is_deleted = 0")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return Optional.empty();
                List<OptionAdminDto> opts = loadOptions(c, List.of(id)).getOrDefault(id, List.of());
                return Optional.of(new QuestionAdminDto(id, rs.getString(1), rs.getString(2), opts, rs.getInt(3)));
            }
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    public long create(NewQuestion q, long adminId) {
        return db.inTransaction(c -> insert(c, q, adminId, System.currentTimeMillis()));
    }

    /** Nhập nhiều câu trong MỘT transaction: hoặc vào hết, hoặc không câu nào (khi lỗi CSDL). */
    public int insertAll(List<NewQuestion> list, long adminId) {
        long now = System.currentTimeMillis();
        return db.inTransaction(c -> {
            for (NewQuestion q : list) insert(c, q, adminId, now);
            return list.size();
        });
    }

    /**
     * Sửa câu hỏi. Phương án được sửa TẠI CHỖ theo vị trí (giữ nguyên optionId) để không làm hỏng
     * đáp án đã lưu của các kỳ thi cũ. Thêm/bớt phương án chỉ được phép khi câu chưa thuộc kỳ thi nào
     * (QuestionService kiểm tra trước).
     */
    public void update(long id, NewQuestion q) {
        db.inTransaction(c -> {
            long now = System.currentTimeMillis();
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE questions SET content = ?, topic = ?, updated_at = ?, difficulty = ? WHERE id = ?")) {
                ps.setString(1, q.content());
                ps.setString(2, q.topic());
                ps.setLong(3, now);
                ps.setInt(4, q.level());
                ps.setLong(5, id);
                ps.executeUpdate();
            }
            int oldCount = optionCount(c, id);
            try (PreparedStatement up = c.prepareStatement(
                         "UPDATE question_options SET content = ?, is_correct = ? WHERE question_id = ? AND position = ?");
                 PreparedStatement ins = c.prepareStatement(
                         "INSERT INTO question_options(question_id, position, content, is_correct) VALUES (?,?,?,?)")) {
                for (int p = 0; p < q.options().size(); p++) {
                    PreparedStatement ps = p < oldCount ? up : ins;
                    if (p < oldCount) {
                        up.setString(1, q.options().get(p));
                        up.setInt(2, p == q.correctIndex() ? 1 : 0);
                        up.setLong(3, id);
                        up.setInt(4, p);
                    } else {
                        ins.setLong(1, id);
                        ins.setInt(2, p);
                        ins.setString(3, q.options().get(p));
                        ins.setInt(4, p == q.correctIndex() ? 1 : 0);
                    }
                    ps.executeUpdate();
                }
            }
            if (q.options().size() < oldCount) {
                try (PreparedStatement del = c.prepareStatement(
                        "DELETE FROM question_options WHERE question_id = ? AND position >= ?")) {
                    del.setLong(1, id);
                    del.setInt(2, q.options().size());
                    del.executeUpdate();
                }
            }
            return null;
        });
    }

    /** Tạo câu mới thay câu cũ (câu cũ xóa mềm); phòng còn ở bản nháp chuyển sang dùng câu mới. @return id câu mới */
    public long replace(long oldId, NewQuestion q, long adminId) {
        return db.inTransaction(c -> {
            long now = System.currentTimeMillis();
            long newId = insert(c, q, adminId, now);
            try (PreparedStatement move = c.prepareStatement("UPDATE exam_questions SET question_id = ? WHERE question_id = ? "
                         + "AND exam_id IN (SELECT id FROM exams WHERE status = 'DRAFT')");
                 PreparedStatement del = c.prepareStatement("UPDATE questions SET is_deleted = 1, updated_at = ? WHERE id = ?")) {
                move.setLong(1, newId);
                move.setLong(2, oldId);
                move.executeUpdate();
                del.setLong(1, now);
                del.setLong(2, oldId);
                del.executeUpdate();
            }
            return newId;
        });
    }

    /** Xóa mềm: kỳ thi cũ vẫn xem lại được, kỳ thi mới không rút câu này nữa. */
    public boolean softDelete(long id) {
        return executeUpdate("UPDATE questions SET is_deleted = 1, updated_at = ? WHERE id = ? AND is_deleted = 0",
                System.currentTimeMillis(), id) == 1;
    }

    public int optionCount(long id) {
        try (Connection c = db.getConnection()) {
            return optionCount(c, id);
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    /** Câu hỏi có thuộc kỳ thi nào ở các trạng thái cho trước không. */
    public boolean usedInExam(long id, String... statuses) {
        StringBuilder sql = new StringBuilder("SELECT TOP 1 1 FROM exam_questions eq JOIN exams e ON e.id = eq.exam_id "
                + "WHERE eq.question_id = ?");
        if (statuses.length > 0) {
            sql.append(" AND e.status IN (").append(String.join(",", Collections.nCopies(statuses.length, "?"))).append(")");
        }
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql.toString())) {
            ps.setLong(1, id);
            for (int i = 0; i < statuses.length; i++) ps.setString(i + 2, statuses[i]);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    /** Câu chưa xóa, đủ để so trùng: id, nội dung, các phương án theo thứ tự, vị trí đáp án đúng. */
    public record StoredQuestion(long id, String content, List<String> options, int correctIndex) { }

    /** Mọi câu chưa xóa, theo id tăng dần (câu cũ trước). */
    public List<StoredQuestion> allActive() {
        try (Connection c = db.getConnection()) {
            Map<Long, String> contents = new LinkedHashMap<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT id, content FROM questions WHERE is_deleted = 0 ORDER BY id");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) contents.put(rs.getLong(1), rs.getString(2));
            }
            Map<Long, List<String>> opts = new java.util.HashMap<>();
            Map<Long, Integer> correct = new java.util.HashMap<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT o.question_id, o.content, o.is_correct FROM question_options o JOIN questions q ON q.id = o.question_id "
                            + "WHERE q.is_deleted = 0 ORDER BY o.question_id, o.position");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    List<String> l = opts.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>());
                    if (rs.getInt(3) == 1) correct.put(rs.getLong(1), l.size());
                    l.add(rs.getString(2));
                }
            }
            List<StoredQuestion> list = new ArrayList<>(contents.size());
            contents.forEach((id, content) -> list.add(new StoredQuestion(id, content,
                    opts.getOrDefault(id, List.of()), correct.getOrDefault(id, -1))));
            return list;
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    // ------------------------------------------------------------------ nội bộ

    private long insert(Connection c, NewQuestion q, long adminId, long now) throws SQLException {
        long id;
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO questions(content, topic, created_by, created_at, updated_at, difficulty) VALUES (?,?,?,?,?,?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, q.content());
            ps.setString(2, q.topic());
            ps.setLong(3, adminId);
            ps.setLong(4, now);
            ps.setLong(5, now);
            ps.setInt(6, q.level());
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                id = keys.getLong(1);
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO question_options(question_id, position, content, is_correct) VALUES (?,?,?,?)")) {
            for (int p = 0; p < q.options().size(); p++) {
                ps.setLong(1, id);
                ps.setInt(2, p);
                ps.setString(3, q.options().get(p));
                ps.setInt(4, p == q.correctIndex() ? 1 : 0);
                ps.addBatch();
            }
            ps.executeBatch();
        }
        return id;
    }

    private static int optionCount(Connection c, long id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM question_options WHERE question_id = ?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    private static Map<Long, List<OptionAdminDto>> loadOptions(Connection c, List<Long> ids) throws SQLException {
        Map<Long, List<OptionAdminDto>> map = new LinkedHashMap<>();
        if (ids.isEmpty()) return map;
        String in = String.join(",", Collections.nCopies(ids.size(), "?"));
        try (PreparedStatement ps = c.prepareStatement("SELECT question_id, id, content, is_correct FROM question_options "
                + "WHERE question_id IN (" + in + ") ORDER BY question_id, position")) {
            for (int i = 0; i < ids.size(); i++) ps.setLong(i + 1, ids.get(i));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    map.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                       .add(new OptionAdminDto(rs.getLong(2), rs.getString(3), rs.getInt(4) == 1));
                }
            }
        }
        return map;
    }

    private static void bindFilter(PreparedStatement ps, String keyword, String like, String topic) throws SQLException {
        ps.setString(1, keyword);
        ps.setString(2, like);
        ps.setString(3, topic);
        ps.setString(4, topic);
    }

    private int executeUpdate(String sql, Object... params) {
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) ps.setObject(i + 1, params[i]);
            return ps.executeUpdate();
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }
}
