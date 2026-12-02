package vn.ltm.exam.server.room;

import vn.ltm.exam.server.dao.Rows.OptionItem;
import vn.ltm.exam.server.dao.Rows.QuestionItem;

import java.util.Collection;
import java.util.Map;

/**
 * Chấm điểm thang 10: điểm = số câu đúng * 10 / tổng số câu, làm tròn 2 chữ số.
 * Hàm thuần (không trạng thái, không I/O) -> an toàn khi nhiều luồng gọi, dễ kiểm thử.
 */
public class GradingService {

    public record Grade(int correctCount, int totalQuestions, double score) { }

    /**
     * @param questions câu hỏi của đề (kèm đáp án đúng)
     * @param answers   questionId -> optionId thí sinh đã chọn
     */
    public Grade grade(Collection<QuestionItem> questions, Map<Long, Long> answers) {
        int correct = 0;
        for (QuestionItem q : questions) {
            Long chosen = answers.get(q.id());
            if (chosen == null) continue;
            for (OptionItem o : q.options()) {
                if (o.id() == chosen && o.correct()) {
                    correct++;
                    break;
                }
            }
        }
        int total = questions.size();
        double score = total == 0 ? 0 : Math.round(correct * 1000.0 / total) / 100.0;
        return new Grade(correct, total, score);
    }
}
