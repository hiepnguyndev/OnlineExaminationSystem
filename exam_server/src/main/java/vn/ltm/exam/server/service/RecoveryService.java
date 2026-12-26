package vn.ltm.exam.server.service;

import vn.ltm.exam.common.model.Enums.ExamStatus;
import vn.ltm.exam.server.dao.AttemptDao;
import vn.ltm.exam.server.dao.ExamDao;
import vn.ltm.exam.server.dao.Rows.ExamRow;
import vn.ltm.exam.server.log.EventLogger;
import vn.ltm.exam.server.room.ExamRoom;
import vn.ltm.exam.server.room.ExamRoomManager;

/**
 * Khôi phục khi server khởi động lại (bị tắt / mất điện giữa giờ thi).
 *
 * Mọi trạng thái quan trọng đã được ghi CSDL ngay khi phát sinh (trạng thái kỳ thi, endsAt, thứ tự đề
 * riêng từng thí sinh, từng đáp án), nên chỉ cần nạp lại các kỳ thi OPEN/RUNNING:
 *  - RUNNING còn giờ  -> dựng lại phòng + hẹn giờ kết thúc theo endsAt cũ; thí sinh tự kết nối lại
 *                        và nhận đúng đề, đáp án, thời gian còn lại.
 *  - RUNNING đã quá endsAt trong lúc server tắt -> kết thúc ngay và tự nộp mọi bài từ CSDL.
 *  - OPEN -> dựng lại phòng chờ.
 */
public class RecoveryService {
    private final ExamDao examDao;
    private final AttemptDao attemptDao;
    private final ExamRoomManager rooms;
    private final EventLogger logger;

    public RecoveryService(ExamDao examDao, AttemptDao attemptDao, ExamRoomManager rooms, EventLogger logger) {
        this.examDao = examDao;
        this.attemptDao = attemptDao;
        this.rooms = rooms;
        this.logger = logger;
    }

    public void recover() {
        recoverStuck();
        long now = System.currentTimeMillis();
        for (ExamRow row : examDao.findAll()) {
            if (row.status() != ExamStatus.RUNNING && row.status() != ExamStatus.OPEN) continue;
            ExamRoom room = rooms.getOrLoad(row.id()).orElseThrow(); // nạp phòng + hẹn giờ (ensureTimers)
            String detail = row.status() == ExamStatus.OPEN ? "phòng chờ " + row.roomCode()
                    : row.endsAt() != null && row.endsAt() <= now
                        ? "đã quá giờ khi server tắt -> kết thúc và tự nộp"
                        : "đang thi, còn " + (row.endsAt() - now) / 1000 + " giây";
            logger.log(room.examId(), EventLogger.Actor.SYSTEM, null, "SERVER_RECOVERY", detail, null);
        }
    }

    /** Phòng ghi là ENDED nhưng còn bài dở (dữ liệu do bản cũ để lại khi CSDL lỗi lúc tự nộp): chấm bù. */
    private void recoverStuck() {
        for (long examId : attemptDao.endedExamsWithStuckAttempts()) {
            rooms.getOrLoad(examId).ifPresent(r -> r.regradeStuck(EventLogger.Actor.SYSTEM, null));
        }
    }
}
