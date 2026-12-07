package vn.ltm.exam.server.dao;

import vn.ltm.exam.server.dao.Rows.AdminRow;
import vn.ltm.exam.server.dao.Rows.ProctorRow;
import vn.ltm.exam.server.dao.Rows.StudentRow;
import vn.ltm.exam.server.db.DataAccessException;
import vn.ltm.exam.server.db.Database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Truy vấn tài khoản quản trị, giám thị và thí sinh. */
public class UserDao {
    private static final String STUDENT_COLS = "id, student_code, full_name, class_name, password_hash, salt";

    /** Thí sinh chuẩn bị ghi CSDL; passwordHash/salt = null nghĩa là giữ mật khẩu cũ (khi cập nhật). */
    public record NewStudent(String studentCode, String fullName, String className, String passwordHash, String salt) { }

    public record UpsertResult(int created, int updated) { }

    public record StudentPage(int total, List<StudentRow> items) { }

    private final Database db;

    public UserDao(Database db) {
        this.db = db;
    }

    // ------------------------------------------------------------ đăng nhập

    public Optional<AdminRow> findAdmin(String username) {
        String sql = "SELECT id, username, password_hash, salt, full_name FROM admins WHERE username = ?";
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, username);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return Optional.empty();
                return Optional.of(new AdminRow(rs.getLong(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5)));
            }
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    public Optional<ProctorRow> findProctor(String username) {
        String sql = "SELECT id, username, password_hash, salt, full_name FROM proctors WHERE username = ?";
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, username);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return Optional.empty();
                return Optional.of(new ProctorRow(rs.getLong(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5)));
            }
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    public Optional<StudentRow> findStudent(String studentCode) {
        String sql = "SELECT " + STUDENT_COLS + " FROM students WHERE student_code = ?";
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, studentCode);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(mapStudent(rs)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    /** Ghi lại mật khẩu đã băm (nâng cấp tài khoản chèn thẳng vào CSDL bằng mật khẩu thô "plain:..."). */
    public void updatePassword(String table, long id, String hash, String salt) {
        if (!table.equals("students") && !table.equals("proctors") && !table.equals("admins")) throw new IllegalArgumentException(table);
        String sql = "UPDATE " + table + " SET password_hash = ?, salt = ? WHERE id = ?";
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, hash);
            ps.setString(2, salt);
            ps.setLong(3, id);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    // ------------------------------------------------------------ giám thị

    /** @return id mới; ném DataAccessException (cause SQLException trùng khóa) nếu trùng tên đăng nhập */
    public long insertProctor(String username, String fullName, String hash, String salt, long now) {
        String sql = "INSERT INTO proctors(username, password_hash, salt, full_name, created_at) VALUES (?,?,?,?,?)";
        try (Connection c = db.getConnection();
             PreparedStatement ps = c.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, username);
            ps.setString(2, hash);
            ps.setString(3, salt);
            ps.setString(4, fullName);
            ps.setLong(5, now);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    public List<ProctorRow> listProctors() {
        String sql = "SELECT id, username, password_hash, salt, full_name FROM proctors ORDER BY username";
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            List<ProctorRow> list = new ArrayList<>();
            while (rs.next()) {
                list.add(new ProctorRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5)));
            }
            return list;
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    // ------------------------------------------------------------ thí sinh

    /**
     * Thêm mới hoặc cập nhật nhiều thí sinh trong MỘT transaction.
     * Mã SV đã có -> cập nhật họ tên, lớp (và mật khẩu nếu truyền hash); chưa có -> thêm mới.
     */
    public UpsertResult upsertStudents(List<NewStudent> list) {
        long now = System.currentTimeMillis();
        return db.inTransaction(c -> {
            int created = 0;
            int updated = 0;
            try (PreparedStatement upd = c.prepareStatement(
                         "UPDATE students SET full_name = ?, class_name = ? WHERE student_code = ?");
                 PreparedStatement updPw = c.prepareStatement(
                         "UPDATE students SET full_name = ?, class_name = ?, password_hash = ?, salt = ? "
                                 + "WHERE student_code = ?");
                 PreparedStatement ins = c.prepareStatement(
                         "INSERT INTO students(student_code, full_name, class_name, password_hash, salt, created_at) "
                                 + "VALUES (?,?,?,?,?,?)")) {
                for (NewStudent s : list) {
                    int n;
                    if (s.passwordHash() == null) {
                        upd.setString(1, s.fullName());
                        upd.setString(2, s.className());
                        upd.setString(3, s.studentCode());
                        n = upd.executeUpdate();
                    } else {
                        updPw.setString(1, s.fullName());
                        updPw.setString(2, s.className());
                        updPw.setString(3, s.passwordHash());
                        updPw.setString(4, s.salt());
                        updPw.setString(5, s.studentCode());
                        n = updPw.executeUpdate();
                    }
                    if (n > 0) {
                        updated++;
                        continue;
                    }
                    ins.setString(1, s.studentCode());
                    ins.setString(2, s.fullName());
                    ins.setString(3, s.className());
                    ins.setString(4, s.passwordHash());
                    ins.setString(5, s.salt());
                    ins.setLong(6, now);
                    ins.executeUpdate();
                    created++;
                }
            }
            return new UpsertResult(created, updated);
        });
    }

    public StudentPage listStudents(String keyword, String className, int limit) {
        String where = " WHERE (? IS NULL OR student_code LIKE ? OR full_name LIKE ?) AND (? IS NULL OR class_name = ?)";
        String like = keyword == null ? null : "%" + keyword.replace("[", "[[]").replace("%", "[%]") + "%";
        try (Connection c = db.getConnection()) {
            int total;
            try (PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM students" + where)) {
                bindStudentFilter(ps, keyword, like, className);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    total = rs.getInt(1);
                }
            }
            List<StudentRow> items = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT TOP (" + Math.max(1, limit) + ") " + STUDENT_COLS + " FROM students" + where
                            + " ORDER BY student_code")) {
                bindStudentFilter(ps, keyword, like, className);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) items.add(mapStudent(rs));
                }
            }
            return new StudentPage(total, items);
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    /** Mã SV -> id, chỉ gồm các mã có trong CSDL. */
    public Map<String, Long> findStudentIds(Collection<String> codes) {
        Map<String, Long> map = new HashMap<>();
        try (Connection c = db.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT id FROM students WHERE student_code = ?")) {
            for (String code : codes) {
                ps.setString(1, code);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) map.put(code, rs.getLong(1));
                }
            }
            return map;
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    public List<Long> findStudentIdsByClass(String className) {
        try (Connection c = db.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT id FROM students WHERE class_name = ?")) {
            ps.setString(1, className);
            try (ResultSet rs = ps.executeQuery()) {
                List<Long> ids = new ArrayList<>();
                while (rs.next()) ids.add(rs.getLong(1));
                return ids;
            }
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    private static void bindStudentFilter(PreparedStatement ps, String keyword, String like, String className)
            throws SQLException {
        ps.setString(1, keyword);
        ps.setString(2, like);
        ps.setString(3, like);
        ps.setString(4, className);
        ps.setString(5, className);
    }

    private static StudentRow mapStudent(ResultSet rs) throws SQLException {
        return new StudentRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6));
    }
}
