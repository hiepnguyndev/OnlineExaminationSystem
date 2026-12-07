package vn.ltm.exam.server.db;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Pool kết nối JDBC tự viết (không dùng thư viện ngoài).
 *
 * Vì sao cần: mở một kết nối tới SQL Server tốn thời gian (bắt tay mạng, đăng nhập),
 * trong khi 50 thí sinh có thể cùng lưu đáp án một lúc. Pool giữ sẵn tối đa maxSize kết nối để dùng lại.
 *
 * Cách dùng giữ nguyên như JDBC thường: try (Connection c = pool.borrow()) { ... }
 * close() trên kết nối mượn KHÔNG đóng thật mà trả kết nối về pool (dùng java.lang.reflect.Proxy).
 *
 * An toàn luồng: hàng đợi BlockingQueue + bộ đếm AtomicInteger; luồng nào hết kết nối sẽ chờ tối đa 10 giây.
 */
public class ConnectionPool implements AutoCloseable {
    private static final long BORROW_TIMEOUT_MS = 10_000;
    private static final int VALIDATE_TIMEOUT_SEC = 2;
    /** Chỉ kiểm tra lại kết nối đã nằm không quá lâu (tránh tốn 1 lượt hỏi CSDL cho mỗi lần mượn). */
    private static final long VALIDATE_AFTER_IDLE_MS = 30_000;

    /** Kết nối đang rảnh kèm thời điểm được trả về pool. */
    private record Idle(Connection conn, long since) { }

    private final String url;
    private final String user;
    private final String password;
    private final int maxSize;
    private final BlockingQueue<Idle> idle;
    private final AtomicInteger created = new AtomicInteger();
    private volatile boolean closed;

    public ConnectionPool(String url, String user, String password, int maxSize) {
        this.url = url;
        this.user = user;
        this.password = password;
        this.maxSize = maxSize;
        this.idle = new ArrayBlockingQueue<>(maxSize);
    }

    public Connection borrow() throws SQLException {
        if (closed) throw new SQLException("Pool kết nối đã đóng");
        Connection real = null;
        Idle i;
        while (real == null && (i = idle.poll()) != null) {
            // kết nối rảnh lâu có thể đã bị SQL Server / mạng ngắt -> kiểm tra trước khi dùng
            if (System.currentTimeMillis() - i.since() < VALIDATE_AFTER_IDLE_MS || isUsable(i.conn())) real = i.conn();
            else discard(i.conn());
        }
        if (real == null) {
            if (created.incrementAndGet() <= maxSize) {
                try {
                    real = DriverManager.getConnection(url, user, password);
                } catch (SQLException e) {
                    created.decrementAndGet();
                    throw e;
                }
            } else {
                created.decrementAndGet();
                Idle waited;
                try {
                    waited = idle.poll(BORROW_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new SQLException("Bị ngắt khi chờ kết nối CSDL", e);
                }
                if (waited != null) real = waited.conn();
                if (real == null) throw new SQLException("Hết kết nối CSDL (đã chờ " + BORROW_TIMEOUT_MS / 1000 + " giây)");
            }
        }
        return wrap(real);
    }

    /** Bọc kết nối thật: close() -> trả về pool; các method khác chuyển thẳng cho kết nối thật. */
    private Connection wrap(Connection real) {
        boolean[] returned = {false};
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "close" -> {
                            if (!returned[0]) {
                                returned[0] = true;
                                release(real);
                            }
                            return null;
                        }
                        case "isClosed" -> {
                            return returned[0] || real.isClosed();
                        }
                        default -> {
                            if (returned[0]) throw new SQLException("Kết nối đã được trả về pool");
                            try {
                                return method.invoke(real, args);
                            } catch (InvocationTargetException e) {
                                throw e.getCause();
                            }
                        }
                    }
                });
    }

    private void release(Connection real) {
        try {
            if (closed || real.isClosed()) {
                discard(real);
                return;
            }
            if (!real.getAutoCommit()) {        // người dùng quên commit/rollback -> không để rò transaction
                real.rollback();
                real.setAutoCommit(true);
            }
            if (!idle.offer(new Idle(real, System.currentTimeMillis()))) discard(real);
        } catch (SQLException e) {
            discard(real);
        }
    }

    private boolean isUsable(Connection c) {
        try {
            return !c.isClosed() && c.isValid(VALIDATE_TIMEOUT_SEC);
        } catch (SQLException e) {
            return false;
        }
    }

    private void discard(Connection c) {
        created.decrementAndGet();
        try {
            c.close();
        } catch (SQLException ignored) {
            // đóng lặng lẽ
        }
    }

    @Override
    public void close() {
        closed = true;
        Idle i;
        while ((i = idle.poll()) != null) discard(i.conn());
    }
}
