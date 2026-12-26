package vn.ltm.exam.server;

import vn.ltm.exam.common.model.Enums.Role;
import vn.ltm.exam.common.net.Endpoints;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * Cấu hình server. Mỗi vai trò có một CỔNG riêng (mặc định: quản trị 2203, giám thị 1702, thí sinh 2009).
 *
 * Nguồn (ưu tiên từ dưới lên, nguồn sau ghi đè nguồn trước):
 *  1. Mặc định.
 *  2. File server.properties trong thư mục chạy:
 *       port.admin=2203
 *       port.proctor=1702
 *       port.student=2009
 *       port.web=8080                  (cổng trang web + WebSocket cho thí sinh dùng trình duyệt; 0 = tắt)
 *       db.url=jdbc:sqlserver://localhost:1433;databaseName=ExamDB;encrypt=true;trustServerCertificate=true
 *       db.user=sa
 *       db.password=...
 *       tls.keystore=server.p12        (bỏ trống = không mã hóa)
 *       tls.password=changeit
 *       admin.password=...             (mật khẩu tài khoản admin, đặt lại mỗi lần khởi động, tối thiểu 8 ký tự)
 *       seed.demo=false                (true = CHẾ ĐỘ CHẠY THỬ: tạo dữ liệu mẫu, bỏ qua các kiểm tra an toàn)
 *       allow.plaintext=false          (true = chấp nhận chạy không có TLS, chỉ dùng trong LAN tin cậy)
 *       trusted.proxies=               (tên máy/IP của proxy được tin header CF-Connecting-IP, cách nhau dấu phẩy)
 *  3. Biến môi trường (dùng trong Docker): ADMIN_PORT, PROCTOR_PORT, STUDENT_PORT, WEB_PORT, DB_URL, DB_USER, DB_PASSWORD,
 *     TLS_KEYSTORE, TLS_PASSWORD, ADMIN_PASSWORD, SEED_DEMO, ALLOW_PLAINTEXT, TRUSTED_PROXIES.
 *  4. Tham số dòng lệnh:
 *       java -jar exam_server.jar [--admin-port N] [--proctor-port N] [--student-port N] [--web-port N]
 *                                 [--tls keystore.p12 matkhau] [--db-url URL] [--db-user USER] [--db-pass PASS]
 */
