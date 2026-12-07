package vn.ltm.exam.server.net;

import com.google.gson.JsonParseException;
import vn.ltm.exam.common.dto.Dtos.ErrorData;
import vn.ltm.exam.common.dto.Dtos.Kicked;
import vn.ltm.exam.common.model.Enums.Role;
import vn.ltm.exam.common.net.LineConnection;
import vn.ltm.exam.common.net.MessageChannel;
import vn.ltm.exam.common.protocol.ErrorCode;
import vn.ltm.exam.common.protocol.JsonCodec;
import vn.ltm.exam.common.protocol.Message;
import vn.ltm.exam.common.protocol.MessageType;
import vn.ltm.exam.server.ServerContext;
import vn.ltm.exam.server.log.EventLogger.Actor;
import vn.ltm.exam.server.room.ExamRoom;
import vn.ltm.exam.server.session.Session;

import java.io.IOException;
import java.net.Socket;

/**
 * Phục vụ MỘT kết nối client, chạy trên một luồng của ExecutorService.
 * Đường truyền là socket TCP (ứng dụng JavaFX) hoặc WebSocket (trình duyệt) – cùng một giao thức JSON,
 * ClientHandler chỉ làm việc với MessageChannel nên không phân biệt hai loại.
 * Vòng lặp: đọc 1 thông điệp -> giải mã JSON -> MessageRouter.dispatch.
 * Khi kết nối đứt (EOF/IOException) thì dọn dẹp phiên và đánh dấu thí sinh offline.
 */
public class ClientHandler implements Runnable {
    private final Socket socket;              // null khi kết nối đến từ WebSocket
    private final MessageChannel preset;      // kênh dựng sẵn (WebSocket); null khi dùng socket TCP
    private final ServerContext ctx;
    private final Role allowedRole;
    private final String remoteIp;
    private int loginFailures;
    private volatile MessageChannel conn;
    private volatile Session session;
    private volatile boolean alive = true;
    private volatile boolean loggedOut;
    /** Thời điểm nhận thông điệp gần nhất – HeartbeatMonitor dựa vào đây. */
    private volatile long lastSeen = System.currentTimeMillis();

    /** @param allowedRole vai trò duy nhất được đăng nhập qua cổng mà kết nối này đi vào */
    public ClientHandler(Socket socket, ServerContext ctx, Role allowedRole) {
        this(socket, null, ctx, allowedRole, socket.getInetAddress().getHostAddress());
    }

    /** Kết nối qua kênh dựng sẵn (WebSocket). */
    public ClientHandler(MessageChannel channel, String remoteIp, ServerContext ctx, Role allowedRole) {
        this(null, channel, ctx, allowedRole, remoteIp);
    }

    private ClientHandler(Socket socket, MessageChannel preset, ServerContext ctx, Role allowedRole, String remoteIp) {
        this.socket = socket;
        this.preset = preset;
        this.ctx = ctx;
        this.allowedRole = allowedRole;
        this.remoteIp = remoteIp;
    }

    @Override
    public void run() {
        ctx.heartbeat().register(this);
        try (MessageChannel c = preset != null ? preset : new LineConnection(socket)) {
            this.conn = c;
            String line;
            while ((line = c.readLine()) != null) {
                lastSeen = System.currentTimeMillis();   // bất kỳ thông điệp nào cũng chứng tỏ client còn sống
                if (line.isBlank()) continue;
                Message msg;
                try {
                    msg = JsonCodec.decode(line);
                } catch (JsonParseException e) {
                    sendError(null, ErrorCode.BAD_REQUEST, "JSON không hợp lệ");
                    continue;
                }
                if (msg == null || msg.getType() == null) {
                    sendError(msg == null ? null : msg.getReqId(), ErrorCode.BAD_REQUEST, "Thiếu hoặc sai trường 'type'");
                    continue;
                }
                ctx.router().dispatch(this, msg);
            }
        } catch (javax.net.ssl.SSLException e) {
            // Client không dùng TLS / chứng chỉ không khớp: từ chối ngay ở bước bắt tay
            ctx.logger().log(null, Actor.SYSTEM, null, "TLS_REJECTED", e.getMessage(), remoteIp);
        } catch (IOException e) {
            // Rớt mạng / client tắt đột ngột -> xử lý ở finally
        } finally {
            alive = false;
            ctx.heartbeat().unregister(this);
            onDisconnected();
        }
    }

    /** Dọn dẹp khi kết nối kết thúc (dù vì lý do gì). */
    private void onDisconnected() {
        Session s = session;
        if (s == null) return;
        ctx.sessions().unregister(s);
        Long examId = s.examId();
        if (s.role() == Role.STUDENT && examId != null) {
            ExamRoom room = ctx.rooms().getIfLoaded(examId);
            if (room != null) room.markOffline(s.username(), this);
        }
        ctx.logger().log(examId, Actor.of(s.role()), s.username(), loggedOut ? "LOGOUT" : "DISCONNECT", null, remoteIp);
    }

    /** Gửi thông điệp; lỗi ghi (client đã chết) chỉ đóng kết nối, không ném ra ngoài. */
    public void send(Message msg) {
        MessageChannel c = conn;
        if (c == null || !alive) return;
        try {
            c.send(msg);
        } catch (IOException e) {
            close();
        }
    }

    public void send(MessageType type, String reqId, Object payload) {
        send(Message.of(type, reqId, payload));
    }

    public void sendError(String reqId, ErrorCode code, String message) {
        send(MessageType.ERROR, reqId, new ErrorData(code.name(), message));
    }

    /** Server chủ động ngắt kết nối (vd. quá hạn heartbeat): báo lý do rồi đóng. */
    public void kick(String reason, String message) {
        // Lưới an toàn: nếu chính lệnh ghi KICKED bị nghẽn (socket đầy), luồng khác sẽ đóng socket sau 1 giây,
        // làm lệnh ghi đó ném IOException -> luồng heartbeat không bao giờ bị treo quá 1 giây.
        ctx.scheduler().schedule(this::close, 1, java.util.concurrent.TimeUnit.SECONDS);
        MessageChannel c = conn;
        if (c != null && alive) {
            try {
                c.trySend(Message.of(MessageType.KICKED, null, new Kicked(reason, message)), 200);
            } catch (IOException ignored) {
                // client đã chết thật – vẫn đóng bên dưới
            }
        }
        Session s = session;
        ctx.logger().log(s != null ? s.examId() : null,
                s != null ? Actor.of(s.role()) : Actor.SYSTEM,
                s != null ? s.username() : null, "KICKED", reason, remoteIp);
        close();
    }

    /** Đăng xuất chủ động: đánh dấu để log LOGOUT thay vì DISCONNECT rồi đóng kết nối. */
    public void logout() {
        loggedOut = true;
        close();
    }

    public void close() {
        alive = false;
        MessageChannel c = conn;
        if (c != null) c.close();
        else if (preset != null) preset.close();
        else {
            try { socket.close(); } catch (IOException ignored) { }
        }
    }

    public Role allowedRole()            { return allowedRole; }

    /** Đếm lần đăng nhập sai trên kết nối này (chống dò mật khẩu). */
    public synchronized int recordLoginFailure() {
        return ++loginFailures;
    }

    public boolean isAlive()             { return alive; }
    public long lastSeen()               { return lastSeen; }
    public Session session()             { return session; }
    public void setSession(Session s)    { this.session = s; }
    public String remoteIp()             { return remoteIp; }
}
