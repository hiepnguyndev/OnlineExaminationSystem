package vn.ltm.exam.server.handler;

import vn.ltm.exam.common.dto.Dtos.LoginOk;
import vn.ltm.exam.common.dto.Dtos.LoginRequest;
import vn.ltm.exam.common.dto.Dtos.Pong;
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

/** LOGIN, LOGOUT, PING */
public class AuthHandler {
    private final ServerContext ctx;
    private final AuthService auth;

    public AuthHandler(ServerContext ctx, AuthService auth) {
        this.ctx = ctx;
        this.auth = auth;
    }

    public void register(MessageRouter router) {
        router.register(MessageType.LOGIN, Access.PUBLIC, this::login);
        router.register(MessageType.LOGOUT, Access.ANY_USER, this::logout);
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
        String username = req.role() == Role.STUDENT ? req.username().trim().toUpperCase() : req.username().trim();
        Actor actor = req.role() == Role.ADMIN ? Actor.ADMIN : Actor.STUDENT;

        Session session;
        try {
            session = auth.authenticate(req.role(), username, req.password(), client);
        } catch (ApiException e) {
            ctx.logger().log(null, actor, username, "LOGIN_FAILED", null, client.remoteIp());
            throw e;
        }
        // Một tài khoản – một phiên
        if (!ctx.sessions().tryRegister(session)) {
            ctx.logger().log(null, actor, username, "LOGIN_REJECTED", "Đang đăng nhập ở máy khác", client.remoteIp());
            throw new ApiException(ErrorCode.ALREADY_LOGGED_IN, "Tài khoản đang đăng nhập ở máy khác");
        }
        client.setSession(session);
        ctx.logger().log(null, actor, username, "LOGIN", null, client.remoteIp());
        client.send(MessageType.LOGIN_OK, msg.getReqId(),
                new LoginOk(session.role(), session.username(), session.fullName(), System.currentTimeMillis()));
    }

    private void logout(ClientHandler client, Message msg) {
        client.logout(); // đóng kết nối; ClientHandler tự dọn phiên và ghi log LOGOUT
    }

    private void ping(ClientHandler client, Message msg) {
        client.send(MessageType.PONG, msg.getReqId(), new Pong(System.currentTimeMillis()));
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
