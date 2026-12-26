package vn.ltm.exam.server;

import vn.ltm.exam.common.model.Enums.Role;
import vn.ltm.exam.common.util.Console;
import vn.ltm.exam.server.dao.AssignmentDao;
import vn.ltm.exam.server.dao.AttemptDao;
import vn.ltm.exam.server.dao.EventLogDao;
import vn.ltm.exam.server.dao.ExamDao;
import vn.ltm.exam.server.dao.QuestionDao;
import vn.ltm.exam.server.dao.SeriesDao;
import vn.ltm.exam.server.dao.UserDao;
import vn.ltm.exam.server.db.DataSeeder;
import vn.ltm.exam.server.db.Database;
import vn.ltm.exam.server.handler.AccountAdminHandler;
import vn.ltm.exam.server.handler.AuthHandler;
import vn.ltm.exam.server.handler.ExamAdminHandler;
import vn.ltm.exam.server.handler.MessageRouter;
import vn.ltm.exam.server.handler.QuestionAdminHandler;
import vn.ltm.exam.server.handler.StudentExamHandler;
import vn.ltm.exam.server.log.EventLogger;
import vn.ltm.exam.server.net.ExamServer;
import vn.ltm.exam.server.net.HeartbeatMonitor;
import vn.ltm.exam.server.net.WebGateway;
import vn.ltm.exam.common.protocol.MessageType;
import vn.ltm.exam.server.service.ImportService;
import vn.ltm.exam.server.room.ExamRoomManager;
import vn.ltm.exam.server.security.LoginGuard;
import vn.ltm.exam.server.security.PasswordHasher;
import vn.ltm.exam.server.service.AccountService;
import vn.ltm.exam.server.service.AuthService;
import vn.ltm.exam.server.service.ExamService;
import vn.ltm.exam.server.service.QuestionService;
import vn.ltm.exam.server.service.RecoveryService;
import vn.ltm.exam.server.session.SessionManager;

import java.io.IOException;
import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Khởi động server. Ba cổng, ba vai trò, dùng chung một bộ phòng thi và một CSDL:
 *   quản trị : 2203   giám thị : 1702   thí sinh : 2009
 * Thứ tự: CSDL (chờ SQL Server sẵn sàng) -> lược đồ -> dữ liệu mẫu -> thành phần -> handler -> mở cổng.
 * Xem ServerConfig để biết cách cấu hình (server.properties, biến môi trường, tham số dòng lệnh).
 */
public class ServerMain {
    private static final int DB_RETRIES = 60;
    private static final long DB_RETRY_MS = 2_000;

    public static void main(String[] args) throws Exception {
        ServerConfig config = ServerConfig.fromArgs(args);

        Database db = new Database(config.dbUrl(), config.dbUser(), config.dbPassword());
        if (!prepareDatabase(db, config)) {
            db.close();
            System.exit(1);
            return;
        }
        if (!checkSecurity(config, new UserDao(db))) {
            db.close();
            System.exit(3);
            return;
        }
        if (new DataSeeder(db, config.adminPassword(), config.seedDemo()).seedIfEmpty()) {
            Console.OUT.println("[Server] Đã tạo dữ liệu ban đầu"
                    + (config.seedDemo() ? ": admin, giám thị giamthi1, SV001..SV060 (mật khẩu 123456), phòng P101" : ": tài khoản admin"));
        }
        Running server = launch(config, db);
        Runtime.getRuntime().addShutdownHook(new Thread(server::close, "shutdown"));
        server.join();
    }

