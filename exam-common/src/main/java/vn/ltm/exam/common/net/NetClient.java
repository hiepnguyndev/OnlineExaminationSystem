package vn.ltm.exam.common.net;

import com.google.gson.JsonParseException;
import vn.ltm.exam.common.protocol.JsonCodec;
import vn.ltm.exam.common.protocol.Message;
import vn.ltm.exam.common.protocol.MessageType;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import java.io.Closeable;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Phía client (thí sinh & giám thị): mở kết nối, chạy 1 luồng nền đọc thông điệp,
 * gửi yêu cầu kèm reqId tự tăng. Không chứa logic nghiệp vụ.
 */
public class NetClient implements Closeable {
    private static final int CONNECT_TIMEOUT_MS = 5000;

    private final LineConnection conn;
    private final String reqPrefix;
    private final AtomicInteger seq = new AtomicInteger();

    private NetClient(LineConnection conn, String reqPrefix) {
        this.conn = conn;
        this.reqPrefix = reqPrefix;
    }

    /**
     * @param onMessage được gọi trên LUỒNG READER (không phải luồng giao diện) cho mỗi thông điệp nhận được
     * @param onClosed  được gọi đúng 1 lần khi kết nối đóng, kèm lý do
     */
    public static NetClient connect(String host, int port, String reqPrefix,
                                    Consumer<Message> onMessage, Consumer<String> onClosed) throws IOException {
        return connect(host, port, null, reqPrefix, onMessage, onClosed);
    }

    /**
     * @param ssl null = kết nối thường; khác null = bọc TLS lên socket rồi bắt tay ngay (lỗi chứng chỉ báo tại đây).
     */
    public static NetClient connect(String host, int port, SSLContext ssl, String reqPrefix,
                                    Consumer<Message> onMessage, Consumer<String> onClosed) throws IOException {
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
            socket.setTcpNoDelay(true); // thông điệp nhỏ, cần gửi ngay
            if (ssl != null) {
                SSLSocket tls = (SSLSocket) ssl.getSocketFactory().createSocket(socket, host, port, true);
                TlsSupport.harden(tls);
                tls.setSoTimeout(CONNECT_TIMEOUT_MS);   // không để bắt tay treo vô hạn
                tls.startHandshake();
                tls.setSoTimeout(0);
                socket = tls;
            }
        } catch (IOException e) {
            socket.close();
            throw e;
        }
        NetClient client = new NetClient(new LineConnection(socket), reqPrefix);
        Thread reader = new Thread(() -> client.readLoop(onMessage, onClosed), "net-reader");
        reader.setDaemon(true);
        reader.start();
        return client;
    }

    private void readLoop(Consumer<Message> onMessage, Consumer<String> onClosed) {
        String reason = "Server đã đóng kết nối";
        try {
            String line;
            while ((line = conn.readLine()) != null) {
                if (line.isBlank()) continue;
                Message msg;
                try {
                    msg = JsonCodec.decode(line);
                } catch (JsonParseException | IllegalStateException e) {
                    // Thường gặp khi server bật TLS mà client chưa cấu hình --tls (nhận về byte mã hóa)
                    reason = "Server gửi dữ liệu không đúng giao thức (server có bật TLS mà client chưa cấu hình?)";
                    break;
                }
                if (msg != null && msg.getType() != null) onMessage.accept(msg);
            }
        } catch (IOException e) {
            reason = conn.isClosed() ? "Đã ngắt kết nối" : "Mất kết nối: " + e.getMessage();
        } finally {
            conn.close();
            onClosed.accept(reason);
        }
    }

    /** Gửi yêu cầu, trả về reqId đã dùng để bên gọi có thể ghép với phản hồi. */
    public String request(MessageType type, Object payload) throws IOException {
        String reqId = reqPrefix + seq.incrementAndGet();
        conn.send(Message.of(type, reqId, payload));
        return reqId;
    }

    public boolean isConnected() {
        return !conn.isClosed();
    }

    @Override
    public void close() {
        conn.close();
    }
}
