package vn.ltm.exam.common.util;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Chuyển văn bản thô (rút ra từ file Word/PDF/TXT) thành danh sách câu hỏi trắc nghiệm.
 *
 * Định dạng nhận dạng được (không phân biệt hoa/thường):
 * <pre>
 *   Câu 1: Lớp nào dùng để lắng nghe kết nối TCP phía server?
 *   A. Socket
 *   B. ServerSocket
 *   C. DatagramSocket
 *   D. URLConnection
 *   Đáp án: B
 * </pre>
 *  - Đầu câu: "Câu 1:", "Câu 1.", "Câu 1)", "Question 1:", "1." hoặc "1)".
 *  - Phương án: "A.", "A)", "A:" (A–D). Có thể đánh dấu đáp án đúng bằng dấu * đầu dòng ("*B. ...").
 *  - Dòng đáp án: "Đáp án: B", "Đáp án đúng: B", "ĐA: B", "Answer: B", "Key: B".
 *  - Dòng chủ đề (tùy chọn): "Chủ đề: TCP".
 *  - Dòng mức độ (tùy chọn): "Mức độ: Dễ | Trung bình | Khó". Giống "Chủ đề": đặt trước câu đầu tiên thì áp dụng
 *    cho cả file, đặt trong một câu (vd. sau dòng đáp án) thì chỉ áp dụng cho câu đó.
 *  - Câu hỏi/phương án có thể xuống dòng; các dòng tiếp theo được nối vào.
 * Câu nào thiếu đáp án, ít hơn 2 hoặc nhiều hơn 4 phương án sẽ được báo lỗi và bỏ qua.
 */
public final class QuestionTextParser {
    public static final int MAX_OPTIONS = 4;

    private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
    private static final Pattern QUESTION_START = Pattern.compile(
            "^(?:(?:câu|cau|question|q)\\s*\\.?\\s*(\\d+)\\s*[:.)\\-–]?|(\\d+)\\s*[.)])\\s*(.*)$", FLAGS);
    private static final Pattern OPTION = Pattern.compile("^(\\*)?\\s*([A-Da-d])\\s*[.):]\\s+(.*)$", FLAGS);
    private static final Pattern OPTION_MARKED_END = Pattern.compile("^(.*?)\\s*\\(\\*\\)\\s*$");
    private static final Pattern ANSWER = Pattern.compile(
            "^(?:đáp\\s*án(?:\\s*đúng)?|dap\\s*an(?:\\s*dung)?|đ\\.?\\s*a|answer|key)\\s*[:.\\-–]?\\s*\\(?([A-Da-d])\\)?\\b.*$", FLAGS);
    private static final Pattern TOPIC = Pattern.compile("^(?:chủ\\s*đề|chu\\s*de|topic)\\s*[:\\-–]\\s*(.+)$", FLAGS);
    private static final Pattern LEVEL = Pattern.compile(
            "^(?:mức\\s*độ|muc\\s*do|độ\\s*khó|do\\s*kho|level)\\s*[:\\-–]\\s*(.+)$", FLAGS);

    /** Một câu hỏi đã nhận dạng. */
    public record Parsed(int number, int line, String content, String topic, List<String> options, int correctIndex,
                         int level) { }

    public record Error(int line, String message) { }

    public record Result(List<Parsed> questions, List<Error> errors) {
        /** CSV đúng định dạng nhập của server: content,topic,A,B,C,D,correct,level */
        public String toCsv() {
            StringBuilder sb = new StringBuilder("content,topic,A,B,C,D,correct,level\r\n");
            for (Parsed q : questions) {
                List<String> cells = new ArrayList<>();
                cells.add(q.content());
                cells.add(q.topic() == null ? "" : q.topic());
                for (int i = 0; i < MAX_OPTIONS; i++) cells.add(i < q.options().size() ? q.options().get(i) : "");
                cells.add(String.valueOf((char) ('A' + q.correctIndex())));
                cells.add(String.valueOf(q.level()));
                sb.append(Csv.toLine(cells)).append("\r\n");
            }
            return sb.toString();
        }
    }

    private QuestionTextParser() { }

