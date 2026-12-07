package vn.ltm.exam.server.log;

import vn.ltm.exam.common.model.Enums.Role;
import vn.ltm.exam.common.util.Console;
import vn.ltm.exam.server.dao.EventLogDao;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Ghi nhật ký sự kiện ra console + bảng event_logs.
 * Ghi CSDL trên 1 luồng riêng (single-thread executor) để:
 *  - luồng xử lý client không phải chờ I/O đĩa,
 *  - log được ghi đúng thứ tự phát sinh.
 */
public class EventLogger implements AutoCloseable {
    public enum Actor {
        ADMIN, PROCTOR, STUDENT, SYSTEM;

        public static Actor of(Role role) {
            return switch (role) {
                case ADMIN -> ADMIN;
                case PROCTOR -> PROCTOR;
                case STUDENT -> STUDENT;
            };
        }
    }

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");

    private final EventLogDao dao;
    private final ExecutorService writer = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "event-logger");
        t.setDaemon(true);
        return t;
    });

    public EventLogger(EventLogDao dao) {
        this.dao = dao;
    }

    public void log(Long examId, Actor actor, String actorId, String eventType, String detail, String ip) {
        long now = System.currentTimeMillis();
        Console.OUT.printf("[%s] %-14s %-7s %-8s exam=%s ip=%s %s%n", LocalTime.now().format(TIME),
                eventType, actor, actorId == null ? "-" : actorId, examId == null ? "-" : examId,
                ip == null ? "-" : ip, detail == null ? "" : detail);
        writer.execute(() -> {
            try {
                dao.insert(examId, actor.name(), actorId, eventType, detail, ip, now);
            } catch (RuntimeException e) {
                Console.ERR.println("[EventLogger] Không ghi được log: " + e.getMessage());
            }
        });
    }

    public void system(String eventType, String detail) {
        log(null, Actor.SYSTEM, null, eventType, detail, null);
    }

    /** Chờ ghi hết log còn trong hàng đợi trước khi tắt server. */
    @Override
    public void close() {
        writer.shutdown();
        try {
            writer.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