    /**
     * Không cho chạy thật với mật khẩu mặc định hoặc không mã hóa. SEED_DEMO=true (chạy thử) thì chỉ cảnh báo.
     * Đã đặt ADMIN_PASSWORD thì mật khẩu của tài khoản admin luôn theo nó: mỗi lần khởi động, CSDL khác thì đổi lại.
     */
    static boolean checkSecurity(ServerConfig config, UserDao users) {
        List<String> problems = new java.util.ArrayList<>(config.insecurities());
        var admin = users.findAdmin("admin").orElse(null);
        boolean defaultAdmin = admin != null
                && PasswordHasher.verify(ServerConfig.DEFAULT_ADMIN_PASSWORD, admin.salt(), admin.passwordHash());
        boolean passwordSet = !ServerConfig.DEFAULT_ADMIN_PASSWORD.equals(config.adminPassword());
        if (admin != null && config.strongAdminPassword()) {
            if (!PasswordHasher.verify(config.adminPassword(), admin.salt(), admin.passwordHash())) {
                String salt = PasswordHasher.newSalt();
                users.updatePassword("admins", admin.id(), PasswordHasher.hash(config.adminPassword(), salt), salt);
                Console.OUT.println("[Server] Mật khẩu tài khoản admin khác ADMIN_PASSWORD -> đã đặt lại theo ADMIN_PASSWORD");
            }
        } else if (passwordSet && !config.strongAdminPassword()) {
            problems.add("ADMIN_PASSWORD ngắn hơn " + ServerConfig.MIN_ADMIN_PASSWORD
                    + " ký tự: đặt mật khẩu dài hơn trong .env");
        } else if (defaultAdmin || (admin == null && !users.hasAdmin() && !config.strongAdminPassword())) {
            problems.add("Mật khẩu admin là mặc định hoặc ngắn hơn " + ServerConfig.MIN_ADMIN_PASSWORD
                    + " ký tự: đặt ADMIN_PASSWORD");
        }
        var demo = users.findProctor("giamthi1").orElse(null);
        if (demo != null && !demo.locked() && PasswordHasher.verify("123456", demo.salt(), demo.passwordHash())) {
            Console.ERR.println("[Server] CẢNH BÁO: CSDL còn tài khoản mẫu giamthi1 và SV001..SV060 (mật khẩu 123456). "
                    + "Hãy khóa hoặc cấp lại mật khẩu ở tab Tài khoản trước khi thi thật.");
        }
        if (problems.isEmpty()) return true;
        for (String p : problems) Console.ERR.println("[Server] " + (config.seedDemo() ? "CẢNH BÁO: " : "KHÔNG AN TOÀN: ") + p);
        if (config.seedDemo()) return true;
        Console.ERR.println("[Server] Dừng lại. Sửa các mục trên trong .env rồi chạy lại (chỉ chạy thử thì đặt SEED_DEMO=true).");
        return false;
    }

    /** Server đang chạy; close() dừng mọi thứ (kể cả CSDL). */
    public record Running(ServerContext ctx, List<ExamServer> servers, WebGateway web, List<Thread> threads) implements AutoCloseable {
        void join() throws InterruptedException {
            for (Thread t : threads) t.join();
        }

        @Override
        public void close() {
            Console.OUT.println("[Server] Đang tắt...");
            if (web != null) web.stop();
            servers.forEach(ExamServer::shutdown);
            ctx.scheduler().shutdownNow();
            ctx.logger().close();
            ctx.db().close();
        }
    }

