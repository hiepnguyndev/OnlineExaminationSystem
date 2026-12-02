package vn.ltm.exam.server;

import java.nio.file.Path;

/**
 * Cấu hình server, đọc từ tham số dòng lệnh:
 *   java -jar exam-server.jar [port=5555] [db=exam.db] [--tls keystore.p12 matkhau]
 * Ví dụ: java -jar exam-server.jar 5555 exam.db --tls server.p12 changeit
 */
public record ServerConfig(int port, Path dbPath, int maxClients, Path keyStore, String keyPassword) {

    public static final int DEFAULT_PORT = 5555;
    public static final String DEFAULT_DB = "exam.db";
    /** Mỗi kết nối chiếm 1 luồng (blocking I/O); 200 > yêu cầu 50 thí sinh/phòng, đủ cho vài phòng. */
    public static final int DEFAULT_MAX_CLIENTS = 200;

    public boolean tls() {
        return keyStore != null;
    }

    public static ServerConfig fromArgs(String[] args) {
        int port = DEFAULT_PORT;
        String db = DEFAULT_DB;
        Path keyStore = null;
        String keyPass = null;
        int pos = 0;
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("--tls")) {
                if (i + 2 >= args.length) throw new IllegalArgumentException("Cú pháp: --tls <keystore.p12> <mật khẩu>");
                keyStore = Path.of(args[++i]);
                keyPass = args[++i];
            } else if (pos == 0) {
                port = Integer.parseInt(args[i]);
                pos++;
            } else if (pos == 1) {
                db = args[i];
                pos++;
            }
        }
        return new ServerConfig(port, Path.of(db), DEFAULT_MAX_CLIENTS, keyStore, keyPass);
    }
}
