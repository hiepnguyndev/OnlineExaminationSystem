package vn.ltm.exam.server.room;

import vn.ltm.exam.server.dao.AssignmentDao;
import vn.ltm.exam.server.dao.AttemptDao;
import vn.ltm.exam.server.dao.ExamDao;
import vn.ltm.exam.server.dao.Rows.ExamRow;
import vn.ltm.exam.server.log.EventLogger;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;

/**
 * Quản lý các ExamRoom đang nạp trong bộ nhớ (examId -> ExamRoom).
 * computeIfAbsent đảm bảo mỗi kỳ thi chỉ có ĐÚNG MỘT đối tượng ExamRoom dù nhiều luồng cùng nạp.
 */
public class ExamRoomManager {
    private final ConcurrentHashMap<Long, ExamRoom> rooms = new ConcurrentHashMap<>();
    private final ExamDao examDao;
    private final AttemptDao attemptDao;
    private final AssignmentDao assignmentDao;
    private final EventLogger logger;
    private final ScheduledExecutorService scheduler;

    public ExamRoomManager(ExamDao examDao, AttemptDao attemptDao, AssignmentDao assignmentDao, EventLogger logger,
                           ScheduledExecutorService scheduler) {
        this.examDao = examDao;
        this.attemptDao = attemptDao;
        this.assignmentDao = assignmentDao;
        this.logger = logger;
        this.scheduler = scheduler;
    }

    public Optional<ExamRoom> getOrLoad(long examId) {
        ExamRoom room = rooms.get(examId);
        if (room != null) return Optional.of(room);
        return examDao.findById(examId).map(this::load);
    }

    public Optional<ExamRoom> findByRoomCode(String roomCode) {
        return examDao.findByRoomCode(roomCode).map(row -> {
            ExamRoom room = rooms.get(row.id());
            return room != null ? room : load(row);
        });
    }

    public ExamRoom getIfLoaded(long examId) {
        return rooms.get(examId);
    }

    private ExamRoom load(ExamRow row) {
        ExamRoom room = rooms.computeIfAbsent(row.id(),
                id -> new ExamRoom(row, examDao, attemptDao, assignmentDao, logger, scheduler));
        room.ensureTimers(); // phòng RUNNING nạp lại -> hẹn giờ kết thúc (hết giờ rồi thì kết thúc ngay)
        return room;
    }
}
