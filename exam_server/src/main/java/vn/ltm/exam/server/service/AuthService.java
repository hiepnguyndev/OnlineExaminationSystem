package vn.ltm.exam.server.service;

import vn.ltm.exam.common.model.Enums.Role;
import vn.ltm.exam.common.protocol.ErrorCode;
import vn.ltm.exam.server.dao.UserDao;
import vn.ltm.exam.server.handler.ApiException;
import vn.ltm.exam.server.net.ClientHandler;
import vn.ltm.exam.server.security.PasswordHasher;
import vn.ltm.exam.server.session.Session;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Xác thực tài khoản; trả về Session (chưa đăng ký vào SessionManager).
 *
 * Hỗ trợ chèn tài khoản THẲNG vào CSDL bằng SQL: đặt password_hash = 'plain:<mật khẩu>' (salt để trống '').
 * Lần đăng nhập đầu tiên đúng mật khẩu, server tự băm lại (SHA-256 + salt) và ghi đè, nên mật khẩu thô
 * không tồn tại lâu trong CSDL.
 */
public class AuthService {
    private static final String WRONG = "Sai tên đăng nhập hoặc mật khẩu";
    static final String PLAIN_PREFIX = "plain:";

    private final UserDao users;

    public AuthService(UserDao users) {
        this.users = users;
    }

    public Session authenticate(Role role, String username, String password, ClientHandler client) {
        return switch (role) {
            case ADMIN -> users.findAdmin(username)
                    .filter(a -> check("admins", a.id(), password, a.salt(), a.passwordHash()))
                    .map(a -> new Session(Role.ADMIN, a.id(), a.username(), a.fullName(), client))
                    .orElseThrow(() -> new ApiException(ErrorCode.INVALID_CREDENTIALS, WRONG));
            case PROCTOR -> users.findProctor(username)
                    .filter(p -> check("proctors", p.id(), password, p.salt(), p.passwordHash()))
                    .map(p -> new Session(Role.PROCTOR, p.id(), p.username(), p.fullName(), client))
                    .orElseThrow(() -> new ApiException(ErrorCode.INVALID_CREDENTIALS, WRONG));
            case STUDENT -> users.findStudent(username)
                    .filter(st -> check("students", st.id(), password, st.salt(), st.passwordHash()))
                    .map(st -> new Session(Role.STUDENT, st.id(), st.studentCode(), st.fullName(), client))
                    .orElseThrow(() -> new ApiException(ErrorCode.INVALID_CREDENTIALS, WRONG));
        };
    }

    // ------------------------------------------------------------ mã phiên (trang web tải lại F5)

    /** Mã phiên hết hạn sau 12 giờ không dùng tới; chỉ nằm trong bộ nhớ nên khởi động lại server là mất. */
    private static final long RESUME_TTL_MS = 12 * 3_600_000L;
    private record Resume(Role role, String username, long expiresAt) { }
    private final java.util.Map<String, Resume> resumes = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.security.SecureRandom random = new java.security.SecureRandom();

    public String issueResumeToken(Role role, String username) {
        long now = System.currentTimeMillis();
        resumes.values().removeIf(r -> r.expiresAt() < now);
        byte[] raw = new byte[32];
        random.nextBytes(raw);
        String token = java.util.HexFormat.of().formatHex(raw);
        resumes.put(token, new Resume(role, username, now + RESUME_TTL_MS));
        return token;
    }

    /** Tạo Session từ mã phiên (gia hạn mã); mã sai/hết hạn hoặc tài khoản đã bị xóa thì báo lỗi. */
    public Session resume(Role role, String token, ClientHandler client) {
        long now = System.currentTimeMillis();
        Resume r = token == null ? null : resumes.get(token);
        if (r == null || r.role() != role || r.expiresAt() < now) {
            if (r != null && r.expiresAt() < now) resumes.remove(token);
            throw new ApiException(ErrorCode.INVALID_CREDENTIALS, "Phiên đăng nhập đã hết hạn, hãy đăng nhập lại");
        }
        Session s = switch (role) {
            case ADMIN -> users.findAdmin(r.username())
                    .map(a -> new Session(Role.ADMIN, a.id(), a.username(), a.fullName(), client)).orElse(null);
            case PROCTOR -> users.findProctor(r.username())
                    .map(p -> new Session(Role.PROCTOR, p.id(), p.username(), p.fullName(), client)).orElse(null);
            case STUDENT -> users.findStudent(r.username())
                    .map(st -> new Session(Role.STUDENT, st.id(), st.studentCode(), st.fullName(), client)).orElse(null);
        };
        if (s == null) {
            resumes.remove(token);
            throw new ApiException(ErrorCode.INVALID_CREDENTIALS, "Tài khoản không còn tồn tại, hãy đăng nhập lại");
        }
        resumes.put(token, new Resume(r.role(), r.username(), now + RESUME_TTL_MS));
        return s;
    }

    /** Đăng xuất chủ động: hủy mọi mã phiên của tài khoản. */
    public void revokeResumeTokens(Role role, String username) {
        resumes.values().removeIf(r -> r.role() == role && r.username().equals(username));
    }

    private boolean check(String table, long id, String password, String salt, String stored) {
        if (stored != null && stored.startsWith(PLAIN_PREFIX)) {
            byte[] expected = stored.substring(PLAIN_PREFIX.length()).getBytes(StandardCharsets.UTF_8);
            byte[] actual = password.getBytes(StandardCharsets.UTF_8);
            if (!MessageDigest.isEqual(expected, actual)) return false;
            String newSalt = PasswordHasher.newSalt();
            users.updatePassword(table, id, PasswordHasher.hash(password, newSalt), newSalt);
            return true;
        }
        return PasswordHasher.verify(password, salt, stored);
    }
}
