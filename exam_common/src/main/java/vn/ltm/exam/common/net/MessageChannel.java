package vn.ltm.exam.common.net;

import vn.ltm.exam.common.protocol.Message;

import java.io.Closeable;
import java.io.IOException;

/**
 * Kênh truyền thông điệp giữa server và một client, không phụ thuộc vào đường truyền bên dưới:
 * socket TCP ("mỗi thông điệp một dòng JSON", xem LineConnection) hoặc WebSocket ("mỗi frame một JSON").
 * Nhờ đó ClientHandler và toàn bộ handler nghiệp vụ dùng chung cho cả ứng dụng JavaFX lẫn trình duyệt.
 */
public interface MessageChannel extends Closeable {

    /** Đọc một thông điệp dạng chuỗi JSON. Chặn cho tới khi có dữ liệu; trả về null khi đầu kia đã đóng. */
    String readLine() throws IOException;

    /** Gửi một thông điệp. An toàn khi nhiều luồng cùng gọi. */
    void send(Message msg) throws IOException;

    /** @return false nếu không gửi được trong timeoutMs (có luồng khác đang chiếm kênh ghi). */
    boolean trySend(Message msg, long timeoutMs) throws IOException;

    boolean isClosed();

    String remoteAddress();

    @Override
    void close();
}
