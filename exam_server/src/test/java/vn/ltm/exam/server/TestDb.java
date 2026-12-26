package vn.ltm.exam.server;

import vn.ltm.exam.server.db.Database;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Statement;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * CSDL cho kiểm thử. Mặc định là H2 trong bộ nhớ (chế độ tương thích SQL Server) với schema.sql được dịch sang cú pháp H2.
 * Đặt TEST_DB_URL / TEST_DB_USER / TEST_DB_PASSWORD để chạy đúng các test này trên SQL Server thật
 * (vd. jdbc:sqlserver://localhost:1433;databaseName=x;encrypt=true;trustServerCertificate=true). Mỗi test tự tạo một
 * database tên ExamTest_... rồi xóa, KHÔNG đụng tới database khác, kể cả tên ghi trong TEST_DB_URL.
 */
final class TestDb {
    static final boolean REAL = System.getenv("TEST_DB_URL") != null;

    private TestDb() { }

    static String newUrl() {
        String id = UUID.randomUUID().toString().substring(0, 8);
        return REAL ? System.getenv("TEST_DB_URL").replaceFirst("(?i)databaseName=[^;]+", "databaseName=ExamTest_" + id) : "jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=MSSQLServer;DATABASE_TO_UPPER=FALSE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000";
    }

    /** Mở CSDL; lần đầu (create = true) thì tạo bảng. */
    static Database open(String url, boolean create) throws Exception {
        if (REAL) {
            Database db = new Database(url, System.getenv("TEST_DB_USER"), System.getenv("TEST_DB_PASSWORD"));
            db.ensureDatabaseExists();
            db.initSchema();
            return db;
        }
        Database db = new Database(url, "sa", "");
        if (create) createH2Schema(db);
        return db;
    }

    static void drop(String url) throws Exception {
        Matcher m = Pattern.compile("(?i)databaseName=(ExamTest_[0-9a-f]{8})").matcher(url);
        if (!REAL || !m.find()) return;
        try (Connection c = java.sql.DriverManager.getConnection(m.replaceFirst("databaseName=master"),
                System.getenv("TEST_DB_USER"), System.getenv("TEST_DB_PASSWORD")); Statement st = c.createStatement()) {
            st.execute("ALTER DATABASE [" + m.group(1) + "] SET SINGLE_USER WITH ROLLBACK IMMEDIATE");
            st.execute("DROP DATABASE [" + m.group(1) + "]");
        }
    }

    private static void createH2Schema(Database db) throws Exception {
        String sql;
        try (InputStream in = TestDb.class.getResourceAsStream("/db/schema.sql")) {
            sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        sql = sql.replaceAll("--[^\\n]*", "").replace("dbo.", "").replaceAll("\\bN'", "'").replaceAll("\\bBIT\\b", "TINYINT")
                .replaceAll("NVARCHAR\\(MAX\\)", "VARCHAR(1000000)");
        Pattern statement = Pattern.compile("(?s)CREATE TABLE.*?\\n {4}\\);|ALTER TABLE.*?;|CREATE INDEX.*?;");
        try (Connection c = db.getConnection(); Statement st = c.createStatement()) {
            for (String batch : sql.split("(?im)^\\s*GO\\s*$")) {
                if (batch.contains("sys.check_constraints")) continue;       // chỉ để nâng cấp CSDL rất cũ
                Matcher m = statement.matcher(batch);
                while (m.find()) {
                    String s = m.group().replaceAll(";$", "");
                    Matcher add = Pattern.compile("(?s)ALTER TABLE (\\w+) ADD (.*)").matcher(s);
                    if (!add.matches()) { st.execute(s); continue; }
                    for (String col : add.group(2).split(",(?![^(]*\\))")) {      // H2: mỗi lần thêm một cột
                        st.execute("ALTER TABLE " + add.group(1) + " ADD COLUMN IF NOT EXISTS " + col.trim().replaceAll("CONSTRAINT df_\\w+ ", ""));
                    }
                }
            }
        }
    }
}
