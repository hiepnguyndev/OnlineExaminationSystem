package vn.ltm.exam.server.db;

import org.sqlite.SQLiteConfig;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Cấp kết nối JDBC tới SQLite.
 *
 * Chiến lược đa luồng: MỖI thao tác mở một Connection riêng (try-with-resources) thay vì
 * dùng chung 1 Connection giữa các luồng. Kèm theo:
 *  - journal_mode=WAL (đặt trong schema.sql): người đọc không chặn người ghi.
 *  - busy_timeout=5000: khi 2 luồng cùng ghi, luồng sau chờ tối đa 5s thay vì lỗi ngay.
 *  - transaction IMMEDIATE: transaction xin khóa ghi ngay từ BEGIN, tránh lỗi SQLITE_BUSY
 *    khi nâng cấp từ khóa đọc lên khóa ghi giữa chừng.
 */
public class Database {
    private final String url;
    private final SQLiteConfig config;

    public Database(Path file) {
        this.url = "jdbc:sqlite:" + file.toAbsolutePath();
        this.config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        config.setBusyTimeout(5000);
        config.setTransactionMode(SQLiteConfig.TransactionMode.IMMEDIATE);
        config.setEncoding(SQLiteConfig.Encoding.UTF8);
    }

    public Connection getConnection() throws SQLException {
        return config.createConnection(url);
    }

    /** Chạy schema.sql (idempotent) mỗi lần server khởi động. */
    public void initSchema() throws IOException, SQLException {
        String sql;
        try (InputStream is = Database.class.getResourceAsStream("/db/schema.sql")) {
            if (is == null) throw new IOException("Không tìm thấy /db/schema.sql trong classpath");
            sql = new String(is.readAllBytes(), StandardCharsets.UTF_8);
        }
        // Bỏ chú thích "-- ..." rồi tách theo ';' (schema không có ';' trong chuỗi ký tự)
        String noComments = sql.replaceAll("--[^\\n]*", "");
        try (Connection c = getConnection(); Statement st = c.createStatement()) {
            for (String stmt : noComments.split(";")) {
                if (!stmt.isBlank()) st.execute(stmt.trim());
            }
        }
    }

    /** Thực thi một khối công việc trong 1 transaction; lỗi thì rollback. */
    public <T> T inTransaction(SqlFunction<Connection, T> work) {
        try (Connection c = getConnection()) {
            c.setAutoCommit(false);
            try {
                T result = work.apply(c);
                c.commit();
                return result;
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new DataAccessException(e);
        }
    }

    @FunctionalInterface
    public interface SqlFunction<A, R> {
        R apply(A a) throws SQLException;
    }
}
