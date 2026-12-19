package vn.ltm.exam.server.session;

import java.util.concurrent.ConcurrentHashMap;

/**
 * Đảm bảo "một tài khoản chỉ có một phiên đăng nhập".
 * Dùng ConcurrentHashMap.putIfAbsent – thao tác nguyên tử, nên dù 2 máy đăng nhập
 * cùng tài khoản ở đúng cùng một thời điểm thì cũng chỉ một máy thành công.
 */
public class SessionManager {
    private final ConcurrentHashMap<String, Session> sessions = new ConcurrentHashMap<>();

    /**
     * @return true nếu đăng ký thành công; false nếu tài khoản đang có phiên khác CÒN SỐNG.
     * Phiên cũ đã chết (socket đóng) thì bị thay thế -> cho phép đăng nhập lại sau rớt mạng.
     */
    public boolean tryRegister(Session session) {
        while (true) {
            Session existing = sessions.putIfAbsent(session.key(), session);
            if (existing == null) return true;
            if (existing.handler().isAlive()) return false;
            // remove(key, value) cũng nguyên tử: chỉ xóa nếu vẫn đúng phiên cũ đó, rồi thử lại
            sessions.remove(session.key(), existing);
        }
    }

    /** Chỉ gỡ đúng phiên này (không gỡ nhầm phiên mới đã thay thế nó). */
    public void unregister(Session session) {
        sessions.remove(session.key(), session);
    }

    /** Ngắt phiên đang đăng nhập của tài khoản (nếu có), vd. khi tài khoản bị xóa. */
    public void kick(vn.ltm.exam.common.model.Enums.Role role, String username, String reason, String message) {
        Session s = sessions.get(role + ":" + username);
        if (s != null && s.handler().isAlive()) s.handler().kick(reason, message);
    }

    public int count() {
        return sessions.size();
    }
}
