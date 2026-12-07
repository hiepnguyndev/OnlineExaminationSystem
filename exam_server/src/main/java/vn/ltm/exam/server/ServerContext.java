package vn.ltm.exam.server;

import vn.ltm.exam.server.dao.AssignmentDao;
import vn.ltm.exam.server.dao.AttemptDao;
import vn.ltm.exam.server.dao.ExamDao;
import vn.ltm.exam.server.dao.UserDao;
import vn.ltm.exam.server.db.Database;
import vn.ltm.exam.server.handler.MessageRouter;
import vn.ltm.exam.server.log.EventLogger;
import vn.ltm.exam.server.net.HeartbeatMonitor;
import vn.ltm.exam.server.room.ExamRoomManager;
import vn.ltm.exam.server.session.SessionManager;

import java.util.concurrent.ScheduledExecutorService;

/** Gom các thành phần dùng chung của server để truyền cho handler (thay cho framework DI). */
public record ServerContext(
        ScheduledExecutorService scheduler,
        HeartbeatMonitor heartbeat,
        ServerConfig config,
        Database db,
        UserDao users,
        ExamDao exams,
        AttemptDao attempts,
        AssignmentDao assignments,
        EventLogger logger,
        SessionManager sessions,
        ExamRoomManager rooms,
        MessageRouter router) {
}
