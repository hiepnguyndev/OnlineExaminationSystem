package vn.ltm.exam.common.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QuestionTextParserTest {
    private static final String SAMPLE = """
            Chủ đề: Mạng máy tính
            Câu 1: TCP hoạt động ở tầng nào?
            A. Tầng vật lý
            B. Tầng giao vận
            C. Tầng ứng dụng
            D. Tầng liên kết
            Đáp án: B

            Câu 2: Cổng mặc định của HTTP là?
            A. 21
            *B. 80
            C. 443
            D. 25
            """;

    @Test
    void parsesQuestionsWithAnswerLineAndStarMarker() {
        QuestionTextParser.Result r = QuestionTextParser.parse(SAMPLE, null);
        assertEquals(2, r.questions().size());
        assertTrue(r.errors().isEmpty(), r.errors().toString());
        assertEquals(1, r.questions().get(0).correctIndex());
        assertEquals(1, r.questions().get(1).correctIndex());
        assertEquals("Mạng máy tính", r.questions().get(0).topic());
        assertEquals(4, r.questions().get(0).options().size());
    }

    @Test
    void csvHasHeaderAndCorrectLetter() {
        String csv = QuestionTextParser.parse(SAMPLE, null).toCsv();
        assertTrue(csv.startsWith("content,topic,A,B,C,D,correct"));
        assertTrue(csv.contains(",B,2\r\n"));   // đáp án B, mức mặc định Trung bình
    }

    @Test
    void questionWithoutAnswerIsReportedNotImported() {
        QuestionTextParser.Result r = QuestionTextParser.parse("Câu 1: Thiếu đáp án?\nA. x\nB. y\n", null);
        assertTrue(r.questions().isEmpty());
        assertFalse(r.errors().isEmpty());
    }
}
