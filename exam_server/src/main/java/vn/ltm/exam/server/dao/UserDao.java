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
    private static final String STUDENT_COLS = "id, student_code, full_name, class_name, password_hash, salt, is_locked";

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
        String sql = "SELECT id, username, password_hash, salt, full_name, is_locked FROM proctors WHERE username = ?";
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, username);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return Optional.empty();
                return Optional.of(new ProctorRow(rs.getLong(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getInt(6) == 1));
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

    public boolean hasAdmin() {
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM admins");
             ResultSet rs = ps.executeQuery()) {
            return rs.next() && rs.getInt(1) > 0;
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    /** Khóa / mở khóa. @param table "students" hoặc "proctors" */
    public void setLocked(String table, long id, boolean locked) {
        if (!table.equals("students") && !table.equals("proctors")) throw new IllegalArgumentException(table);
        try (Connection c = db.getConnection();
             PreparedStatement ps = c.prepareStatement("UPDATE " + table + " SET is_locked = ? WHERE id = ?")) {
            ps.setInt(1, locked ? 1 : 0);
            ps.setLong(2, id);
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
        String sql = "SELECT id, username, password_hash, salt, full_name, is_locked FROM proctors ORDER BY username";
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            List<ProctorRow> list = new ArrayList<>();
            while (rs.next()) {
                list.add(new ProctorRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                        rs.getInt(6) == 1));
            }
            return list;
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    /** Xóa giám thị (gỡ khỏi các phòng được phân công trước). @return tên đăng nhập đã xóa */
    public List<String> deleteProctors(Collection<Long> ids) {
        return db.inTransaction(c -> {
            List<String> deleted = new ArrayList<>();
            try (PreparedStatement find = c.prepareStatement("SELECT username FROM proctors WHERE id = ?");
                 PreparedStatement unassign = c.prepareStatement("DELETE FROM room_proctors WHERE proctor_id = ?");
                 PreparedStatement del = c.prepareStatement("DELETE FROM proctors WHERE id = ?")) {
                for (long id : ids) {
                    find.setLong(1, id);
                    String username;
                    try (ResultSet rs = find.executeQuery()) {
                        if (!rs.next()) continue;
                        username = rs.getString(1);
                    }
                    unassign.setLong(1, id);
                    unassign.executeUpdate();
                    del.setLong(1, id);
                    if (del.executeUpdate() > 0) deleted.add(username);
                }
            }
            return deleted;
        });
    }

    public record StudentDeleteResult(List<String> deleted, List<String> withAttempts) { }

    /**
     * Xóa thí sinh theo mã SV (gỡ khỏi các phòng trước). Thí sinh đã có bài làm thì KHÔNG xóa
     * để giữ kết quả thi; mã không tồn tại thì bỏ qua.
     */
    public StudentDeleteResult deleteStudents(Collection<String> codes) {
        return db.inTransaction(c -> {
            List<String> deleted = new ArrayList<>();
            List<String> kept = new ArrayList<>();
            try (PreparedStatement find = c.prepareStatement(
                         "SELECT s.id, CASE WHEN EXISTS (SELECT 1 FROM attempts a WHERE a.student_id = s.id) THEN 1 ELSE 0 END "
                                 + "FROM students s WHERE s.student_code = ?");
                 PreparedStatement unassign = c.prepareStatement("DELETE FROM room_students WHERE student_id = ?");
                 PreparedStatement del = c.prepareStatement("DELETE FROM students WHERE id = ?")) {
                for (String code : codes) {
                    find.setString(1, code);
                    long id;
                    try (ResultSet rs = find.executeQuery()) {
                        if (!rs.next()) continue;
                        if (rs.getInt(2) == 1) { kept.add(code); continue; }
                        id = rs.getLong(1);
                    }
                    unassign.setLong(1, id);
                    unassign.executeUpdate();
                    del.setLong(1, id);
                    if (del.executeUpdate() > 0) deleted.add(code);
                }
            }
            return new StudentDeleteResult(deleted, kept);
        });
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

    /** Các tên lớp khác rỗng đang có, sắp xếp tăng dần. */
    public List<String> listClassNames() {
        try (Connection c = db.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT DISTINCT class_name FROM students WHERE class_name IS NOT NULL AND class_name <> '' ORDER BY class_name");
             ResultSet rs = ps.executeQuery()) {
            List<String> names = new ArrayList<>();
            while (rs.next()) names.add(rs.getString(1));
            return names;
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    /** Các thí sinh có mã trong danh sách (mã không có trong CSDL thì bỏ qua). */
    public List<StudentRow> findStudents(Collection<String> codes) {
        List<StudentRow> list = new ArrayList<>();
        List<String> all = new ArrayList<>(codes);
        final int chunk = 1000;
        try (Connection c = db.getConnection()) {
            for (int from = 0; from < all.size(); from += chunk) {
                List<String> part = all.subList(from, Math.min(all.size(), from + chunk));
                String sql = "SELECT " + STUDENT_COLS + " FROM students WHERE student_code IN ("
                        + String.join(",", java.util.Collections.nCopies(part.size(), "?")) + ")";
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    for (int i = 0; i < part.size(); i++) ps.setString(i + 1, part.get(i));
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) list.add(mapStudent(rs));
                    }
                }
            }
            return list;
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    /** Mã SV -> id, chỉ gồm các mã có trong CSDL. */
    public Map<String, Long> findStudentIds(Collection<String> codes) {
        Map<String, Long> map = new HashMap<>();
        List<String> all = new ArrayList<>(codes);
        final int chunk = 1000;                      // SQL Server cho tối đa 2100 tham số mỗi câu lệnh
        try (Connection c = db.getConnection()) {
            for (int from = 0; from < all.size(); from += chunk) {
                List<String> part = all.subList(from, Math.min(all.size(), from + chunk));
                String sql = "SELECT student_code, id FROM students WHERE student_code IN ("
                        + String.join(",", java.util.Collections.nCopies(part.size(), "?")) + ")";
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    for (int i = 0; i < part.size(); i++) ps.setString(i + 1, part.get(i));
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) map.put(rs.getString(1).toUpperCase(), rs.getLong(2));
                    }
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
                rs.getString(5), rs.getString(6), rs.getInt(7) == 1);
    }
}
