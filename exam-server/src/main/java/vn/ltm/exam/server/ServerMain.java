package vn.ltm.exam.server;

import vn.ltm.exam.common.util.Console;
import vn.ltm.exam.server.dao.AttemptDao;
import vn.ltm.exam.server.dao.EventLogDao;
import vn.ltm.exam.server.dao.ExamDao;
import vn.ltm.exam.server.dao.QuestionDao;
import vn.ltm.exam.server.dao.UserDao;
import vn.ltm.exam.server.db.DataSeeder;
import vn.ltm.exam.server.db.Database;
import vn.ltm.exam.server.handler.AuthHandler;
import vn.ltm.exam.server.handler.ExamAdminHandler;
import vn.ltm.exam.server.handler.MessageRouter;
import vn.ltm.exam.server.handler.QuestionAdminHandler;
import vn.ltm.exam.server.handler.StudentExamHandler;
import vn.ltm.exam.server.log.EventLogger;
import vn.ltm.exam.server.net.ExamServer;
import vn.ltm.exam.server.net.HeartbeatMonitor;
import vn.ltm.exam.server.room.ExamRoomManager;
import vn.ltm.exam.server.service.AuthService;
import vn.ltm.exam.server.service.ExamService;
import vn.ltm.exam.server.service.QuestionService;
import vn.ltm.exam.server.service.RecoveryService;
import vn.ltm.exam.server.session.SessionManager;

import java.sql.SQLException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Khởi động server: java -jar exam-server.jar [port=5555] [--tls ...] [--db-url ... --db-user ... --db-pass ...]
 * (hoặc khai báo trong server.properties – xem ServerConfig)
 * Thứ tự: CSDL -> dữ liệu mẫu -> các thành phần -> đăng ký handler -> mở cổng.
 */
public class ServerMain {
    public static void main(String[] args) throws Exception {
        ServerConfig config = ServerConfig.fromArgs(args);

        Database db = new Database(config.dbUrl(), config.dbUser(), config.dbPassword());
        try {
            db.ensureDatabaseExists();               // SQL Server: tạo database ExamDB nếu chưa có
            if (db.initSchema()) Console.OUT.println("[Server] Đã tạo các bảng từ schema.sql");
        } catch (SQLException e) {
            Console.ERR.println("[Server] Không kết nối được CSDL " + config.dbUrlForLog() + "\n  -> " + e.getMessage()
                    + "\n  Kiểm tra: SQL Server đã chạy, bật TCP/IP cổng 1433, đúng tài khoản trong server.properties");
            db.close();
            System.exit(1);
            return;
        }
        if (new DataSeeder(db).seedIfEmpty()) {
            Console.OUT.println("[Server] Đã tạo dữ liệu mẫu: admin/admin123, SV001..SV060/123456, phòng P101");
        }

        // Luồng hẹn giờ dùng chung: kết thúc kỳ thi, TIME_SYNC, heartbeat, cập nhật cho giám thị
        AtomicInteger n = new AtomicInteger();
        ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(4, r -> {
            Thread t = new Thread(r, "scheduler-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        });

        UserDao users = new UserDao(db);
        ExamDao exams = new ExamDao(db);
        AttemptDao attempts = new AttemptDao(db);
        EventLogger logger = new EventLogger(new EventLogDao(db));
        SessionManager sessions = new SessionManager();
        ExamRoomManager rooms = new ExamRoomManager(exams, attempts, logger, scheduler);
        MessageRouter router = new MessageRouter();
        HeartbeatMonitor heartbeat = new HeartbeatMonitor();

        ServerContext ctx = new ServerContext(scheduler, heartbeat, config, db, users, exams, attempts,
                logger, sessions, rooms, router);
        new AuthHandler(ctx, new AuthService(users)).register(router);
        new StudentExamHandler(ctx).register(router);
        new ExamAdminHandler(ctx, new ExamService(exams, logger)).register(router);
        QuestionDao questions = new QuestionDao(db);
        new QuestionAdminHandler(questions, new QuestionService(questions, logger)).register(router);

        ExamServer server = new ExamServer(config, ctx);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            Console.OUT.println("[Server] Đang tắt...");
            server.shutdown();
            scheduler.shutdownNow();
            logger.close();
            db.close();
        }, "shutdown"));

        logger.system("SERVER_START", "db=" + config.dbUrlForLog());
        new RecoveryService(exams, rooms, logger).recover();   // khôi phục kỳ thi dở dang (nếu có)
        heartbeat.start(scheduler);
        server.start();
    }
}