    public static Result parse(String text, String defaultTopic) {
        List<Parsed> out = new ArrayList<>();
        List<Error> errors = new ArrayList<>();
        if (text == null || text.isBlank()) return new Result(out, errors);

        String[] lines = Normalizer.normalize(text.replace("\r\n", "\n").replace('\r', '\n'), Normalizer.Form.NFC)
                .replace(' ', ' ').split("\n", -1);
        Builder cur = null;
        int defaultLevel = Levels.MEDIUM;
        int seq = 0;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            int lineNo = i + 1;
            if (line.isEmpty()) continue;

            Matcher qs = QUESTION_START.matcher(line);
            boolean looksLikeOption = OPTION.matcher(line).matches();
            if (!looksLikeOption && qs.matches()) {
                finish(cur, out, errors);
                String num = qs.group(1) != null ? qs.group(1) : qs.group(2);
                seq++;
                cur = new Builder(num == null ? seq : Integer.parseInt(num), lineNo, defaultTopic);
                cur.level = defaultLevel;
                cur.content.append(qs.group(3).trim());
                continue;
            }
            if (cur == null) {
                // Trước câu đầu tiên: "Chủ đề: X" đặt chủ đề mặc định cho cả file; chữ khác (tiêu đề đề thi...) bị bỏ qua
                Matcher head = TOPIC.matcher(line);
                if (head.matches()) defaultTopic = head.group(1).trim();
                Matcher lv = LEVEL.matcher(line);
                if (lv.matches()) {
                    Integer v = Levels.parse(lv.group(1));
                    if (v == null) errors.add(new Error(lineNo, "Mức độ không hợp lệ (Dễ, Trung bình, Khó)"));
                    else defaultLevel = v;
                }
                continue;
            }

            Matcher ans = ANSWER.matcher(line);
            if (ans.matches()) {
                cur.correct = Character.toUpperCase(ans.group(1).charAt(0)) - 'A';
                continue;
            }
            Matcher topic = TOPIC.matcher(line);
            if (topic.matches()) {
                cur.topic = topic.group(1).trim();
                continue;
            }
            Matcher level = LEVEL.matcher(line);
            if (level.matches()) {
                Integer v = Levels.parse(level.group(1));
                if (v == null) cur.problem = "Mức độ không hợp lệ (Dễ, Trung bình, Khó)";
                else cur.level = v;
                continue;
            }
            Matcher opt = OPTION.matcher(line);
            if (opt.matches()) {
                int idx = Character.toUpperCase(opt.group(2).charAt(0)) - 'A';
                String body = opt.group(3).trim();
                boolean marked = opt.group(1) != null;
                Matcher end = OPTION_MARKED_END.matcher(body);
                if (end.matches()) {
                    body = end.group(1).trim();
                    marked = true;
                }
                if (idx != cur.options.size()) {
                    cur.problem = "Phương án " + (char) ('A' + idx) + " không đúng thứ tự (đang chờ "
                            + (char) ('A' + cur.options.size()) + ")";
                }
                cur.options.add(new StringBuilder(body));
                if (marked) cur.correct = cur.options.size() - 1;
                continue;
            }
            // dòng nối tiếp: vào phương án cuối nếu đã có phương án, ngược lại vào nội dung câu hỏi
            StringBuilder target = cur.options.isEmpty() ? cur.content : cur.options.get(cur.options.size() - 1);
            if (target.length() > 0) target.append(' ');
            target.append(line);
        }
        finish(cur, out, errors);
        if (out.isEmpty() && errors.isEmpty()) {
            errors.add(new Error(1, "Không nhận dạng được câu hỏi nào. Mỗi câu cần bắt đầu bằng \"Câu 1:\" và có các dòng A. B. C. D. cùng \"Đáp án: X\""));
        }
        return new Result(out, errors);
    }

    private static void finish(Builder b, List<Parsed> out, List<Error> errors) {
        if (b == null) return;
        String where = "Câu " + b.number;
        String content = b.content.toString().trim();
        List<String> opts = new ArrayList<>();
        for (StringBuilder o : b.options) opts.add(o.toString().trim());
        if (content.isEmpty()) errors.add(new Error(b.line, where + ": thiếu nội dung câu hỏi"));
        else if (b.problem != null) errors.add(new Error(b.line, where + ": " + b.problem));
        else if (opts.size() < 2) errors.add(new Error(b.line, where + ": cần ít nhất 2 phương án (A, B)"));
        else if (opts.size() > MAX_OPTIONS) errors.add(new Error(b.line, where + ": tối đa " + MAX_OPTIONS + " phương án khi nhập từ file"));
        else if (opts.stream().anyMatch(String::isEmpty)) errors.add(new Error(b.line, where + ": có phương án trống"));
        else if (b.correct < 0) errors.add(new Error(b.line, where + ": thiếu dòng \"Đáp án: X\" (hoặc dấu * trước đáp án đúng)"));
        else if (b.correct >= opts.size()) errors.add(new Error(b.line, where + ": đáp án " + (char) ('A' + b.correct) + " không có trong các phương án"));
        else out.add(new Parsed(b.number, b.line, content, b.topic, opts, b.correct, b.level));
    }

    private static final class Builder {
        final int number;
        final int line;
        final StringBuilder content = new StringBuilder();
        final List<StringBuilder> options = new ArrayList<>();
        String topic;
        int correct = -1;
        int level;
        String problem;

        Builder(int number, int line, String topic) {
            this.number = number;
            this.line = line;
            this.topic = topic;
        }
    }
}
