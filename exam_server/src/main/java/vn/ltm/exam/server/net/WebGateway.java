package vn.ltm.exam.server.net;

import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.staticfiles.Location;
import io.javalin.websocket.WsConfig;
import io.javalin.websocket.WsContext;
import org.eclipse.jetty.server.HttpConfiguration;
import org.eclipse.jetty.server.HttpConnectionFactory;
import org.eclipse.jetty.server.SecureRequestCustomizer;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.SslConnectionFactory;
import org.eclipse.jetty.util.ssl.SslContextFactory;
import vn.ltm.exam.common.model.Enums.Role;
import vn.ltm.exam.common.protocol.JsonCodec;
import vn.ltm.exam.common.util.Console;
import vn.ltm.exam.server.ServerConfig;
import vn.ltm.exam.server.ServerContext;
import vn.ltm.exam.server.handler.ApiException;
import vn.ltm.exam.server.service.ImportService;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Cổng web dùng trình duyệt: phục vụ trang web (thư mục resources/web) và WebSocket /ws/student, /ws/admin,
 * /ws/proctor trên CÙNG một cổng, nên người dùng chỉ cần gõ địa chỉ vào trình duyệt, không cài gì.
 *
 * Mỗi kết nối WebSocket được bọc thành WebSocketChannel rồi giao cho ClientHandler y như kết nối TCP,
 * do đó đăng nhập, phân quyền, phòng thi, heartbeat... dùng đúng mã nguồn cũ.
 * Mỗi đường dẫn WebSocket gắn với MỘT vai trò; ClientHandler từ chối đăng nhập sai vai trò như ở cổng TCP.
 */
public class WebGateway {
    public static final String STUDENT_PATH = "/ws/student";
    public static final String ADMIN_PATH = "/ws/admin";
    public static final String PROCTOR_PATH = "/ws/proctor";
    /** 64 KB là thừa cho thông điệp của thí sinh (đáp án, đánh dấu, PING...). */
    private static final int MAX_FRAME_BYTES = 64 * 1024;
    /** Trình duyệt gửi PING mỗi 5 giây; quá 60 giây không có frame nào thì Jetty tự đóng. */
    private static final Duration IDLE_TIMEOUT = Duration.ofSeconds(60);

    private final ServerConfig config;
    private final ServerContext ctx;
    private final Map<Role, ThreadPoolExecutor> pools = new EnumMap<>(Role.class);
    private final byte[] studentPage;
    private final byte[] staffPage;
    private final Map<String, WebSocketChannel> channels = new ConcurrentHashMap<>();
    private volatile Javalin app;

    private final ImportService imports;

    public WebGateway(ServerConfig config, ServerContext ctx, ImportService imports) {
        this.imports = imports;
        this.config = config;
        this.ctx = ctx;
        for (Role role : Role.values()) {
            AtomicInteger n = new AtomicInteger();
            String prefix = "web-" + role.name().toLowerCase() + "-";
            pools.put(role, new ThreadPoolExecutor(2, Math.max(2, config.maxClientsOf(role)), 60, TimeUnit.SECONDS,
                    new SynchronousQueue<>(), r -> new Thread(r, prefix + n.incrementAndGet())));
        }
        this.studentPage = loadPage("index.html");
        this.staffPage = loadPage("staff.html");
    }

