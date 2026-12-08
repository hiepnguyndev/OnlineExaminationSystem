package vn.ltm.exam.common.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class LevelsTest {
    @Test
    void parsesNamesAndNumbers() {
        assertEquals(1, Levels.parse(" Dễ "));
        assertEquals(2, Levels.parse(""));
        assertEquals(2, Levels.parse("Trung  bình"));
        assertEquals(3, Levels.parse("KHÓ"));
        assertEquals(3, Levels.parse("3"));
        assertNull(Levels.parse("rất khó"));
    }

    @Test
    void splitsEvenly() {
        assertArrayEquals(new int[]{4, 4, 4}, Levels.splitEvenly(12));
        assertArrayEquals(new int[]{3, 4, 3}, Levels.splitEvenly(10));
        assertArrayEquals(new int[]{4, 4, 3}, Levels.splitEvenly(11));
    }

    @Test
    void textFileLevelAppliesToFileOrSingleQuestion() {
        var r = QuestionTextParser.parse("""
                Mức độ: Khó
                Câu 1: a?
                A. x
                B. y
                Đáp án: A
                Câu 2: b?
                A. x
                B. y
                Đáp án: B
                Mức độ: Dễ
                """, null);
        assertEquals(3, r.questions().get(0).level());
        assertEquals(1, r.questions().get(1).level());
    }
}
