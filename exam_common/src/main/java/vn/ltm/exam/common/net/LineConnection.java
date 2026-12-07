package vn.ltm.exam.common.net;

import vn.ltm.exam.common.protocol.JsonCodec;
import vn.ltm.exam.common.protocol.Message;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Bọc một Socket theo giao thức "mỗi thông điệp một dòng JSON".
 * Dùng chung cho server (mỗi ClientHandler một LineConnection) và client.
 *
 * An toàn luồng:
 *  - readLine(): chỉ MỘT luồng đọc gọi (luồng của ClientHandler / luồng reader phía client).
 *  - send(): khóa writeLock vì nhiều luồng có thể cùng gửi (luồng xử lý + luồng hẹn giờ/broadcast),
 *    nếu không các dòng JSON sẽ bị ghi xen kẽ vào nhau.
 *  - trySend(): như send() nhưng chỉ chờ khóa trong thời gian giới hạn – dùng khi KHÔNG được phép bị treo
 *    (vd. luồng heartbeat báo KICKED cho một client có thể đang làm nghẽn socket).
 */
public class LineConnection implements MessageChannel {
    /**
     * Giới hạn 1 dòng ~4 triệu ký tự: đủ cho file CSV vài nghìn câu hỏi,
     * đồng thời chống client gửi dữ liệu rác không có '\n' làm tràn bộ nhớ.
     */
    public static final int MAX_LINE_CHARS = 4_000_000;

    private final Socket socket;
    private final BufferedReader in;
    private final BufferedWriter out;
    private final ReentrantLock writeLock = new ReentrantLock();
    private volatile boolean closed;

    public LineConnection(Socket socket) throws IOException {
        this.socket = socket;
        this.in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        this.out = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
    }

    /**
     * Đọc một dòng (không kèm '\n'). Trả về null khi đầu kia đóng kết nối.
     * Tự cài thay cho BufferedReader.readLine() để có giới hạn độ dài.
     */
    @Override
    public String readLine() throws IOException {
        StringBuilder sb = new StringBuilder(256);
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') {
                int len = sb.length();
                if (len > 0 && sb.charAt(len - 1) == '\r') sb.setLength(len - 1);
                return sb.toString();
            }
            if (sb.length() >= MAX_LINE_CHARS) {
                throw new IOException("Thông điệp vượt quá " + MAX_LINE_CHARS + " ký tự");
            }
            sb.append((char) c);
        }
        return null; // EOF
    }

    /** Gửi 1 thông điệp = 1 dòng JSON + '\n', flush ngay. */
    @Override
    public void send(Message msg) throws IOException {
        writeLock.lock();
        try {
            write(msg);
        } finally {
            writeLock.unlock();
        }
    }

    /** @return false nếu không lấy được khóa ghi trong timeoutMs (có luồng khác đang bị nghẽn khi ghi). */
    @Override
    public boolean trySend(Message msg, long timeoutMs) throws IOException {
        try {
            if (!writeLock.tryLock(timeoutMs, TimeUnit.MILLISECONDS)) return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        try {
            write(msg);
            return true;
        } finally {
            writeLock.unlock();
        }
    }

    private void write(Message msg) throws IOException {
        if (closed) throw new IOException("Kết nối đã đóng");
        out.write(JsonCodec.encode(msg));
        out.write('\n');
        out.flush();
    }

    @Override
    public boolean isClosed() {
        return closed || socket.isClosed();
    }

    @Override
    public String remoteAddress() {
        return socket.getInetAddress() != null ? socket.getInetAddress().getHostAddress() : "?";
    }

    /** Đóng socket; luồng đang chặn ở readLine() sẽ nhận IOException/EOF và thoát. */
    @Override
    public void close() {
        closed = true;
        try {
            socket.close();
        } catch (IOException ignored) {
            // đóng lặng lẽ
        }
    }
}
