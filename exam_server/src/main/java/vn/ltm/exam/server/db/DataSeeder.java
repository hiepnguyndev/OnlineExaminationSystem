package vn.ltm.exam.server.db;

import vn.ltm.exam.server.security.PasswordHasher;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * Tạo dữ liệu mẫu khi CSDL còn trống (chưa có giám thị nào):
 *  - Quản trị: admin / (ADMIN_PASSWORD, mặc định admin123)
 *  - Giám thị mẫu: giamthi1 / 123456 – được phân công phòng P101
 *  - 60 thí sinh: SV001..SV060, mật khẩu 123456 – được phân vào phòng P101
 *  - 10 câu hỏi Lập trình mạng
 *  - Kỳ thi "Thi thử Lập trình mạng", mã phòng P101, 30 phút, 10 câu, trạng thái DRAFT
 * (GĐ 3-5 giám thị sẽ tự tạo câu hỏi/kỳ thi; dữ liệu mẫu chỉ để chạy thử.)
 */
public class DataSeeder {
    private static final String[][] QUESTIONS = {
            // nội dung, A, B, C, D, đáp án đúng (0-3)
            {"Lớp nào dùng để lắng nghe kết nối TCP phía server?", "Socket", "ServerSocket", "DatagramSocket", "URLConnection", "1"},
            {"Cổng mặc định của HTTP là?", "21", "25", "80", "443", "2"},
            {"Giao thức nào KHÔNG đảm bảo thứ tự gói tin?", "TCP", "UDP", "HTTP", "FTP", "1"},
            {"Phương thức nào của ServerSocket chặn cho đến khi có client kết nối?", "listen()", "connect()", "accept()", "bind()", "2"},
            {"Địa chỉ 127.0.0.1 là gì?", "Địa chỉ broadcast", "Địa chỉ loopback", "Địa chỉ gateway", "Địa chỉ multicast", "1"},
            {"TCP thiết lập kết nối bằng cơ chế nào?", "Bắt tay 2 bước", "Bắt tay 3 bước", "Bắt tay 4 bước", "Không cần bắt tay", "1"},
            {"Lớp nào giúp chạy nhiều tác vụ bằng một nhóm luồng có sẵn?", "Thread", "Runnable", "ExecutorService", "Timer", "2"},
            {"Cấu trúc nào an toàn luồng?", "HashMap", "ArrayList", "ConcurrentHashMap", "TreeMap", "2"},
            {"TLS dùng để làm gì?", "Nén dữ liệu", "Mã hóa đường truyền", "Định tuyến gói tin", "Phân giải tên miền", "1"},
            {"DNS dùng để?", "Cấp phát IP động", "Phân giải tên miền thành IP", "Truyền file", "Gửi email", "1"},
    };

    private final Database db;
    private final String adminPassword;
    private final boolean demo;

    /**
     * @param adminPassword mật khẩu của tài khoản admin được tạo ở lần chạy đầu
     * @param demo          true = tạo thêm giám thị, thí sinh, câu hỏi, kỳ thi và phòng thi mẫu
     */
    public DataSeeder(Database db, String adminPassword, boolean demo) {
        this.db = db;
        this.adminPassword = adminPassword;
        this.demo = demo;
    }

