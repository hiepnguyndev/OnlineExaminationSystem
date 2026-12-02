package vn.ltm.exam.server.handler;

import vn.ltm.exam.common.protocol.Message;
import vn.ltm.exam.server.net.ClientHandler;

/** Xử lý một loại thông điệp. Ném ApiException để trả lỗi cho client. */
@FunctionalInterface
public interface RequestHandler {
    void handle(ClientHandler client, Message msg) throws Exception;
}
