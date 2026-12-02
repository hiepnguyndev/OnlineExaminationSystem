package vn.ltm.exam.server.dao;

import vn.ltm.exam.server.dao.Rows.AdminRow;
import vn.ltm.exam.server.dao.Rows.StudentRow;
import vn.ltm.exam.server.db.DataAccessException;
import vn.ltm.exam.server.db.Database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;

/** Truy vấn tài khoản giám thị và thí sinh. */
public class UserDao {
    private final Database db;

    public UserDao(Database db) {
        this.db = db;
    }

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

    public Optional<StudentRow> findStudent(String studentCode) {
        String sql = "SELECT id, student_code, full_name, class_name, password_hash, salt "
                + "FROM students WHERE student_code = ?";
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, studentCode);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return Optional.empty();
                return Optional.of(new StudentRow(rs.getLong(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getString(6)));
            }
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }
}
