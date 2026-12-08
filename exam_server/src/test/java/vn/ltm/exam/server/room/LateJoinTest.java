package vn.ltm.exam.server.room;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LateJoinTest {
    private static final long START = 1_000_000L;
    private static final long LIMIT = 15 * 60_000L;

    @Test
    void allowedUpToFifteenMinutes() {
        assertTrue(ExamRoom.canJoinLate(true, START, START));
        assertTrue(ExamRoom.canJoinLate(true, START, START + LIMIT));
        assertFalse(ExamRoom.canJoinLate(true, START, START + LIMIT + 1));
    }

    @Test
    void deniedWhenRoomDisallowsLateJoin() {
        assertFalse(ExamRoom.canJoinLate(false, START, START + 1));
    }
}
