package vn.ltm.exam.server;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * Cấu hình server.
 *
 * Nguồn (ưu tiên từ trên xuống):
 *  1. Tham số dòng lệnh:
 *       java -jar exam-server.jar [port=5555] [--tls keystore.p12 matkhau]
 *                                 [--db-url URL] [--db-user USER] [--db-pass PASS]
 *  2. File server.properties trong thư mục chạy:
 *       server.port=5555
 *       db.url=jdbc:sqlserver://localhost:1433;databaseName=ExamDB;encrypt=true;trustServerCertificate=true
 *       db.user=sa
 *       db.password=...
 *       tls.keystore=server.p12        (bỏ trống = không mã hóa)
 *       tls.password=changeit
 *  3. Mặc định: cổng 5555, SQL Server trên máy này, database ExamDB.
 */
public record ServerConfig(int port, String dbUrl, String dbUser, String dbPassword, int maxClients,
                           Path keyStore, String keyPassword) {

    public static final String FILE = "server.properties";
    public static final int DEFAULT_PORT = 5555;
    public static final String DEFAULT_DB_URL =
            "jdbc:sqlserver://localhost:1433;databaseName=ExamDB;encrypt=true;trustServerCertificate=true";
    /** Mỗi kết nối chiếm 1 luồng (blocking I/O); 200 > yêu cầu 50 thí sinh/phòng, đủ cho vài phòng. */
    public static final int DEFAULT_MAX_CLIENTS = 200;

    public boolean tls() {
        return keyStore != null;
    }

    public static ServerConfig fromArgs(String[] args) {
        Properties p = new Properties();
        Path file = Path.of(FILE);
        if (Files.isRegularFile(file)) {
            try (InputStream in = Files.newInputStream(file)) {
                p.load(in);
            } catch (IOException e) {
                throw new IllegalStateException("Không đọc được " + FILE + ": " + e.getMessage(), e);
            }
        }
        int port = Integer.parseInt(p.getProperty("server.port", String.valueOf(DEFAULT_PORT)).trim());
        String dbUrl = p.getProperty("db.url", DEFAULT_DB_URL).trim();
        String dbUser = p.getProperty("db.user", "sa").trim();
        String dbPass = p.getProperty("db.password", "");
        String ks = p.getProperty("tls.keystore", "").trim();
        String ksPass = p.getProperty("tls.password", "changeit");

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--tls" -> {
                    require(args, i, 2, "--tls <keystore.p12> <mật khẩu>");
                    ks = args[++i];
                    ksPass = args[++i];
                }
                case "--db-url" -> { require(args, i, 1, "--db-url <jdbc url>"); dbUrl = args[++i]; }
                case "--db-user" -> { require(args, i, 1, "--db-user <tên>"); dbUser = args[++i]; }
                case "--db-pass" -> { require(args, i, 1, "--db-pass <mật khẩu>"); dbPass = args[++i]; }
                default -> {
                    if (args[i].startsWith("--")) throw new IllegalArgumentException("Tham số không hợp lệ: " + args[i]);
                    port = Integer.parseInt(args[i]);
                }
            }
        }
        return new ServerConfig(port, dbUrl, dbUser, dbPass, DEFAULT_MAX_CLIENTS,
                ks.isEmpty() ? null : Path.of(ks), ksPass);
    }

    private static void require(String[] args, int i, int n, String usage) {
        if (i + n >= args.length) throw new IllegalArgumentException("Cú pháp: " + usage);
    }

    /** URL để in log: ẩn mật khẩu nếu người dùng ghi password=... trong URL. */
    public String dbUrlForLog() {
        return dbUrl.replaceAll("(?i)(password=)[^;]*", "$1***");
    }
}
