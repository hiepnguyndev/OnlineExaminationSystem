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
