package vn.ltm.exam.server.room;

import org.junit.jupiter.api.Test;
import vn.ltm.exam.common.model.Enums.AttemptStatus;
import vn.ltm.exam.common.model.Enums.ExamStatus;
import vn.ltm.exam.server.dao.AttemptDao;
import vn.ltm.exam.server.dao.EventLogDao;
import vn.ltm.exam.server.dao.ExamDao;
import vn.ltm.exam.server.dao.Rows.AttemptRow;
import vn.ltm.exam.server.dao.Rows.AttemptWithStudent;
import vn.ltm.exam.server.dao.Rows.ExamRow;
import vn.ltm.exam.server.dao.Rows.QuestionItem;
import vn.ltm.exam.server.log.EventLogger;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Bộ hẹn giờ có thể chạy SỚM (đồng hồ hệ thống bị chỉnh lùi): bản cũ bỏ qua lần đó rồi không hẹn lại, phòng thi treo mãi. */
class ExamRoomTimerTest {
    private static class FakeExams extends ExamDao {
        volatile boolean ended;
        FakeExams() { super(null); }
        @Override public List<QuestionItem> loadQuestions(long id) { return List.of(); }
        @Override public boolean markEnded(long id, long at) { ended = true; return true; }
    }

    private static class FakeAttempts extends AttemptDao {
        volatile AttemptStatus status = AttemptStatus.IN_PROGRESS;
        FakeAttempts() { super(null); }
        @Override public List<AttemptWithStudent> findAllWithStudents(long id) {
            return List.of(new AttemptWithStudent(new AttemptRow(7, 1, 1, status, "[]", "{}", 0, null), "SV001", "A", null));
        }
        @Override public Map<Long, Long> loadAnswers(long id) { return Map.of(); }
        @Override public Set<Long> loadFlags(long id) { return Set.of(); }
        @Override public int countEvents(long id, String student, String type) { return 0; }
        @Override public Set<Long> submitAll(List<Submission> list, AttemptStatus s, long at) { status = s; return Set.of(7L); }
    }

    @Test
    void roomEndsEvenWhenTheTimerFiresEarly() throws Exception {
        ScheduledThreadPoolExecutor early = new ScheduledThreadPoolExecutor(2) {
            @Override public ScheduledFuture<?> schedule(Runnable r, long delay, TimeUnit unit) {
                return super.schedule(r, Math.max(0, unit.toMillis(delay) - 50), TimeUnit.MILLISECONDS);
            }
        };
        EventLogger logger = new EventLogger(new EventLogDao(null) {
            @Override public void insert(Long exam, String type, String id, String event, String detail, String ip, long at) { }
        });
        try {
            long now = System.currentTimeMillis();
            FakeExams exams = new FakeExams();
            FakeAttempts attempts = new FakeAttempts();
            ExamRoom room = new ExamRoom(new ExamRow(1, "Phòng", "P1", 1, 1, true, true, true, ExamStatus.RUNNING,
                    now - 59_000, now + 1_000, null, null, false, null, null, null, true, false), exams, attempts, null, logger, early);
            room.ensureTimers();
            for (int i = 0; i < 60 && !exams.ended; i++) Thread.sleep(50);
            assertEquals(ExamStatus.ENDED, room.status());
            assertEquals(AttemptStatus.AUTO_SUBMITTED, attempts.status);
        } finally {
            early.shutdownNow();
        }
    }
}