    private static byte[] loadPage(String name) {
        try (InputStream in = WebGateway.class.getResourceAsStream("/web/" + name)) {
            if (in == null) throw new IllegalStateException("Thiếu tài nguyên web/" + name);
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Trang nào ứng với địa chỉ gốc "/": admin.<miền> và proctor.<miền> mở trang quản lý, còn lại là trang thí sinh. */
    private static boolean isStaffHost(String host) {
        if (host == null) return false;
        String h = host.toLowerCase();
        return h.startsWith("admin.") || h.startsWith("proctor.");
    }

    public int port() {
        return config.webPort();
    }

    /** Mở cổng và quay lại ngay (Jetty chạy trên luồng riêng). Ném RuntimeException nếu không mở được cổng. */
    public void start() {
        boolean https = config.tls();
        Javalin a = Javalin.create(cfg -> {
            cfg.showJavalinBanner = false;
            if (https) {
                // HTTPS dùng chung khóa/chứng chỉ với các cổng TCP (PKCS12: server.p12 hoặc đổi từ fullchain.pem + privkey.pem)
                cfg.jetty.addConnector((server, httpConfig) -> {
                    SslContextFactory.Server ssl = new SslContextFactory.Server();
                    ssl.setKeyStorePath(config.keyStore().toString());
                    ssl.setKeyStoreType("PKCS12");
                    ssl.setKeyStorePassword(config.keyPassword());
                    ssl.setIncludeProtocols("TLSv1.3", "TLSv1.2");
                    HttpConfiguration https2 = new HttpConfiguration(httpConfig);
                    https2.addCustomizer(new SecureRequestCustomizer());
                    ServerConnector c = new ServerConnector(server, new SslConnectionFactory(ssl, "http/1.1"),
                            new HttpConnectionFactory(https2));
                    c.setPort(config.webPort());
                    return c;
                });
            }
            cfg.staticFiles.add("/web", Location.CLASSPATH);
            cfg.jetty.modifyWebSocketServletFactory(f -> {
                f.setIdleTimeout(IDLE_TIMEOUT);
                f.setMaxTextMessageSize(MAX_FRAME_BYTES);
            });
        });
        a.before(h -> {
            h.header("X-Content-Type-Options", "nosniff").header("X-Frame-Options", "DENY").header("Referrer-Policy", "no-referrer");
            h.header("Permissions-Policy", "camera=(self), microphone=(), geolocation=()");
            // 'wasm-unsafe-eval' + blob: chỉ để chạy bộ nhận diện khuôn mặt (WebAssembly) đặt ngay trên server này
            h.header("Content-Security-Policy", "default-src 'self'; script-src 'self' 'unsafe-inline' 'wasm-unsafe-eval' blob:; "
                    + "style-src 'self' 'unsafe-inline'; img-src 'self' data: blob:; connect-src 'self' ws: wss:; "
                    + "frame-ancestors 'none'; base-uri 'none'; form-action 'self'");
            if (h.path().startsWith("/vendor/")) h.header("Cache-Control", "public, max-age=604800");
            if (https) h.header("Strict-Transport-Security", "max-age=31536000");
        });
        a.get("/health", this::health);
        a.get("/", ctx -> servePage(ctx, isStaffHost(ctx.host()) ? staffPage : studentPage));
        a.get("/admin", ctx -> servePage(ctx, staffPage));
        a.get("/proctor", ctx -> servePage(ctx, staffPage));
        a.post("/api/import", this::upload);
        a.ws(STUDENT_PATH, ws -> configureSocket(ws, Role.STUDENT));
        a.ws(ADMIN_PATH, ws -> configureSocket(ws, Role.ADMIN));
        a.ws(PROCTOR_PATH, ws -> configureSocket(ws, Role.PROCTOR));
        if (https) a.start(); else a.start(config.webPort());
        app = a;
        String scheme = https ? "https" : "http";
        boolean defaultPort = config.webPort() == (https ? 443 : 80);
        Console.OUT.println("[Server] Cổng " + config.webPort() + " dành cho trang web (" + scheme + "://<địa chỉ máy>"
                + (defaultPort ? "" : ":" + config.webPort()) + "/ cho thí sinh, /admin, /proctor cho quản lý), WebSocket "
                + STUDENT_PATH + ", " + ADMIN_PATH + ", " + PROCTOR_PATH
                + (https ? " – MÃ HÓA TLS" : " – KHÔNG mã hóa"));
    }

    /** Cho Docker/giám sát ngoài: 200 khi server và CSDL đều phản hồi. */
    private void health(Context http) {
        try (var c = ctx.db().getConnection(); var st = c.createStatement(); var rs = st.executeQuery("SELECT 1")) {
            rs.next();
            reply(http, 200, Map.of("status", "ok"));
        } catch (Exception e) {
            reply(http, 503, Map.of("status", "db_error"));
        }
    }

    private static void servePage(Context ctx, byte[] page) {
        ctx.contentType("text/html; charset=utf-8").header("Cache-Control", "no-cache").result(page);
    }

    /** Trang quản trị tải file lên: thân yêu cầu là nội dung file, mã xác thực ở header X-Upload-Token. */
    private void upload(Context http) throws IOException {
        String token = http.header("X-Upload-Token");
        // Kiểm tra mã TRƯỚC khi đọc thân yêu cầu để người lạ không đẩy được dữ liệu lớn vào bộ nhớ
        if (!imports.isValidToken(token)) {
            reply(http, 403, Map.of("message", "Không có quyền tải file"));
            return;
        }
        int max = ImportService.MAX_UPLOAD_BYTES;
        byte[] data = http.req().getContentLengthLong() > max ? null : http.bodyInputStream().readNBytes(max + 1);
        if (data == null || data.length > max) {
            reply(http, 413, Map.of("message", "File quá lớn, tối đa " + max / 1024 / 1024 + " MB"));
            return;
        }
        try {
            String exam = http.queryParam("examId");
            reply(http, 200, imports.handle(token, http.queryParam("kind"), http.queryParam("name"), data,
                    "true".equals(http.queryParam("preview")), exam == null || exam.isBlank() ? null : Long.valueOf(exam)));
        } catch (NumberFormatException e) {
            reply(http, 400, Map.of("message", "Mã phòng thi không hợp lệ"));
        } catch (ApiException e) {
            reply(http, 400, Map.of("message", e.getMessage()));
        }
    }

    private static void reply(Context http, int status, Object body) {
        http.status(status).contentType("application/json; charset=utf-8").result(JsonCodec.gson().toJson(body));
    }

    private void configureSocket(WsConfig ws, Role role) {
        ThreadPoolExecutor clientPool = pools.get(role);
        ws.onConnect(wsCtx -> {
            String remote = remoteIp(wsCtx);
            Consumer<String> sender = wsCtx::send;
            WebSocketChannel channel = new WebSocketChannel(sender, wsCtx::closeSession, remote);
            channels.put(wsCtx.sessionId(), channel);
            try {
                clientPool.execute(new ClientHandler(channel, remote, ctx, role));
            } catch (RejectedExecutionException e) {
                Console.ERR.println("[Server] Quá tải, từ chối kết nối web từ " + remote);
                channels.remove(wsCtx.sessionId());
                channel.close();
            }
        });
        ws.onMessage(wsCtx -> {
            WebSocketChannel channel = channels.get(wsCtx.sessionId());
            if (channel != null) channel.onText(wsCtx.message());
        });
        ws.onClose(wsCtx -> {
            WebSocketChannel channel = channels.remove(wsCtx.sessionId());
            if (channel != null) channel.onRemoteClosed();
        });
        ws.onError(wsCtx -> {
            WebSocketChannel channel = channels.remove(wsCtx.sessionId());
            if (channel != null) channel.onRemoteClosed();
        });
    }

    /**
     * IP thật của người dùng. Qua Cloudflare Tunnel thì địa chỉ socket luôn là máy chạy cloudflared, IP thật nằm ở header
     * CF-Connecting-IP; header này ai cũng giả được nên chỉ tin khi kết nối đến từ proxy khai báo trong TRUSTED_PROXIES.
     */
    private String remoteIp(WsContext wsCtx) {
        SocketAddress a = wsCtx.session.getRemoteAddress();
        if (!(a instanceof InetSocketAddress isa) || isa.getAddress() == null) return "?";
        String real = wsCtx.header("CF-Connecting-IP");
        if (real != null && real.matches("[0-9a-fA-F:.]{3,45}") && isTrustedProxy(isa.getAddress())) return real;
        return isa.getAddress().getHostAddress();
    }

    private boolean isTrustedProxy(InetAddress peer) {
        for (String host : config.trustedProxies()) {
            try {
                if (Arrays.asList(InetAddress.getAllByName(host)).contains(peer)) return true;
            } catch (UnknownHostException e) {
                // proxy chưa chạy: coi như không tin
            }
        }
        return false;
    }

    public void stop() {
        Javalin a = app;
        if (a != null) a.stop();
        channels.values().forEach(WebSocketChannel::close);
        pools.values().forEach(ThreadPoolExecutor::shutdownNow);
    }
}
