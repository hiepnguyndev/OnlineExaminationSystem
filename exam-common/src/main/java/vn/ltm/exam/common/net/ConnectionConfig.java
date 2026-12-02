package vn.ltm.exam.common.net;

import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * Cấu hình kết nối phía client (thí sinh & giám thị).
 *
 * Nguồn (ưu tiên từ trên xuống):
 *  1. Tham số dòng lệnh: [host] [port] [--tls truststore.p12 matkhau]
 *  2. File client.properties trong thư mục chạy:
 *       server.host=192.168.1.10
 *       server.port=5555
 *       tls.truststore=client-truststore.p12      (bỏ trống = không mã hóa)
 *       tls.password=changeit
 *  3. Mặc định: localhost:5555, không TLS
 */
public record ConnectionConfig(String host, int port, Path trustStore, String trustPassword) {

    public static final String FILE = "client.properties";
    public static final int DEFAULT_PORT = 5555;

    public boolean tls() {
        return trustStore != null;
    }

    public ConnectionConfig withHostPort(String newHost, int newPort) {
        return new ConnectionConfig(newHost, newPort, trustStore, trustPassword);
    }

    /** null nếu không dùng TLS. */
    public SSLContext sslContext() throws IOException {
        return tls() ? TlsSupport.clientContext(trustStore, trustPassword) : null;
    }

    public static ConnectionConfig load(String[] args) {
        Properties p = new Properties();
        Path file = Path.of(FILE);
        if (Files.isRegularFile(file)) {
            try (InputStream in = Files.newInputStream(file)) {
                p.load(in);
            } catch (IOException ignored) {
                // file lỗi -> dùng mặc định
            }
        }
        String host = p.getProperty("server.host", "localhost");
        int port = Integer.parseInt(p.getProperty("server.port", String.valueOf(DEFAULT_PORT)).trim());
        String store = p.getProperty("tls.truststore", "").trim();
        String pass = p.getProperty("tls.password", "changeit");

        int pos = 0;
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("--tls")) {
                if (i + 2 >= args.length) throw new IllegalArgumentException("Cú pháp: --tls <truststore.p12> <mật khẩu>");
                store = args[++i];
                pass = args[++i];
            } else if (pos == 0) {
                host = args[i];
                pos++;
            } else if (pos == 1) {
                port = Integer.parseInt(args[i]);
                pos++;
            }
        }
        return new ConnectionConfig(host, port, store.isEmpty() ? null : Path.of(store), pass);
    }
}
