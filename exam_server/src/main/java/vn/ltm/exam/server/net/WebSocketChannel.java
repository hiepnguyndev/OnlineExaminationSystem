package vn.ltm.exam.server.net;

import vn.ltm.exam.common.net.MessageChannel;
import vn.ltm.exam.common.protocol.JsonCodec;
import vn.ltm.exam.common.protocol.Message;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/**
 * Kênh truyền qua WebSocket: mỗi frame văn bản là MỘT thông điệp JSON (cùng phong bì với giao thức TCP).
 *
 * WebSocket đẩy dữ liệu vào bằng callback, còn ClientHandler đọc theo kiểu chặn (blocking) trên luồng riêng,
 * nên lớp này đặt một hàng đợi ở giữa: callback onText() bỏ vào hàng đợi, readLine() lấy ra.
 * Nhờ vậy toàn bộ phần nghiệp vụ phía sau (router, phòng thi, heartbeat...) không phải sửa gì.
 */
public class WebSocketChannel implements MessageChannel {
    /** Dấu hiệu "đầu kia đã đóng" – so sánh bằng ==, không trùng với bất kỳ thông điệp thật nào. */
    private static final String EOF = new String("<eof>");
    /** Giới hạn hàng đợi: client gửi nhanh hơn server xử lý quá mức thì ngắt thay vì ăn hết bộ nhớ. */
    private static final int MAX_PENDING = 2000;

    private final BlockingQueue<String> inbox = new LinkedBlockingQueue<>(MAX_PENDING);
    private final Consumer<String> sender;
    private final Runnable closer;
    private final String remote;
    private final ReentrantLock writeLock = new ReentrantLock();
    private volatile boolean closed;

    /**
     * @param sender gửi một frame văn bản tới trình duyệt (có thể ném RuntimeException khi kết nối đã chết)
     * @param closer đóng kết nối WebSocket
     */
    public WebSocketChannel(Consumer<String> sender, Runnable closer, String remote) {
        this.sender = sender;
        this.closer = closer;
        this.remote = remote;
    }

    /** Gọi từ luồng của WebSocket mỗi khi trình duyệt gửi một frame. */
    public void onText(String text) {
        if (closed) return;
        if (!inbox.offer(text)) close();       // client gửi dồn quá nhiều
    }

    /** Gọi khi kết nối bị đóng từ phía trình duyệt / mạng. */
    public void onRemoteClosed() {
        markClosed();
    }

    @Override
    public String readLine() throws IOException {
        try {
            String s = inbox.take();
            if (s == EOF) {
                inbox.offer(EOF);              // để mọi lần đọc sau cũng thấy EOF
                return null;
            }
            return s;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Bị ngắt khi chờ thông điệp");
        }
    }

    @Override
    public void send(Message msg) throws IOException {
        writeLock.lock();
        try {
            write(msg);
        } finally {
            writeLock.unlock();
        }
    }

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
        try {
            sender.accept(JsonCodec.encode(msg));
        } catch (RuntimeException e) {
            throw new IOException("Không gửi được qua WebSocket: " + e.getMessage(), e);
        }
    }

    @Override
    public boolean isClosed() {
        return closed;
    }

    @Override
    public String remoteAddress() {
        return remote;
    }

    @Override
    public void close() {
        if (markClosed()) {
            try {
                closer.run();
            } catch (RuntimeException ignored) {
                // đã đóng sẵn
            }
        }
    }

    /** @return true nếu đây là lần đóng đầu tiên. */
    private boolean markClosed() {
        if (closed) return false;
        closed = true;
        inbox.clear();
        inbox.offer(EOF);                      // đánh thức luồng đang chờ ở readLine()
        return true;
    }
}
