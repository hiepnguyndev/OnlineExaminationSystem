package vn.ltm.exam.server.room;

import org.junit.jupiter.api.Test;
import vn.ltm.exam.server.dao.Rows.OptionItem;
import vn.ltm.exam.server.dao.Rows.QuestionItem;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Kiểm thử phần lõi của GĐ 3: xáo đề và chấm điểm (không cần mạng/CSDL). */
class GradingAndShuffleTest {

    /** 10 câu, mỗi câu 4 phương án; phương án đúng của câu i là optionId = i*10 + (i % 4). */
    private static List<QuestionItem> sampleQuestions() {
        List<QuestionItem> qs = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            List<OptionItem> opts = new ArrayList<>();
            for (int p = 0; p < 4; p++) opts.add(new OptionItem(i * 10L + p, "PA" + p, p == i % 4));
            qs.add(new QuestionItem(i, "Câu " + i, opts));
        }
        return qs;
    }

    private static long correctOption(QuestionItem q) {
        return q.options().stream().filter(OptionItem::correct).findFirst().orElseThrow().id();
    }

    @Test
    void shuffledPapersStillGradeCorrectly() {
        List<QuestionItem> qs = sampleQuestions();
        PaperGenerator gen = new PaperGenerator();
        GradingService grading = new GradingService();
        Random rnd = new Random(42);

        for (int student = 0; student < 20; student++) {
            PaperGenerator.Orders o = gen.generate(qs, true, true, rnd);
            // Thí sinh chọn đúng 7 câu đầu THEO THỨ TỰ HIỂN THỊ của mình, 3 câu cuối chọn sai
            Map<Long, Long> answers = new HashMap<>();
            for (int i = 0; i < o.questionOrder().size(); i++) {
                long qid = o.questionOrder().get(i);
                QuestionItem q = qs.get((int) qid - 1);
                long right = correctOption(q);
                long chosen = i < 7 ? right
                        : o.optionOrder().get(qid).stream().filter(id -> id != right).findFirst().orElseThrow();
                answers.put(qid, chosen);
            }
            GradingService.Grade g = grading.grade(qs, answers);
            assertEquals(7, g.correctCount());
            assertEquals(7.0, g.score());
        }
    }

    @Test
    void shuffleKeepsSameQuestionsAndOptions() {
        List<QuestionItem> qs = sampleQuestions();
        PaperGenerator.Orders o = new PaperGenerator().generate(qs, true, true, new Random(7));
        assertEquals(Set.of(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L, 10L), new HashSet<>(o.questionOrder()));
        for (QuestionItem q : qs) {
            Set<Long> expected = new HashSet<>();
            q.options().forEach(opt -> expected.add(opt.id()));
            assertEquals(expected, new HashSet<>(o.optionOrder().get(q.id())));
        }
    }

    @Test
    void noShuffleKeepsOriginalOrder() {
        List<QuestionItem> qs = sampleQuestions();
        PaperGenerator.Orders o = new PaperGenerator().generate(qs, false, false, new Random(1));
        assertEquals(List.of(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L, 10L), o.questionOrder());
        assertEquals(List.of(10L, 11L, 12L, 13L), o.optionOrder().get(1L));
    }

    @Test
    void scoreRoundingAndEmptyAnswers() {
        List<QuestionItem> three = sampleQuestions().subList(0, 3);
        GradingService grading = new GradingService();
        assertEquals(0.0, grading.grade(three, Map.of()).score());
        Map<Long, Long> oneRight = Map.of(1L, correctOption(three.get(0)));
        assertEquals(3.33, grading.grade(three, oneRight).score());   // 10/3 làm tròn 2 chữ số
        assertTrue(grading.grade(List.of(), Map.of()).score() == 0.0);
    }
}
