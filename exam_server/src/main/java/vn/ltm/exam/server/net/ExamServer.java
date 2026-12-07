package vn.ltm.exam.server.net;

import vn.ltm.exam.common.model.Enums.Role;
import vn.ltm.exam.common.net.TlsSupport;
import vn.ltm.exam.common.util.Console;
import vn.ltm.exam.server.ServerConfig;
import vn.ltm.exam.server.ServerContext;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Vòng accept() của server. Mỗi client được giao cho 1 luồng trong pool.
 *
 * Pool dùng ThreadPoolExecutor với SynchronousQueue (không xếp hàng):
 *  - luồng rảnh được tái sử dụng, thiếu thì tạo mới tới tối đa maxClients;
 *  - vượt quá maxClients thì TỪ CHỐI ngay (đóng socket) thay vì để client treo chờ vô hạn.
 */
public class ExamServer {
    private final ServerConfig config;
    private final ServerContext ctx;
    private final Role role;
    private final int port;
    private final ThreadPoolExecutor clientPool;
    private volatile ServerSocket serverSocket;
    private volatile boolean running;

    /** Một ExamServer = một cổng = một vai trò (quản trị / giám thị / thí sinh). */
    public ExamServer(ServerConfig config, ServerContext ctx, Role role) {
        this.config = config;
        this.ctx = ctx;
        this.role = role;
        this.port = config.portOf(role);
        AtomicInteger n = new AtomicInteger();
        String prefix = role.name().toLowerCase() + "-";
        this.clientPool = new ThreadPoolExecutor(2, config.maxClientsOf(role), 60, TimeUnit.SECONDS,
                new SynchronousQueue<>(), r -> new Thread(r, prefix + n.incrementAndGet()));
    }

    public Role role() {
        return role;
    }

    public int port() {
        return port;
    }

    /** Chạy vòng accept trên luồng hiện tại cho tới khi shutdown(). */
    public void start() throws IOException {
        if (config.tls()) {
            // TLS: bắt tay diễn ra ở lần đọc đầu tiên trên luồng của ClientHandler,
            // nên một client bắt tay chậm/không bắt tay không chặn vòng accept() của mọi người.
            SSLContext ssl = TlsSupport.serverContext(config.keyStore(), config.keyPassword());
            SSLServerSocket ss = (SSLServerSocket) ssl.getServerSocketFactory().createServerSocket(port);
            TlsSupport.harden(ss);
            serverSocket = ss;
        } else {
            serverSocket = new ServerSocket(port);
        }
        running = true;
        Console.OUT.println("[Server] Cổng " + port + " dành cho " + role
                + (config.tls() ? " – MÃ HÓA TLS (" + config.keyStore() + ")" : " – KHÔNG mã hóa")
                + ", tối đa " + config.maxClientsOf(role) + " kết nối đồng thời");
        while (running) {
            Socket socket;
            try {
                socket = serverSocket.accept();
            } catch (SocketException e) {
                if (!running) break;      // serverSocket bị đóng do shutdown()
                throw e;
            }
            socket.setTcpNoDelay(true);
            socket.setKeepAlive(true);
            try {
                clientPool.execute(new ClientHandler(socket, ctx, role));
            } catch (RejectedExecutionException e) {
                Console.ERR.println("[Server] Quá tải, từ chối " + socket.getInetAddress());
                socket.close();
            }
        }
    }

    public void shutdown() {
        running = false;
        try {
            if (serverSocket != null) serverSocket.close();
        } catch (IOException ignored) { }
        clientPool.shutdownNow(); // ngắt các luồng; socket client sẽ đóng theo
        try {
            clientPool.awaitTermination(3, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
