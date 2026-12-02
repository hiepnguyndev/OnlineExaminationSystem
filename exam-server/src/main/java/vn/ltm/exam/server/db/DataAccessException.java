package vn.ltm.exam.server.db;

/** Bọc SQLException thành unchecked để tầng nghiệp vụ gọn hơn; MessageRouter bắt và trả INTERNAL_ERROR. */
public class DataAccessException extends RuntimeException {
    public DataAccessException(Throwable cause) {
        super(cause.getMessage(), cause);
    }
}