public record ServerConfig(int adminPort, int proctorPort, int studentPort, int webPort,
                           String dbUrl, String dbUser, String dbPassword,
                           Path keyStore, String keyPassword,
                           String adminPassword, boolean seedDemo,
                           boolean allowPlaintext, List<String> trustedProxies) {

    public static final String FILE = "server.properties";
    public static final int DEFAULT_WEB_PORT = 8080;
    public static final String DEFAULT_DB_URL =
            "jdbc:sqlserver://localhost:1433;databaseName=ExamDB;encrypt=true;trustServerCertificate=true";
    /** Mỗi kết nối chiếm 1 luồng (blocking I/O). */
    public static final int MAX_STUDENT_CLIENTS = 300;
    public static final int MAX_PROCTOR_CLIENTS = 100;
    public static final int MAX_ADMIN_CLIENTS = 20;
    /** Hai mật khẩu mặc định của các bản cũ, đã công khai trên GitHub nên không được dùng khi thi thật. */
    public static final String DEFAULT_ADMIN_PASSWORD = "admin123";
    public static final String DEFAULT_DB_PASSWORD = "Exam@12345";
    public static final int MIN_ADMIN_PASSWORD = 8;

    /** Các lý do KHÔNG được phép chạy thật với cấu hình này (rỗng = ổn). */
    public List<String> insecurities() {
        List<String> list = new ArrayList<>();
        if (DEFAULT_DB_PASSWORD.equals(dbPassword)) {
            list.add("Mật khẩu CSDL đang là giá trị mặc định công khai: đổi MSSQL_SA_PASSWORD (xem README, mục Nâng cấp)");
        }
        if (!tls() && !allowPlaintext) {
            list.add("Chưa có chứng chỉ TLS nên mật khẩu và bài thi đi qua mạng dạng chữ thường: đặt chứng chỉ vào certs/,"
                    + " hoặc ALLOW_PLAINTEXT=true nếu chấp nhận chạy trong LAN tin cậy (khi đó camera không dùng được)");
        }
        return list;
    }

    public boolean strongAdminPassword() {
        return adminPassword.length() >= MIN_ADMIN_PASSWORD && !DEFAULT_ADMIN_PASSWORD.equals(adminPassword);
    }

    public boolean tls() {
        return keyStore != null;
    }

    public int portOf(Role role) {
        return switch (role) {
            case ADMIN -> adminPort;
            case PROCTOR -> proctorPort;
            case STUDENT -> studentPort;
        };
    }

    public int maxClientsOf(Role role) {
        return switch (role) {
            case ADMIN -> MAX_ADMIN_CLIENTS;
            case PROCTOR -> MAX_PROCTOR_CLIENTS;
            case STUDENT -> MAX_STUDENT_CLIENTS;
        };
    }

    public static ServerConfig fromArgs(String[] args) {
        return fromSources(args, System.getenv());
    }

    static ServerConfig fromSources(String[] args, Map<String, String> env) {
        Properties p = new Properties();
        Path file = Path.of(FILE);
        if (Files.isRegularFile(file)) {
            try (InputStream in = Files.newInputStream(file)) {
                p.load(in);
            } catch (IOException e) {
                throw new IllegalStateException("Không đọc được " + FILE + ": " + e.getMessage(), e);
            }
        }
        int adminPort = port(env, "ADMIN_PORT", p, "port.admin", Endpoints.ADMIN_PORT);
        int proctorPort = port(env, "PROCTOR_PORT", p, "port.proctor", Endpoints.PROCTOR_PORT);
        int studentPort = port(env, "STUDENT_PORT", p, "port.student", Endpoints.STUDENT_PORT);
        int webPort = port(env, "WEB_PORT", p, "port.web", DEFAULT_WEB_PORT);
        String dbUrl = text(env, "DB_URL", p, "db.url", DEFAULT_DB_URL);
        String dbUser = text(env, "DB_USER", p, "db.user", "sa");
        String dbPass = text(env, "DB_PASSWORD", p, "db.password", "");
        String ks = text(env, "TLS_KEYSTORE", p, "tls.keystore", "");
        String ksPass = text(env, "TLS_PASSWORD", p, "tls.password", "changeit");
        String adminPass = text(env, "ADMIN_PASSWORD", p, "admin.password", DEFAULT_ADMIN_PASSWORD);
        boolean seed = Boolean.parseBoolean(text(env, "SEED_DEMO", p, "seed.demo", "false"));
        boolean plain = Boolean.parseBoolean(text(env, "ALLOW_PLAINTEXT", p, "allow.plaintext", "false"));
        List<String> proxies = Arrays.stream(text(env, "TRUSTED_PROXIES", p, "trusted.proxies", "").split(","))
                .map(String::trim).filter(x -> !x.isEmpty()).toList();

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--tls" -> {
                    require(args, i, 2, "--tls <keystore.p12> <mật khẩu>");
                    ks = args[++i];
                    ksPass = args[++i];
                }
                case "--admin-port" -> { require(args, i, 1, "--admin-port <cổng>"); adminPort = Integer.parseInt(args[++i]); }
                case "--proctor-port" -> { require(args, i, 1, "--proctor-port <cổng>"); proctorPort = Integer.parseInt(args[++i]); }
                case "--student-port" -> { require(args, i, 1, "--student-port <cổng>"); studentPort = Integer.parseInt(args[++i]); }
                case "--web-port" -> { require(args, i, 1, "--web-port <cổng, 0 = tắt>"); webPort = Integer.parseInt(args[++i]); }
                case "--db-url" -> { require(args, i, 1, "--db-url <jdbc url>"); dbUrl = args[++i]; }
                case "--db-user" -> { require(args, i, 1, "--db-user <tên>"); dbUser = args[++i]; }
                case "--db-pass" -> { require(args, i, 1, "--db-pass <mật khẩu>"); dbPass = args[++i]; }
                default -> throw new IllegalArgumentException("Tham số không hợp lệ: " + args[i]
                        + " (cổng được đặt bằng --admin-port/--proctor-port/--student-port)");
            }
        }
        if (adminPort == proctorPort || adminPort == studentPort || proctorPort == studentPort) {
            throw new IllegalArgumentException("Ba cổng (quản trị/giám thị/thí sinh) phải khác nhau");
        }
        if (webPort < 0 || (webPort > 0 && (webPort == adminPort || webPort == proctorPort || webPort == studentPort))) {
            throw new IllegalArgumentException("Cổng web phải khác ba cổng còn lại (hoặc 0 để tắt)");
        }
        return new ServerConfig(adminPort, proctorPort, studentPort, webPort, dbUrl, dbUser, dbPass,
                ks.isEmpty() ? null : Path.of(ks), ksPass, adminPass, seed, plain, proxies);
    }

    private static String text(Map<String, String> env, String envKey, Properties p, String propKey, String def) {
        String e = env.get(envKey);
        if (e != null && !e.isBlank()) return e.trim();
        return p.getProperty(propKey, def).trim();
    }

    private static int port(Map<String, String> env, String envKey, Properties p, String propKey, int def) {
        return Integer.parseInt(text(env, envKey, p, propKey, String.valueOf(def)));
    }

    private static void require(String[] args, int i, int n, String usage) {
        if (i + n >= args.length) throw new IllegalArgumentException("Cú pháp: " + usage);
    }

    /** URL để in log: ẩn mật khẩu nếu người dùng ghi password=... trong URL. */
    public String dbUrlForLog() {
        return dbUrl.replaceAll("(?i)(password=)[^;]*", "$1***");
    }
}
