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
import java.util.Map;
import java.util.Set;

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

    /**
     * Mã phòng thí sinh được phân vào và đang mở/đang thi (ưu tiên phòng đang thi, rồi phòng mở sớm nhất).
     * Rỗng nếu chưa có phòng nào sẵn sàng.
     */
    public java.util.Optional<String> activeRoomCodeOf(long studentId) {
        String sql = "SELECT TOP 1 e.room_code FROM room_students rs JOIN exams e ON e.id = rs.exam_id "
                + "WHERE rs.student_id = ? AND e.status IN ('OPEN','RUNNING') "
                + "AND NOT EXISTS (SELECT 1 FROM attempts a WHERE a.exam_id = e.id AND a.student_id = rs.student_id "
                + "AND a.status IN ('SUBMITTED','AUTO_SUBMITTED')) "
                + "ORDER BY CASE e.status WHEN 'RUNNING' THEN 0 ELSE 1 END, e.started_at, e.id";
        return firstCode(sql, studentId);
    }

    /** Phòng thí sinh nộp bài gần nhất – đăng nhập lại để xem kết quả khi không còn phòng nào phải thi. */
    public java.util.Optional<String> lastSubmittedRoomCodeOf(long studentId) {
        return firstCode("SELECT TOP 1 e.room_code FROM attempts a JOIN exams e ON e.id = a.exam_id "
                + "WHERE a.student_id = ? AND a.status IN ('SUBMITTED','AUTO_SUBMITTED') ORDER BY a.submitted_at DESC", studentId);
    }

    private java.util.Optional<String> firstCode(String sql, long studentId) {
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, studentId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? java.util.Optional.of(rs.getString(1)) : java.util.Optional.empty();
            }
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    public List<ProctorRow> proctorsOf(long examId) {
        String sql = "SELECT p.id, p.username, p.password_hash, p.salt, p.full_name, p.is_locked FROM room_proctors rp "
                + "JOIN proctors p ON p.id = rp.proctor_id WHERE rp.exam_id = ? ORDER BY p.username";
        List<ProctorRow> list = new ArrayList<>();
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, examId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new ProctorRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                            rs.getInt(6) == 1));
                }
            }
            return list;
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    public List<StudentRow> studentsOf(long examId) {
        String sql = "SELECT s.id, s.student_code, s.full_name, s.class_name, s.password_hash, s.salt, s.is_locked "
                + "FROM room_students rs JOIN students s ON s.id = rs.student_id WHERE rs.exam_id = ? "
                + "ORDER BY s.student_code";
        List<StudentRow> list = new ArrayList<>();
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, examId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new StudentRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                            rs.getString(5), rs.getString(6), rs.getInt(7) == 1));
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

    /**
     * Trong các studentIds, ai đã thuộc một phòng KHÁC của cùng kỳ thi (series): studentId -> mã phòng đó.
     * Phòng không thuộc kỳ thi nào (seriesId null) thì không ràng buộc.
     */
    public Map<Long, String> inOtherRoomOfSeries(long examId, Long seriesId, java.util.Collection<Long> studentIds) {
        Map<Long, String> map = new java.util.HashMap<>();
        if (seriesId == null || studentIds.isEmpty()) return map;
        Set<Long> wanted = new java.util.HashSet<>(studentIds);
        String sql = "SELECT rs.student_id, e.room_code FROM room_students rs JOIN exams e ON e.id = rs.exam_id "
                + "WHERE e.series_id = ? AND e.id <> ?";
        try (Connection c = db.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, seriesId);
            ps.setLong(2, examId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long sid = rs.getLong(1);
                    if (wanted.contains(sid)) map.putIfAbsent(sid, rs.getString(2));
                }
            }
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
        return map;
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
