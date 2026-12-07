package vn.ltm.exam.server.dao;

import vn.ltm.exam.server.dao.Rows.ProctorRow;
import vn.ltm.exam.server.dao.Rows.StudentRow;
import vn.ltm.exam.server.db.DataAccessException;
import vn.ltm.exam.server.db.Database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/** Phân công: giám thị ↔ phòng thi, thí sinh ↔ phòng thi. */
public class AssignmentDao {
    private final Database db;

    public AssignmentDao(Database db) {
        this.db = db;
    }

    public boolean isProctorAssigned(long examId, long proctorId) {
        return exists("SELECT 1 FROM room_proctors WHERE exam_id = ? AND proctor_id = ?", examId, proctorId);
    }

    public boolean isStudentAssigned(long examId, long studentId) {
        return exists("SELECT 1 FROM room_students WHERE exam_id = ? AND student_id = ?", examId, studentId);
    }

    public List<ProctorRow> proctorsOf(long examId) {
        String sql = "SELECT p.id, p.username, p.password_hash, p.salt, p.full_name FROM room_proctors rp "
                + "JOIN proctors p ON p.id = rp.proctor_id WHERE rp.exam_id = ? ORDER BY p.username";
        List<ProctorRow> list = new ArrayList<>();
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, examId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new ProctorRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5)));
                }
            }
            return list;
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    public List<StudentRow> studentsOf(long examId) {
        String sql = "SELECT s.id, s.student_code, s.full_name, s.class_name, s.password_hash, s.salt "
                + "FROM room_students rs JOIN students s ON s.id = rs.student_id WHERE rs.exam_id = ? "
                + "ORDER BY s.student_code";
        List<StudentRow> list = new ArrayList<>();
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, examId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new StudentRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                            rs.getString(5), rs.getString(6)));
                }
            }
            return list;
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    /** Thay toàn bộ danh sách giám thị của phòng. */
    public void setProctors(long examId, List<Long> proctorIds) {
        db.inTransaction(c -> {
            try (PreparedStatement del = c.prepareStatement("DELETE FROM room_proctors WHERE exam_id = ?");
                 PreparedStatement ins = c.prepareStatement(
                         "INSERT INTO room_proctors(exam_id, proctor_id) VALUES (?,?)")) {
                del.setLong(1, examId);
                del.executeUpdate();
                for (Long pid : proctorIds) {
                    ins.setLong(1, examId);
                    ins.setLong(2, pid);
                    ins.addBatch();
                }
                ins.executeBatch();
            }
            return null;
        });
    }

    /**
     * Thêm thí sinh vào phòng (bỏ qua người đã có). replace = true: xóa danh sách cũ trước
     * (chỉ xóa những thí sinh CHƯA có lượt thi để không làm mất bài đã làm).
     */
    public void assignStudents(long examId, List<Long> studentIds, boolean replace) {
        db.inTransaction(c -> {
            if (replace) {
                try (PreparedStatement del = c.prepareStatement(
                        "DELETE FROM room_students WHERE exam_id = ? AND student_id NOT IN "
                                + "(SELECT student_id FROM attempts WHERE exam_id = ?)")) {
                    del.setLong(1, examId);
                    del.setLong(2, examId);
                    del.executeUpdate();
                }
            }
            try (PreparedStatement ins = c.prepareStatement(
                    "INSERT INTO room_students(exam_id, student_id) SELECT ?, ? "
                            + "WHERE NOT EXISTS (SELECT 1 FROM room_students WHERE exam_id = ? AND student_id = ?)")) {
                for (Long sid : studentIds) {
                    ins.setLong(1, examId);
                    ins.setLong(2, sid);
                    ins.setLong(3, examId);
                    ins.setLong(4, sid);
                    ins.addBatch();
                }
                ins.executeBatch();
            }
            return null;
        });
    }

    private boolean exists(String sql, long a, long b) {
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, a);
            ps.setLong(2, b);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }
}
