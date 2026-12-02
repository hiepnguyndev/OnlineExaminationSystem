package vn.ltm.exam.server.handler;

import vn.ltm.exam.common.protocol.ErrorCode;

/** Lỗi nghiệp vụ có mã; MessageRouter chuyển thành thông điệp ERROR gửi cho client. */
public class ApiException extends RuntimeException {
    private final ErrorCode code;

    public ApiException(ErrorCode code, String message) {
        super(message);
        this.code = code;
    }

    public ErrorCode code() {
        return code;
    }
}
