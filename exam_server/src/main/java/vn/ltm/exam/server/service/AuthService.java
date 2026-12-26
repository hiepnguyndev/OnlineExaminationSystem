package vn.ltm.exam.server.service;

import vn.ltm.exam.common.model.Enums.Role;
import vn.ltm.exam.common.protocol.ErrorCode;
import vn.ltm.exam.server.dao.UserDao;
import vn.ltm.exam.server.handler.ApiException;
import vn.ltm.exam.server.net.ClientHandler;
import vn.ltm.exam.server.security.LoginGuard;
import vn.ltm.exam.server.security.PasswordHasher;
import vn.ltm.exam.server.session.Session;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Xác thực tài khoản; trả về Session (chưa đăng ký vào SessionManager).
 *
 * Hỗ trợ chèn tài khoản THẲNG vào CSDL bằng SQL: đặt password_hash = 'plain:<mật khẩu>' (salt để trống '').
 * Lần đăng nhập đầu tiên đúng mật khẩu, server tự băm lại (PBKDF2 + salt) và ghi đè, nên mật khẩu thô
 * không tồn tại lâu trong CSDL.
 */
public class AuthService {
    private static final String WRONG = "Sai tên đăng nhập hoặc mật khẩu";
    static final String PLAIN_PREFIX = "plain:";

    public static final int MIN_PASSWORD = 8;
    /** Tài khoản không tồn tại vẫn băm một lần để thời gian trả lời không lộ tài khoản nào có thật. */
    private static final String DUMMY_SALT = PasswordHasher.newSalt();
    private static final String DUMMY_HASH = PasswordHasher.hash("khong-ton-tai", DUMMY_SALT);

    private final UserDao users;
    private final LoginGuard guard;

    public AuthService(UserDao users, LoginGuard guard) {
        this.users = users;
        this.guard = guard;
    }

    /** Đăng nhập có chống dò mật khẩu: sai nhiều lần thì phải chờ, kể cả khi mở kết nối mới. */
    public Session login(Role role, String username, String password, ClientHandler client, String ip) {
        String account = account(role, username);
        long wait = guard.waitSeconds(account, ip);
        if (wait > 0) {
            throw new ApiException(ErrorCode.TOO_MANY_ATTEMPTS, "Sai mật khẩu quá nhiều lần. Hãy thử lại sau "
                    + (wait >= 60 ? (wait + 59) / 60 + " phút" : wait + " giây") + " hoặc báo quản trị cấp lại mật khẩu.");
        }
        try {
            Session s = authenticate(role, username, password, client);
            guard.succeeded(account, ip);
            return s;
        } catch (ApiException e) {
            if (e.code() == ErrorCode.INVALID_CREDENTIALS) guard.failed(account, ip);
            throw e;
        }
    }

    /** Tự đổi mật khẩu; hủy mọi mã phiên cũ. */
    public void changePassword(Session s, String oldPassword, String newPassword, String ip) {
        if (oldPassword == null || newPassword == null) throw new ApiException(ErrorCode.BAD_REQUEST, "Cần mật khẩu cũ và mới");
        if (newPassword.length() < MIN_PASSWORD || newPassword.length() > 100) {
            throw new ApiException(ErrorCode.VALIDATION_FAILED, "Mật khẩu mới phải có từ " + MIN_PASSWORD + " đến 100 ký tự");
        }
        if (newPassword.equals(oldPassword) || newPassword.equalsIgnoreCase(s.username())) {
            throw new ApiException(ErrorCode.VALIDATION_FAILED, "Mật khẩu mới phải khác mật khẩu cũ và khác tên đăng nhập");
        }
        login(s.role(), s.username(), oldPassword, null, ip);
        String salt = PasswordHasher.newSalt();
        users.updatePassword(tableOf(s.role()), s.userId(), PasswordHasher.hash(newPassword, salt), salt);
        revokeResumeTokens(s.role(), s.username());
    }