    /** Nối các thành phần rồi mở cổng. Kiểm thử tự động cũng dùng hàm này với CSDL trong bộ nhớ. */
    static Running launch(ServerConfig config, Database db) {
        // Luồng hẹn giờ dùng chung: kết thúc phòng thi, TIME_SYNC, heartbeat, cập nhật cho giám thị
        AtomicInteger n = new AtomicInteger();
        ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(4, r -> {
            Thread t = new Thread(r, "scheduler-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        });

        UserDao users = new UserDao(db);
        ExamDao exams = new ExamDao(db);
        AttemptDao attempts = new AttemptDao(db);
        AssignmentDao assignments = new AssignmentDao(db);
        SeriesDao series = new SeriesDao(db);
        EventLogger logger = new EventLogger(new EventLogDao(db));
        SessionManager sessions = new SessionManager();
        ExamRoomManager rooms = new ExamRoomManager(exams, attempts, assignments, logger, scheduler);
        MessageRouter router = new MessageRouter();
        HeartbeatMonitor heartbeat = new HeartbeatMonitor();

        ServerContext ctx = new ServerContext(scheduler, heartbeat, config, db, users, exams, attempts, assignments,
                logger, sessions, rooms, router);
        AuthService auth = new AuthService(users, new LoginGuard());
        new AuthHandler(ctx, auth).register(router);
        new StudentExamHandler(ctx).register(router);
        new ExamAdminHandler(ctx, new ExamService(exams, series, logger)).register(router);
        QuestionDao questions = new QuestionDao(db);
        QuestionService questionService = new QuestionService(questions, logger);
        AccountService accountService = new AccountService(users, assignments, exams, logger, sessions, auth);
        new QuestionAdminHandler(questions, questionService).register(router);
        new AccountAdminHandler(accountService, series, logger).register(router);
        ImportService imports = new ImportService(questionService, accountService);
        router.register(MessageType.UPLOAD_TOKEN, MessageRouter.Access.ADMIN, (client, msg) ->
                client.send(MessageType.UPLOAD_TOKEN_RESULT, msg.getReqId(), java.util.Map.of("token",
                        imports.issueToken(client.session().userId(), client.session().username()))));

        List<ExamServer> servers = List.of(
                new ExamServer(config, ctx, Role.ADMIN),
                new ExamServer(config, ctx, Role.PROCTOR),
                new ExamServer(config, ctx, Role.STUDENT));
        WebGateway web = config.webPort() > 0 ? new WebGateway(config, ctx, imports) : null;

        logger.system("SERVER_START", "db=" + config.dbUrlForLog() + ", cổng admin/giám thị/thí sinh="
                + config.adminPort() + "/" + config.proctorPort() + "/" + config.studentPort());
        new RecoveryService(exams, attempts, rooms, logger).recover();   // khôi phục phòng thi dở dang (nếu có)
        heartbeat.start(scheduler);
        if (web != null) {
            try {
                web.start();
            } catch (RuntimeException e) {
                Console.ERR.println("[Server] Không mở được cổng web " + web.port() + ": " + e.getMessage()
                        + " (đổi bằng WEB_PORT / --web-port, hoặc 0 để tắt)");
                System.exit(2);
            }
        }

        // Mỗi cổng chạy vòng accept() trên luồng riêng; nếu một cổng lỗi (vd. đã bị chiếm) thì tắt cả server.
        List<Thread> threads = servers.stream().map(s -> {
            Thread t = new Thread(() -> {
                try {
                    s.start();
                } catch (IOException e) {
                    Console.ERR.println("[Server] Không mở được cổng " + s.port() + " (" + s.role() + "): " + e.getMessage());
                    System.exit(2);
                }
            }, "accept-" + s.role().name().toLowerCase());
            t.start();
            return t;
        }).toList();
        return new Running(ctx, servers, web, threads);
    }

    /**
     * Kết nối CSDL, tạo/nâng cấp lược đồ. SQL Server trong Docker khởi động chậm hơn server nên thử lại tối đa ~2 phút.
     */
    private static boolean prepareDatabase(Database db, ServerConfig config) throws InterruptedException {
        SQLException last = null;
        for (int attempt = 1; attempt <= DB_RETRIES; attempt++) {
            try {
                db.ensureDatabaseExists();               // SQL Server: tạo database ExamDB nếu chưa có
                if (db.initSchema()) Console.OUT.println("[Server] Đã tạo các bảng từ schema.sql");
                return true;
            } catch (SQLException e) {
                last = e;
                Console.ERR.println("[Server] Chưa kết nối được CSDL (lần " + attempt + "/" + DB_RETRIES + "): " + e.getMessage());
                Thread.sleep(DB_RETRY_MS);
            } catch (IOException e) {
                Console.ERR.println("[Server] Lỗi đọc schema.sql: " + e.getMessage());
                return false;
            }
        }
        Console.ERR.println("[Server] Không kết nối được CSDL " + config.dbUrlForLog() + "\n  -> "
                + (last == null ? "" : last.getMessage())
                + "\n  Kiểm tra: SQL Server đã chạy, bật TCP/IP cổng 1433, đúng tài khoản trong cấu hình");
        return false;
    }
}
