package vn.ltm.exam.server.handler;

import com.google.gson.JsonParseException;
import vn.ltm.exam.common.model.Enums.Role;
import vn.ltm.exam.common.protocol.ErrorCode;
import vn.ltm.exam.common.protocol.Message;
import vn.ltm.exam.common.protocol.MessageType;
import vn.ltm.exam.common.util.Console;
import vn.ltm.exam.server.net.ClientHandler;
import vn.ltm.exam.server.session.Session;

import java.util.EnumMap;
import java.util.Map;

/**
 * Định tuyến thông điệp tới handler theo "type" và kiểm tra quyền truy cập tập trung,
 * để từng handler không phải lặp lại việc kiểm tra đăng nhập/vai trò.
 * Bảng routes chỉ được ghi lúc khởi động, sau đó chỉ đọc -> an toàn khi nhiều luồng dùng chung.
 */
public class MessageRouter {

    /** STAFF = quản trị hoặc giám thị. */
    public enum Access { PUBLIC, ANY_USER, STUDENT, ADMIN, PROCTOR, STAFF }

    private record Route(Access access, RequestHandler handler) { }

    private final Map<MessageType, Route> routes = new EnumMap<>(MessageType.class);

    public void register(MessageType type, Access access, RequestHandler handler) {
        routes.put(type, new Route(access, handler));
    }

    public void dispatch(ClientHandler client, Message msg) {
        Route route = routes.get(msg.getType());
        try {
            if (route == null) {
                throw new ApiException(ErrorCode.BAD_REQUEST, "Server chưa hỗ trợ " + msg.getType());
            }
            checkAccess(client.session(), route.access());
            route.handler().handle(client, msg);
        } catch (ApiException e) {
            client.sendError(msg.getReqId(), e.code(), e.getMessage());
        } catch (JsonParseException | IllegalArgumentException e) {
            client.sendError(msg.getReqId(), ErrorCode.BAD_REQUEST, "Dữ liệu không hợp lệ: " + e.getMessage());
        } catch (Exception e) {
            Console.ERR.println("[Router] Lỗi xử lý " + msg.getType() + ": " + e);
            e.printStackTrace(Console.ERR);
            client.sendError(msg.getReqId(), ErrorCode.INTERNAL_ERROR, "Lỗi máy chủ");
        }
    }

    private static void checkAccess(Session s, Access access) {
        if (access == Access.PUBLIC) return;
        if (s == null) throw new ApiException(ErrorCode.UNAUTHORIZED, "Bạn chưa đăng nhập");
        boolean allowed = switch (access) {
            case STUDENT -> s.role() == Role.STUDENT;
            case ADMIN -> s.role() == Role.ADMIN;
            case PROCTOR -> s.role() == Role.PROCTOR;
            case STAFF -> s.role() == Role.ADMIN || s.role() == Role.PROCTOR;
            default -> true;
        };
        if (!allowed) {
            throw new ApiException(ErrorCode.FORBIDDEN, "Bạn không có quyền thực hiện thao tác này");
        }
    }
}