    /** Sau khi quản trị cấp lại mật khẩu hoặc đổi trạng thái khóa. */
    public void accountChanged(Role role, String username) {
        guard.clear(account(role, username));
        revokeResumeTokens(role, username);
    }

    static String account(Role role, String username) {
        return role + ":" + username.toLowerCase(java.util.Locale.ROOT);
    }

    static String tableOf(Role role) {
        return switch (role) {
            case ADMIN -> "admins";
            case PROCTOR -> "proctors";
            case STUDENT -> "students";
        };
    }

    private static ApiException wrong(String password) {
        PasswordHasher.verify(password, DUMMY_SALT, DUMMY_HASH);
        return new ApiException(ErrorCode.INVALID_CREDENTIALS, WRONG);
    }

    private static void requireUnlocked(boolean locked) {
        if (locked) throw new ApiException(ErrorCode.ACCOUNT_LOCKED, "Tài khoản đang bị khóa. Hãy liên hệ quản trị viên.");
    }

    Session authenticate(Role role, String username, String password, ClientHandler client) {
        return switch (role) {
            case ADMIN -> {
                var a = users.findAdmin(username).orElseThrow(() -> wrong(password));
                check("admins", a.id(), password, a.salt(), a.passwordHash());
                yield new Session(Role.ADMIN, a.id(), a.username(), a.fullName(), client);
            }
            case PROCTOR -> {
                var p = users.findProctor(username).orElseThrow(() -> wrong(password));
                check("proctors", p.id(), password, p.salt(), p.passwordHash());
                requireUnlocked(p.locked());      // chỉ nói "bị khóa" với người biết đúng mật khẩu
                yield new Session(Role.PROCTOR, p.id(), p.username(), p.fullName(), client);
            }
            case STUDENT -> {
                var st = users.findStudent(username).orElseThrow(() -> wrong(password));
                check("students", st.id(), password, st.salt(), st.passwordHash());
                requireUnlocked(st.locked());
                yield new Session(Role.STUDENT, st.id(), st.studentCode(), st.fullName(), client);
            }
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
            case PROCTOR -> users.findProctor(r.username()).filter(p -> !p.locked())
                    .map(p -> new Session(Role.PROCTOR, p.id(), p.username(), p.fullName(), client)).orElse(null);
            case STUDENT -> users.findStudent(r.username()).filter(st -> !st.locked())
                    .map(st -> new Session(Role.STUDENT, st.id(), st.studentCode(), st.fullName(), client)).orElse(null);
        };
        if (s == null) {
            resumes.remove(token);
            throw new ApiException(ErrorCode.INVALID_CREDENTIALS, "Tài khoản không còn tồn tại hoặc đang bị khóa");
        }
        resumes.put(token, new Resume(r.role(), r.username(), now + RESUME_TTL_MS));
        return s;
    }

    /** Đăng xuất chủ động: hủy mọi mã phiên của tài khoản. */
    public void revokeResumeTokens(Role role, String username) {
        resumes.values().removeIf(r -> r.role() == role && r.username().equals(username));
    }

    private void check(String table, long id, String password, String salt, String stored) {
        if (stored != null && stored.startsWith(PLAIN_PREFIX)) {
            byte[] expected = stored.substring(PLAIN_PREFIX.length()).getBytes(StandardCharsets.UTF_8);
            byte[] actual = password.getBytes(StandardCharsets.UTF_8);
            if (!MessageDigest.isEqual(expected, actual)) throw wrong(password);
        } else {
            if (!PasswordHasher.verify(password, salt, stored)) throw new ApiException(ErrorCode.INVALID_CREDENTIALS, WRONG);
            if (!PasswordHasher.isLegacy(stored)) return;
        }
        // Mật khẩu thô chèn bằng SQL, hoặc băm kiểu cũ: băm lại bằng PBKDF2 ngay khi biết mật khẩu đúng
        String newSalt = PasswordHasher.newSalt();
        users.updatePassword(table, id, PasswordHasher.hash(password, newSalt), newSalt);
    }
}
