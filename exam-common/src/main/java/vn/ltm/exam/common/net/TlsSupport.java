package vn.ltm.exam.common.net;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.Arrays;

/**
 * Mã hóa đường truyền bằng TLS (SSLSocket) – chỉ dùng JDK, không cần thư viện ngoài.
 *
 * Mô hình tin cậy cho mạng LAN phòng thi:
 *  - Server giữ keystore (server.p12) chứa khóa riêng + chứng chỉ tự ký.
 *  - Client giữ truststore (client-truststore.p12) chứa ĐÚNG chứng chỉ đó ("ghim chứng chỉ").
 *    => Client chỉ nói chuyện với đúng server phòng thi; máy giả mạo không có khóa riêng sẽ bị từ chối
 *       ngay ở bước bắt tay, kể cả khi trùng địa chỉ IP.
 * Tạo cặp file bằng scripts/gen-cert.(sh|bat).
 */
public final class TlsSupport {
    /** Chỉ cho phép các phiên bản TLS còn an toàn. */
    private static final String[] PROTOCOLS = {"TLSv1.3", "TLSv1.2"};

    private TlsSupport() { }

    public static SSLContext serverContext(Path keystore, String password) throws IOException {
        try {
            KeyStore ks = load(keystore, password);
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(ks, password.toCharArray());
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(kmf.getKeyManagers(), null, null);
            return ctx;
        } catch (GeneralSecurityException e) {
            throw new IOException("Không nạp được keystore " + keystore + ": " + e.getMessage(), e);
        }
    }

    public static SSLContext clientContext(Path truststore, String password) throws IOException {
        try {
            KeyStore ts = load(truststore, password);
            TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            tmf.init(ts);
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, tmf.getTrustManagers(), null);
            return ctx;
        } catch (GeneralSecurityException e) {
            throw new IOException("Không nạp được truststore " + truststore + ": " + e.getMessage(), e);
        }
    }

    public static void harden(SSLServerSocket ss) {
        ss.setEnabledProtocols(supported(ss.getSupportedProtocols()));
    }

    public static void harden(SSLSocket s) {
        s.setEnabledProtocols(supported(s.getSupportedProtocols()));
    }

    private static String[] supported(String[] available) {
        return Arrays.stream(PROTOCOLS).filter(p -> Arrays.asList(available).contains(p)).toArray(String[]::new);
    }

    private static KeyStore load(Path file, String password) throws IOException, GeneralSecurityException {
        if (!Files.isRegularFile(file)) throw new IOException("Không tìm thấy file " + file.toAbsolutePath());
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(file)) {
            ks.load(in, password.toCharArray());
        }
        return ks;
    }
}
