package vn.ltm.exam.common.net;

import vn.ltm.exam.common.model.Enums.Role;

import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.NoSuchAlgorithmException;
import java.util.Properties;

/**
 * Cấu hình kết nối phía client (thí sinh, giám thị, quản trị).
 *
 * Nguồn (ưu tiên từ trên xuống):
 *  1. Tham số dòng lệnh: [host] [port] [--tls truststore.p12 matkhau] [--tls-system]
 *  2. File client.properties trong thư mục chạy:
 *       student.host=student.ngdhiep-fithau.id.vn   (hoặc admin.host / proctor.host)
 *       student.port=2009                           (hoặc admin.port / proctor.port)
 *       server.host=192.168.1.10                    (tùy chọn: một địa chỉ chung cho mọi vai trò, ví dụ IP LAN)
 *       tls.enabled=true                            (dùng chứng chỉ thật, vd. Let's Encrypt)
 *       tls.truststore=client_truststore.p12        (hoặc ghim chứng chỉ tự ký; bỏ trống nếu không dùng)
 *       tls.password=changeit
 *  3. Mặc định theo vai trò: xem {@link Endpoints}; không TLS.
 */
public record ConnectionConfig(String host, int port, Path trustStore, String trustPassword, boolean systemTls) {

    public static final String FILE = "client.properties";

    public ConnectionConfig(String host, int port, Path trustStore, String trustPassword) {
        this(host, port, trustStore, trustPassword, false);
    }

    public boolean tls() {
        return trustStore != null || systemTls;
    }

    public ConnectionConfig withHostPort(String newHost, int newPort) {
        return new ConnectionConfig(newHost, newPort, trustStore, trustPassword, systemTls);
    }

    /** null nếu không dùng TLS. */
    public SSLContext sslContext() throws IOException {
        if (trustStore != null) return TlsSupport.clientContext(trustStore, trustPassword);
        if (systemTls) {
            try {
                return SSLContext.getDefault();   // tin cậy các CA có sẵn của JDK (Let's Encrypt, ...)
            } catch (NoSuchAlgorithmException e) {
                throw new IOException("Không khởi tạo được TLS: " + e.getMessage(), e);
            }
        }
        return null;
    }

    /** Cấu hình mặc định của thí sinh (giữ lại để tương thích). */
    public static ConnectionConfig load(String[] args) {
        return load(args, Role.STUDENT);
    }

    public static ConnectionConfig load(String[] args, Role role) {
        Properties p = new Properties();
        Path file = Path.of(FILE);
        if (Files.isRegularFile(file)) {
            try (InputStream in = Files.newInputStream(file)) {
                p.load(in);
            } catch (IOException ignored) {
                // file lỗi -> dùng mặc định
            }
        }
        String prefix = role.name().toLowerCase();
        String host = p.getProperty(prefix + ".host", p.getProperty("server.host", Endpoints.host(role))).trim();
        int port = Integer.parseInt(p.getProperty(prefix + ".port", String.valueOf(Endpoints.port(role))).trim());
        String store = p.getProperty("tls.truststore", "").trim();
        String pass = p.getProperty("tls.password", "changeit");
        boolean system = Boolean.parseBoolean(p.getProperty("tls.enabled", "false").trim());

        int pos = 0;
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("--tls")) {
                if (i + 2 >= args.length) throw new IllegalArgumentException("Cú pháp: --tls <truststore.p12> <mật khẩu>");
                store = args[++i];
                pass = args[++i];
            } else if (args[i].equals("--tls-system")) {
                system = true;
            } else if (pos == 0) {
                host = args[i];
                pos++;
            } else if (pos == 1) {
                port = Integer.parseInt(args[i]);
                pos++;
            }
        }
        return new ConnectionConfig(host, port, store.isEmpty() ? null : Path.of(store), pass, system);
    }
}
