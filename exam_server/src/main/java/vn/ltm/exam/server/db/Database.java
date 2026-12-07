package vn.ltm.exam.server.db;

import vn.ltm.exam.common.util.Console;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Cấp kết nối JDBC tới SQL Server.
 *
 * Chiến lược đa luồng:
 *  - Dùng ConnectionPool (tối đa POOL_SIZE kết nối) – mỗi thao tác mượn 1 kết nối rồi trả lại
 *    (try-with-resources), không chia sẻ 1 Connection giữa nhiều luồng.
 *  - Database được tạo với READ_COMMITTED_SNAPSHOT ON: người đọc không bị chặn bởi người đang ghi
 *    (nhiều thí sinh lưu đáp án trong khi giám thị xem bảng điểm).
 *  - Transaction bị SQL Server chọn làm "nạn nhân deadlock" (lỗi 1205) được tự chạy lại tối đa 3 lần.
 */
public class Database implements AutoCloseable {
    public static final int POOL_SIZE = 20;
    private static final int DEADLOCK_ERROR = 1205;
    private static final int MAX_TX_ATTEMPTS = 3;
    private static final Pattern DB_NAME = Pattern.compile("(?i)databaseName=([^;]+)");

    private final String url;
    private final String user;
    private final String password;
    private final ConnectionPool pool;

    public Database(String url, String user, String password) {
        this.url = url;
        this.user = user;
        this.password = password;
        this.pool = new ConnectionPool(url, user, password, POOL_SIZE);
    }

    public Connection getConnection() throws SQLException {
        return pool.borrow();
    }

    /**
     * SQL Server: nếu database trong URL (databaseName=ExamDB) chưa tồn tại thì tạo mới,
     * collation Vietnamese_CI_AS (so sánh/sắp xếp tiếng Việt đúng, không phân biệt hoa thường).
     * Cần quyền CREATE DATABASE (vd. tài khoản sa); nếu không có quyền, hãy tạo database bằng tay.
     */
    public void ensureDatabaseExists() throws SQLException {
        if (!url.startsWith("jdbc:sqlserver:")) return;
        Matcher m = DB_NAME.matcher(url);
        if (!m.find()) return;
        String name = m.group(1).trim();
        if (!name.matches("[A-Za-z0-9_]+")) throw new SQLException("Tên database không hợp lệ: " + name);
        String masterUrl = m.replaceFirst("databaseName=master");
        try (Connection c = DriverManager.getConnection(masterUrl, user, password);
             Statement st = c.createStatement()) {
            try (ResultSet rs = st.executeQuery("SELECT DB_ID(N'" + name + "')")) {
                rs.next();
                if (rs.getObject(1) != null) return;
            }
            st.execute("CREATE DATABASE [" + name + "] COLLATE Vietnamese_CI_AS");
            st.execute("ALTER DATABASE [" + name + "] SET READ_COMMITTED_SNAPSHOT ON");
            Console.OUT.println("[Server] Đã tạo database " + name);
        }
    }

    /**
     * Chạy schema.sql. Mọi khối trong script đều idempotent (IF OBJECT_ID(...) IS NULL, IF COL_LENGTH(...)),
     * nên chạy ở MỖI lần khởi động: CSDL trống thì tạo bảng, CSDL cũ thì được nâng cấp (thêm bảng/cột mới).
     * Script gồm nhiều "batch" T-SQL ngăn cách bằng dòng GO (GO là lệnh của SSMS/sqlcmd, không phải SQL,
     * nên phải tự tách trước khi gửi qua JDBC).
     * @return true nếu CSDL còn trống trước đó (vừa tạo mới lược đồ)
     */
    public boolean initSchema() throws IOException, SQLException {
        try (Connection c = getConnection(); Statement st = c.createStatement()) {
            boolean fresh;
            try (ResultSet rs = st.executeQuery(
                    "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE UPPER(TABLE_NAME) = 'ADMINS'")) {
                rs.next();
                fresh = rs.getInt(1) == 0;
            }
            String sql;
            try (InputStream is = Database.class.getResourceAsStream("/db/schema.sql")) {
                if (is == null) throw new IOException("Không tìm thấy /db/schema.sql trong classpath");
                sql = new String(is.readAllBytes(), StandardCharsets.UTF_8);
            }
            for (String batch : sql.split("(?im)^\\s*GO\\s*$")) {
                if (!batch.replaceAll("--[^\\n]*", "").isBlank()) st.execute(batch);
            }
            return fresh;
        }
    }

    /** Thực thi một khối công việc trong 1 transaction; lỗi thì rollback; deadlock thì thử lại. */
    public <T> T inTransaction(SqlFunction<Connection, T> work) {
        for (int attempt = 1; ; attempt++) {
            try (Connection c = getConnection()) {
                c.setAutoCommit(false);
                try {
                    T result = work.apply(c);
                    c.commit();
                    return result;
                } catch (SQLException | RuntimeException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
            } catch (SQLException e) {
                if (isDeadlock(e) && attempt < MAX_TX_ATTEMPTS) {
                    sleepQuietly(20L * attempt);
                    continue;
                }
                throw new DataAccessException(e);
            }
        }
    }

    /** Lỗi vi phạm khóa chính / UNIQUE (SQL Server 2627, 2601; chuẩn SQLState lớp 23). */
    public static boolean isDuplicateKey(SQLException e) {
        return e.getErrorCode() == 2627 || e.getErrorCode() == 2601
                || (e.getSQLState() != null && e.getSQLState().startsWith("23"));
    }

    private static boolean isDeadlock(SQLException e) {
        return e.getErrorCode() == DEADLOCK_ERROR || "40001".equals(e.getSQLState());
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        pool.close();
    }

    @FunctionalInterface
    public interface SqlFunction<A, R> {
        R apply(A a) throws SQLException;
    }
}
