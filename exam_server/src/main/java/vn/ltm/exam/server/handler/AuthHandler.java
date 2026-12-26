package vn.ltm.exam.server.handler;

import vn.ltm.exam.common.dto.Dtos.LoginOk;
import vn.ltm.exam.common.dto.Dtos.LoginRequest;
import vn.ltm.exam.common.dto.Dtos.PasswordChangeRequest;
import vn.ltm.exam.common.dto.Dtos.Pong;
import vn.ltm.exam.common.dto.Dtos.ResumeRequest;
import vn.ltm.exam.common.model.Enums.Role;
import vn.ltm.exam.common.protocol.ErrorCode;
import vn.ltm.exam.common.protocol.Message;
import vn.ltm.exam.common.protocol.MessageType;
import vn.ltm.exam.server.ServerContext;
import vn.ltm.exam.server.handler.MessageRouter.Access;
import vn.ltm.exam.server.log.EventLogger.Actor;
import vn.ltm.exam.server.net.ClientHandler;
import vn.ltm.exam.server.service.AuthService;
import vn.ltm.exam.server.session.Session;

/** LOGIN, RESUME, LOGOUT, PASSWORD_CHANGE, PING */
public class AuthHandler {
    private final ServerContext ctx;
    private final AuthService auth;

    public AuthHandler(ServerContext ctx, AuthService auth) {
        this.ctx = ctx;
        this.auth = auth;
    }

    public void register(MessageRouter router) {
        router.register(MessageType.LOGIN, Access.PUBLIC, this::login);
        router.register(MessageType.RESUME, Access.PUBLIC, this::resume);
        router.register(MessageType.LOGOUT, Access.ANY_USER, this::logout);
        router.register(MessageType.PASSWORD_CHANGE, Access.ANY_USER, this::changePassword);
        router.register(MessageType.PING, Access.PUBLIC, this::ping);
    }

    private void login(ClientHandler client, Message msg) {
        if (client.session() != null) {
            throw new ApiException(ErrorCode.INVALID_STATE, "Kết nối này đã đăng nhập");
        }
        LoginRequest req = msg.dataAs(LoginRequest.class);
        if (req.role() == null || isBlank(req.username()) || isBlank(req.password())) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "Cần role, username, password");
        }
        if (req.role() != client.allowedRole()) {
            // Mỗi vai trò có cổng riêng: thí sinh không thể đăng nhập ở cổng giám thị/quản trị và ngược lại.
            ctx.logger().log(null, Actor.SYSTEM, req.username(), "LOGIN_WRONG_PORT",
                    "role=" + req.role() + ", cổng dành cho " + client.allowedRole(), client.remoteIp());
            throw new ApiException(ErrorCode.FORBIDDEN, "Cổng này chỉ dành cho " + roleLabel(client.allowedRole())
                    + ". Hãy dùng đúng ứng dụng và địa chỉ của bạn.");
        }
        String username = req.role() == Role.STUDENT ? req.username().trim().toUpperCase() : req.username().trim();
        Actor actor = Actor.of(req.role());

        Session session;
        try {
            session = auth.login(req.role(), username, req.password(), client, client.remoteIp());
        } catch (ApiException e) {
            ctx.logger().log(null, actor, username, "LOGIN_FAILED", e.code().name(), client.remoteIp());
            throw e;
        }
        // Một tài khoản – một phiên
        if (!ctx.sessions().tryRegister(session)) {
            ctx.logger().log(null, actor, username, "LOGIN_REJECTED", "Đang đăng nhập ở máy khác", client.remoteIp());
            throw new ApiException(ErrorCode.ALREADY_LOGGED_IN, "Tài khoản đang đăng nhập ở máy khác");
        }
        client.setSession(session);
        ctx.logger().log(null, actor, username, "LOGIN", null, client.remoteIp());
        client.send(MessageType.LOGIN_OK, msg.getReqId(), new LoginOk(session.role(), session.username(),
                session.fullName(), System.currentTimeMillis(), auth.issueResumeToken(session.role(), session.username())));
    }

    /** Trang web tải lại (F5): vào lại bằng mã phiên nhận lúc đăng nhập, không cần mật khẩu. */
    private void resume(ClientHandler client, Message msg) {
        if (client.session() != null) {
            throw new ApiException(ErrorCode.INVALID_STATE, "Kết nối này đã đăng nhập");
        }
        ResumeRequest req = msg.dataAs(ResumeRequest.class);
        if (req.role() == null || req.role() != client.allowedRole()) {
            throw new ApiException(ErrorCode.FORBIDDEN, "Cổng này chỉ dành cho " + roleLabel(client.allowedRole()));
        }
        Session session = auth.resume(req.role(), req.token(), client);
        if (!ctx.sessions().tryRegister(session)) {
            // thường là kết nối của trang cũ chưa kịp đóng: trang web sẽ thử lại sau vài giây
            throw new ApiException(ErrorCode.ALREADY_LOGGED_IN, "Tài khoản đang đăng nhập ở máy khác");
        }
        client.setSession(session);
        ctx.logger().log(null, Actor.of(session.role()), session.username(), "LOGIN", "vào lại bằng mã phiên", client.remoteIp());
        client.send(MessageType.LOGIN_OK, msg.getReqId(), new LoginOk(session.role(), session.username(),
                session.fullName(), System.currentTimeMillis(), req.token()));
    }

    private void logout(ClientHandler client, Message msg) {
        Session s = client.session();
        if (s != null) auth.revokeResumeTokens(s.role(), s.username());
        client.logout(); // đóng kết nối; ClientHandler tự dọn phiên và ghi log LOGOUT
    }

    /** Đổi xong thì mọi mã phiên cũ hết hiệu lực; trả mã mới để trang web đang mở vẫn F5 được. */
    private void changePassword(ClientHandler client, Message msg) {
        PasswordChangeRequest req = msg.dataAs(PasswordChangeRequest.class);
        Session s = client.session();
        auth.changePassword(s, req.oldPassword(), req.newPassword(), client.remoteIp());
        ctx.logger().log(null, Actor.of(s.role()), s.username(), "PASSWORD_CHANGE", null, client.remoteIp());
        client.send(MessageType.PASSWORD_CHANGED, msg.getReqId(),
                java.util.Map.of("resumeToken", auth.issueResumeToken(s.role(), s.username())));
    }

    private void ping(ClientHandler client, Message msg) {
        client.send(MessageType.PONG, msg.getReqId(), new Pong(System.currentTimeMillis()));
    }

    private static String roleLabel(Role role) {
        return switch (role) {
            case ADMIN -> "quản trị";
            case PROCTOR -> "giám thị";
            case STUDENT -> "thí sinh";
        };
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
