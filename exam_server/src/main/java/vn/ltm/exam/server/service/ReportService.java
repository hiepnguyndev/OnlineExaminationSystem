package vn.ltm.exam.server.service;

import com.google.gson.reflect.TypeToken;
import vn.ltm.exam.common.dto.Dtos.ExamStats;
import vn.ltm.exam.common.dto.Dtos.ExportFile;
import vn.ltm.exam.common.dto.Dtos.QuestionStat;
import vn.ltm.exam.common.dto.Dtos.ResultRow;
import vn.ltm.exam.common.protocol.JsonCodec;
import vn.ltm.exam.server.dao.AttemptDao;
import vn.ltm.exam.server.dao.ExamDao;
import vn.ltm.exam.server.dao.Rows.AttemptWithStudent;
import vn.ltm.exam.server.dao.Rows.ExamRow;
import vn.ltm.exam.server.dao.Rows.OptionItem;
import vn.ltm.exam.server.dao.Rows.QuestionItem;

import java.lang.reflect.Type;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** Báo cáo sau khi thi: bảng điểm Excel, phổ điểm, độ khó và độ phân biệt của từng câu. */
public class ReportService {
    private static final Type ORDER = new TypeToken<List<Long>>() { }.getType();
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss")
            .withZone(ZoneId.of("Asia/Ho_Chi_Minh"));
    /** Ít bài hơn mức này thì độ phân biệt không có ý nghĩa thống kê. */
    private static final int MIN_FOR_DISCRIMINATION = 10;

    private final ExamDao exams;
    private final AttemptDao attempts;

    public ReportService(ExamDao exams, AttemptDao attempts) {
        this.exams = exams;
        this.attempts = attempts;
    }

    public ExportFile excel(ExamRow exam) {
        List<List<Object>> rows = new ArrayList<>();
        rows.add(List.of("STT", "Mã SV", "Họ tên", "Lớp", "Trạng thái", "Số câu đúng", "Tổng số câu", "Điểm", "Nộp lúc", "Ghi chú"));
        int no = 0;
        for (ResultRow r : attempts.results(exam.id())) {
            String note = r.suspendedReason() != null ? "Đình chỉ: " + r.suspendedReason()
                    : r.extraMinutes() > 0 ? "Cộng thêm " + r.extraMinutes() + " phút" : "";
            rows.add(Arrays.asList(++no, r.studentCode(), r.fullName(), r.className(), switch (r.attemptStatus()) {
                case WAITING -> "Vắng thi";
                case IN_PROGRESS -> "Đang làm";
                case SUBMITTED -> "Đã nộp";
                case AUTO_SUBMITTED -> r.suspendedReason() != null ? "Đình chỉ" : "Tự động nộp";
            }, r.correctCount(), r.totalQuestions(), r.score(),
                    r.submittedAt() == null ? null : TIME.format(Instant.ofEpochMilli(r.submittedAt())), note));
        }
        byte[] xlsx = XlsxWriter.write("Bảng điểm", rows, new int[]{6, 16, 28, 16, 16, 12, 12, 8, 20, 36});
        return new ExportFile("BangDiem_" + exam.roomCode() + ".xlsx", Base64.getEncoder().encodeToString(xlsx));
    }

    public ExamStats stats(ExamRow exam) {
        Map<Long, Map<Long, Long>> answers = attempts.loadAllAnswers(exam.id());
        List<AttemptWithStudent> done = attempts.findAllWithStudents(exam.id()).stream()
                .filter(a -> a.score() != null && a.attempt().questionOrderJson() != null)
                .sorted(Comparator.comparing(AttemptWithStudent::score).reversed()).toList();
        int n = done.size();
        Integer[] histogram = new Integer[10];
        Arrays.fill(histogram, 0);
        double sum = 0;
        for (AttemptWithStudent a : done) {
            histogram[Math.min(9, (int) Math.floor(a.score()))]++;
            sum += a.score();
        }
        double median = n == 0 ? 0 : (done.get((n - 1) / 2).score() + done.get(n / 2).score()) / 2;

        List<List<Long>> papers = done.stream()
                .map(a -> JsonCodec.gson().<List<Long>>fromJson(a.attempt().questionOrderJson(), ORDER)).toList();
        int group = Math.max(1, (int) Math.round(n * 0.27));       // nhóm 27% cao nhất và thấp nhất (cách tính chuẩn)
        List<QuestionStat> list = new ArrayList<>();
        for (QuestionItem q : exams.loadQuestions(exam.id())) {
            long right = q.options().stream().filter(OptionItem::correct).mapToLong(OptionItem::id).findFirst().orElse(-1);
            int used = 0, correct = 0, blank = 0, topUsed = 0, topRight = 0, lowUsed = 0, lowRight = 0;
            for (int i = 0; i < n; i++) {
                if (!papers.get(i).contains(q.id())) continue;
                Long chosen = answers.getOrDefault(done.get(i).attempt().id(), Map.of()).get(q.id());
                boolean ok = chosen != null && chosen == right;
                used++;
                if (chosen == null) blank++;
                if (ok) correct++;
                if (i < group) { topUsed++; if (ok) topRight++; }
                if (i >= n - group) { lowUsed++; if (ok) lowRight++; }
            }
            if (used == 0) continue;
            Double d = n < MIN_FOR_DISCRIMINATION || topUsed == 0 || lowUsed == 0 ? null
                    : round((double) topRight / topUsed - (double) lowRight / lowUsed);
            list.add(new QuestionStat(q.id(), q.content(), q.level(), used, correct, blank, round((double) correct / used), d));
        }
        list.sort(Comparator.comparingDouble(QuestionStat::correctRate));
        return new ExamStats(exam.id(), exam.name(), n, n == 0 ? 0 : round(sum / n), round(median),
                n == 0 ? 0 : done.get(0).score(), n == 0 ? 0 : done.get(n - 1).score(), List.of(histogram), list);
    }

    private static double round(double v) {
        return Math.round(v * 100) / 100.0;
    }
}
