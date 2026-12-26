package vn.ltm.exam.server.room;

import vn.ltm.exam.server.dao.Rows.OptionItem;
import vn.ltm.exam.server.dao.Rows.QuestionItem;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Sinh thứ tự câu hỏi / phương án RIÊNG cho từng thí sinh.
 *
 * Vì sao xáo mà server vẫn chấm đúng: thứ tự chỉ là danh sách ID. Thí sinh gửi lên optionId
 * (không phải chữ A/B/C/D), nên dù phương án đúng hiện ở vị trí nào thì server vẫn so được
 * optionId đó với cờ is_correct trong CSDL.
 *
 * Kết quả được lưu vào attempts.question_order / option_order để vào lại thấy đúng thứ tự cũ.
 */
public class PaperGenerator {

    public record Orders(List<Long> questionOrder, Map<Long, List<Long>> optionOrder) { }

    /** Kho câu có đủ để rút một đề không. */
    public boolean canPick(java.util.Collection<QuestionItem> pool, int count, int[] perLevel) {
        if (perLevel == null) return pool.size() >= count;
        for (int lv = 1; lv <= perLevel.length; lv++) {
            int level = lv;
            if (pool.stream().filter(q -> q.level() == level).count() < perLevel[lv - 1]) return false;
        }
        return true;
    }

    /** Rút ngẫu nhiên một đề từ kho câu của phòng, giữ đúng số câu từng mức độ và thứ tự gốc của kho. */
    public List<QuestionItem> pick(List<QuestionItem> pool, int count, int[] perLevel) {
        List<QuestionItem> shuffled = new ArrayList<>(pool);
        Collections.shuffle(shuffled, ThreadLocalRandom.current());
        int[] left = perLevel == null ? null : perLevel.clone();
        java.util.Set<Long> chosen = new java.util.HashSet<>();
        for (QuestionItem q : shuffled) {
            if (left == null ? chosen.size() < count : left[q.level() - 1]-- > 0) chosen.add(q.id());
        }
        return pool.stream().filter(q -> chosen.contains(q.id())).toList();
    }

    /** Dùng ThreadLocalRandom: an toàn và không tranh chấp khi nhiều luồng cùng sinh đề. */
    public Orders generate(List<QuestionItem> questions, boolean shuffleQuestions, boolean shuffleOptions) {
        return generate(questions, shuffleQuestions, shuffleOptions, ThreadLocalRandom.current());
    }

    /** Bản nhận Random để kiểm thử có thể truyền seed cố định. */
    public Orders generate(List<QuestionItem> questions, boolean shuffleQuestions, boolean shuffleOptions, Random rnd) {
        List<Long> qOrder = new ArrayList<>(questions.size());
        for (QuestionItem q : questions) qOrder.add(q.id());
        if (shuffleQuestions) Collections.shuffle(qOrder, rnd);

        Map<Long, List<Long>> oOrder = new LinkedHashMap<>();
        for (QuestionItem q : questions) {
            List<Long> opts = new ArrayList<>(q.options().size());
            for (OptionItem o : q.options()) opts.add(o.id());
            if (shuffleOptions) Collections.shuffle(opts, rnd);
            oOrder.put(q.id(), opts);
        }
        return new Orders(qOrder, oOrder);
    }
}