    /** @return true nếu đã tạo dữ liệu mẫu */
    public boolean seedIfEmpty() {
        return db.inTransaction(c -> {
            try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM admins")) {
                if (rs.next() && rs.getInt(1) > 0) return false;
            }
            long now = System.currentTimeMillis();
            long adminId = insertAdmin(c, "admin", adminPassword, "Quản trị viên", now);
            if (!demo) return true;
            List<Long> studentIds = insertStudents(c, now);
            long proctorId = insertProctor(c, "giamthi1", "123456", "Giám thị 1", now);
            long seriesId = insertSeries(c, adminId, now);
            long examId = insertExam(c, adminId, seriesId, now);
            insertQuestions(c, adminId, examId, now);
            assign(c, examId, proctorId, studentIds);
            return true;
        });
    }

    private long insertAdmin(Connection c, String user, String pass, String name, long now) throws SQLException {
        String salt = PasswordHasher.newSalt();
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO admins(username, password_hash, salt, full_name, created_at) VALUES (?,?,?,?,?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, user);
            ps.setString(2, PasswordHasher.hash(pass, salt));
            ps.setString(3, salt);
            ps.setString(4, name);
            ps.setLong(5, now);
            ps.executeUpdate();
            return generatedId(ps);
        }
    }

    private long insertProctor(Connection c, String user, String pass, String name, long now) throws SQLException {
        String salt = PasswordHasher.newSalt();
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO proctors(username, password_hash, salt, full_name, created_at) VALUES (?,?,?,?,?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, user);
            ps.setString(2, PasswordHasher.hash(pass, salt));
            ps.setString(3, salt);
            ps.setString(4, name);
            ps.setLong(5, now);
            ps.executeUpdate();
            return generatedId(ps);
        }
    }

    private long insertSeries(Connection c, long adminId, long now) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO exam_series(name, created_by, created_at) VALUES (?,?,?)", Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, "Kỳ thi mẫu – Lập trình mạng");
            ps.setLong(2, adminId);
            ps.setLong(3, now);
            ps.executeUpdate();
            return generatedId(ps);
        }
    }

    /** Gán giám thị và toàn bộ thí sinh mẫu vào phòng mẫu. */
    private void assign(Connection c, long examId, long proctorId, List<Long> studentIds) throws SQLException {
        try (PreparedStatement p = c.prepareStatement("INSERT INTO room_proctors(exam_id, proctor_id) VALUES (?,?)");
             PreparedStatement s = c.prepareStatement("INSERT INTO room_students(exam_id, student_id) VALUES (?,?)")) {
            p.setLong(1, examId);
            p.setLong(2, proctorId);
            p.executeUpdate();
            for (Long id : studentIds) {
                s.setLong(1, examId);
                s.setLong(2, id);
                s.addBatch();
            }
            s.executeBatch();
        }
    }

    private List<Long> insertStudents(Connection c, long now) throws SQLException {
        List<Long> ids = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO students(student_code, full_name, class_name, password_hash, salt, created_at) "
                        + "VALUES (?,?,?,?,?,?)", Statement.RETURN_GENERATED_KEYS)) {
            for (int i = 1; i <= 60; i++) {
                String salt = PasswordHasher.newSalt();
                ps.setString(1, String.format("SV%03d", i));
                ps.setString(2, "Sinh viên " + i);
                ps.setString(3, "D21CQCN0" + (1 + i % 2));
                ps.setString(4, PasswordHasher.hash("123456", salt));
                ps.setString(5, salt);
                ps.setLong(6, now);
                ps.executeUpdate();
                ids.add(generatedId(ps));
            }
        }
        return ids;
    }

    private long insertExam(Connection c, long adminId, long seriesId, long now) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO exams(name, room_code, duration_minutes, question_count, shuffle_questions, "
                        + "shuffle_options, allow_late_join, status, created_by, created_at, series_id) "
                        + "VALUES (?, 'P101', 30, ?, 1, 1, 1, 'DRAFT', ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, "Phòng P101");
            ps.setInt(2, QUESTIONS.length);
            ps.setLong(3, adminId);
            ps.setLong(4, now);
            ps.setLong(5, seriesId);
            ps.executeUpdate();
            return generatedId(ps);
        }
    }

    private void insertQuestions(Connection c, long adminId, long examId, long now) throws SQLException {
        try (PreparedStatement q = c.prepareStatement(
                     "INSERT INTO questions(content, topic, created_by, created_at, updated_at) VALUES (?, N'Mạng', ?, ?, ?)",
                     Statement.RETURN_GENERATED_KEYS);
             PreparedStatement o = c.prepareStatement(
                     "INSERT INTO question_options(question_id, position, content, is_correct) VALUES (?,?,?,?)");
             PreparedStatement eq = c.prepareStatement(
                     "INSERT INTO exam_questions(exam_id, question_id, order_no) VALUES (?,?,?)")) {
            for (int i = 0; i < QUESTIONS.length; i++) {
                String[] row = QUESTIONS[i];
                q.setString(1, row[0]);
                q.setLong(2, adminId);
                q.setLong(3, now);
                q.setLong(4, now);
                q.executeUpdate();
                long qid = generatedId(q);
                int correct = Integer.parseInt(row[5]);
                for (int p = 0; p < 4; p++) {
                    o.setLong(1, qid);
                    o.setInt(2, p);
                    o.setString(3, row[1 + p]);
                    o.setInt(4, p == correct ? 1 : 0);
                    o.addBatch();
                }
                o.executeBatch();
                eq.setLong(1, examId);
                eq.setLong(2, qid);
                eq.setInt(3, i);
                eq.executeUpdate();
            }
        }
    }

    private static long generatedId(PreparedStatement ps) throws SQLException {
        try (ResultSet keys = ps.getGeneratedKeys()) {
            if (!keys.next()) throw new SQLException("Không lấy được id vừa tạo");
            return keys.getLong(1);
        }
    }
}
