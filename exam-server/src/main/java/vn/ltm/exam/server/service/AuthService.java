package vn.ltm.exam.server.service;

import vn.ltm.exam.common.model.Enums.Role;
import vn.ltm.exam.common.protocol.ErrorCode;
import vn.ltm.exam.server.dao.UserDao;
import vn.ltm.exam.server.handler.ApiException;
import vn.ltm.exam.server.net.ClientHandler;
import vn.ltm.exam.server.security.PasswordHasher;
import vn.ltm.exam.server.session.Session;

/** Xác thực tài khoản; trả về Session (chưa đăng ký vào SessionManager). */
public class AuthService {
    private static final String WRONG = "Sai tên đăng nhập hoặc mật khẩu";

    private final UserDao users;

    public AuthService(UserDao users) {
        this.users = users;
    }

    public Session authenticate(Role role, String username, String password, ClientHandler client) {
        if (role == Role.ADMIN) {
            return users.findAdmin(username)
                    .filter(a -> PasswordHasher.verify(password, a.salt(), a.passwordHash()))
                    .map(a -> new Session(Role.ADMIN, a.id(), a.username(), a.fullName(), client))
                    .orElseThrow(() -> new ApiException(ErrorCode.INVALID_CREDENTIALS, WRONG));
        }
        return users.findStudent(username)
                .filter(st -> PasswordHasher.verify(password, st.salt(), st.passwordHash()))
                .map(st -> new Session(Role.STUDENT, st.id(), st.studentCode(), st.fullName(), client))
                .orElseThrow(() -> new ApiException(ErrorCode.INVALID_CREDENTIALS, WRONG));
    }
}
