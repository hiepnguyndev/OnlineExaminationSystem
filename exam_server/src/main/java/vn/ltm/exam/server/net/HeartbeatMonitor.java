package vn.ltm.exam.server.net;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Phát hiện client "chết im lặng" (rút dây mạng, treo máy, Wi-Fi rớt) – trường hợp TCP KHÔNG báo lỗi ngay.
 *
 * Quy ước: client gửi PING mỗi 5 giây; MỌI thông điệp nhận được đều cập nhật lastSeen.
 * Cứ 5 giây server quét một lần; kết nối nào im lặng quá 15 giây thì bị đóng (KICKED: HEARTBEAT_TIMEOUT).
 * Đóng socket cũng giải phóng luồng đang bị chặn ở read()/write() của kết nối đó.
 */
public class HeartbeatMonitor {
    public static final long CHECK_PERIOD_MS = 5_000;
    public static final long TIMEOUT_MS = 15_000;
    /** Kết nối chưa đăng nhập chỉ được giữ chỗ bấy lâu (chỉ gửi PING mãi thì chiếm hết 300 chỗ của thí sinh). */
    public static final long LOGIN_DEADLINE_MS = 120_000;

    private final Set<ClientHandler> connections = ConcurrentHashMap.newKeySet();

    public void register(ClientHandler h)   { connections.add(h); }
    public void unregister(ClientHandler h) { connections.remove(h); }
    public int size()                       { return connections.size(); }

    public void start(ScheduledExecutorService scheduler) {
        scheduler.scheduleAtFixedRate(this::check, CHECK_PERIOD_MS, CHECK_PERIOD_MS, TimeUnit.MILLISECONDS);
    }

    void check() {
        try {
            long now = System.currentTimeMillis();
            for (ClientHandler h : connections) {
                if (now - h.lastSeen() > TIMEOUT_MS) {
                    h.kick("HEARTBEAT_TIMEOUT", "Không nhận được tín hiệu quá " + TIMEOUT_MS / 1000 + " giây");
                } else if (h.session() == null && now - h.connectedAt() > LOGIN_DEADLINE_MS) {
                    h.close();           // trang đăng nhập tự kết nối lại khi người dùng bấm Đăng nhập
                }
            }
        } catch (RuntimeException e) {
            // không để exception làm hủy tác vụ lặp của ScheduledExecutorService
            e.printStackTrace();
        }
    }
}
