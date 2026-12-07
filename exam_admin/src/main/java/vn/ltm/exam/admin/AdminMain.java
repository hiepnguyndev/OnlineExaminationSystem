package vn.ltm.exam.admin;

import vn.ltm.exam.admin.csv.CsvFiles;
import vn.ltm.exam.admin.service.AdminService;
import vn.ltm.exam.common.dto.Dtos.CsvImportResult;
import vn.ltm.exam.common.dto.Dtos.ImportError;
import vn.ltm.exam.common.dto.Dtos.OptionAdminDto;
import vn.ltm.exam.common.dto.Dtos.QuestionAdminDto;
import vn.ltm.exam.common.dto.Dtos.QuestionListResult;
import vn.ltm.exam.common.dto.Dtos.QuestionSaved;
import vn.ltm.exam.common.net.ConnectionConfig;
import vn.ltm.exam.common.dto.Dtos.ErrorData;
import vn.ltm.exam.common.dto.Dtos.ExamDto;
import vn.ltm.exam.common.dto.Dtos.ExamListResult;
import vn.ltm.exam.common.dto.Dtos.ExamUpdated;
import vn.ltm.exam.common.dto.Dtos.LoginOk;
import vn.ltm.exam.common.dto.Dtos.MonitorSnapshot;
import vn.ltm.exam.common.dto.Dtos.MonitorUpdate;
import vn.ltm.exam.common.dto.Dtos.StudentProgress;
import vn.ltm.exam.common.dto.Dtos.ResultRow;
import vn.ltm.exam.common.dto.Dtos.Results;
import vn.ltm.exam.common.protocol.Message;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

import static vn.ltm.exam.common.util.Console.OUT;
import static vn.ltm.exam.common.util.Console.reader;

/**
 * Công cụ giám thị dạng dòng lệnh (GĐ 2-4).
 * Chạy: java ... AdminMain [host=localhost] [port=5555] [--tls client_truststore.p12 matkhau]
 */
public class AdminMain {
    private static final String HELP = """
            Lệnh:
              login <user> <mật khẩu>   vd: login admin admin123
              exams                     danh sách kỳ thi
              open <examId>             mở phòng cho thí sinh vào chờ
              start <examId>            bắt đầu thi (phát đề)
              extend <examId> <phút>    gia hạn
              end <examId>              kết thúc sớm (tự nộp mọi bài)
              results <examId>          bảng điểm
              monitor <examId>          theo dõi thời gian thực (online/offline, tiến độ, mất tiêu điểm)
              create <phòng> <phút> <số câu> <xáo 1/0> <vào muộn 1/0> <tên kỳ thi...>
                                        vd: create P102 15 5 1 0 Kiểm tra 15 phút
              questions [từ khóa]       xem ngân hàng câu hỏi
              delq <questionId>         xóa câu hỏi
              import <file.csv>         nhập câu hỏi (content,topic,A,B,C,D,correct)
              export <examId> <file.csv> xuất bảng điểm ra CSV
              help | quit""";
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());

    private final AdminService service = new AdminService();
    /** File đích khi người dùng gõ export: ghi file lúc nhận được RESULTS. */
    private volatile Path pendingExport;

    public static void main(String[] args) throws IOException {
        new AdminMain().run(ConnectionConfig.load(args, vn.ltm.exam.common.model.Enums.Role.ADMIN));
    }

    private void run(ConnectionConfig cfg) throws IOException {
        String target = cfg.host() + ":" + cfg.port();
        try {
            service.connect(cfg, this::onMessage, reason -> OUT.println("✗ " + reason + ". Nhấn Enter để thoát."));
        } catch (IOException e) {
            OUT.println("Không kết nối được tới " + target + " – " + e.getMessage());
            return;
        }
        OUT.println("Đã kết nối " + target + (cfg.tls() ? " (TLS)" : "") + ". Gõ 'help' để xem lệnh.");
        BufferedReader in = reader();
        String line;
        while (service.isConnected() && (line = in.readLine()) != null) {
            String[] p = line.trim().split("\\s+");
            if (p[0].isEmpty()) continue;
            try {
                switch (p[0].toLowerCase()) {
                    case "login" -> { need(p, 3); service.login(p[1], p[2]); }
                    case "exams" -> service.listExams();
                    case "open"  -> { need(p, 2); service.openExam(Long.parseLong(p[1])); }
                    case "start" -> { need(p, 2); service.startExam(Long.parseLong(p[1])); }
                    case "end"   -> { need(p, 2); service.endExam(Long.parseLong(p[1])); }
                    case "results" -> { need(p, 2); service.results(Long.parseLong(p[1])); }
                    case "monitor" -> { need(p, 2); service.monitor(Long.parseLong(p[1])); }
                    case "questions" -> service.listQuestions(p.length > 1 ? line.trim().substring(p[0].length()).trim() : null, null);
                    case "delq" -> { need(p, 2); service.deleteQuestion(Long.parseLong(p[1])); }
                    case "import" -> { need(p, 2); service.importCsv(CsvFiles.readText(Path.of(p[1]))); }
                    case "export" -> {
                        need(p, 3);
                        pendingExport = Path.of(p[2]);
                        service.results(Long.parseLong(p[1]));
                    }
                    case "extend" -> { need(p, 3); service.extendExam(Long.parseLong(p[1]), Integer.parseInt(p[2])); }
                    case "create" -> {
                        need(p, 7);
                        String name = String.join(" ", java.util.Arrays.copyOfRange(p, 6, p.length));
                        service.createExam(name, p[1], Integer.parseInt(p[2]), Integer.parseInt(p[3]),
                                p[4].equals("1"), p[5].equals("1"));
                    }
                    case "help"  -> OUT.println(HELP);
                    case "quit", "exit" -> { service.close(); return; }
                    default -> OUT.println("Lệnh không hợp lệ. Gõ 'help'.");
                }
            } catch (NumberFormatException e) {
                OUT.println("! Tham số phải là số");
            } catch (IllegalArgumentException | IOException e) {
                OUT.println("! " + e.getMessage());
            }
        }
        service.close();
    }

    /** Phản hồi từ server (luồng mạng). */
    private void onMessage(Message msg) {
        switch (msg.getType()) {
            case LOGIN_OK -> OUT.println("✓ Xin chào " + msg.dataAs(LoginOk.class).fullName());
            case EXAM_LIST_RESULT -> {
                ExamListResult r = msg.dataAs(ExamListResult.class);
                OUT.printf("%-4s %-8s %-9s %-6s %-5s %s%n", "ID", "Phòng", "Trạng thái", "Phút", "Câu", "Tên");
                for (ExamDto e : r.items()) {
                    OUT.printf("%-4d %-8s %-9s %-6d %-5d %s%n", e.examId(), e.roomCode(), e.status(),
                            e.durationMinutes(), e.questionCount(), e.name());
                }
            }
            case EXAM_UPDATED -> {
                ExamUpdated u = msg.dataAs(ExamUpdated.class);
                OUT.println("✓ Kỳ thi " + u.examId() + ": " + u.status()
                        + (u.endsAt() != null ? ", kết thúc lúc " + TIME.format(Instant.ofEpochMilli(u.endsAt())) : ""));
            }
            case RESULTS -> {
                Results r = msg.dataAs(Results.class);
                Path target = pendingExport;
                if (target != null) {
                    pendingExport = null;
                    try {
                        int n = CsvFiles.exportResults(r, target);
                        OUT.println("✓ Đã xuất " + n + " dòng ra " + target.toAbsolutePath());
                    } catch (IOException e) {
                        OUT.println("✗ Không ghi được file: " + e.getMessage());
                    }
                    return;
                }
                OUT.println("Bảng điểm: " + r.examName() + " (" + r.rows().size() + " thí sinh)");
                OUT.printf("%-7s %-18s %-15s %-6s %-6s %s%n", "Mã SV", "Họ tên", "Trạng thái", "Đúng", "Điểm", "Nộp lúc");
                for (ResultRow row : r.rows()) {
                    OUT.printf("%-7s %-18s %-15s %-6s %-6s %s%n", row.studentCode(), row.fullName(), row.attemptStatus(),
                            row.correctCount() == null ? "-" : row.correctCount() + "/" + row.totalQuestions(),
                            row.score() == null ? "-" : String.format("%.2f", row.score()),
                            row.submittedAt() == null ? "-" : TIME.format(Instant.ofEpochMilli(row.submittedAt())));
                }
            }
            case QUESTION_LIST_RESULT -> {
                QuestionListResult r = msg.dataAs(QuestionListResult.class);
                OUT.println("Ngân hàng câu hỏi: " + r.total() + " câu" + (r.items().size() < r.total() ? " (hiện " + r.items().size() + ")" : ""));
                for (QuestionAdminDto q : r.items()) {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < q.options().size(); i++) {
                        OptionAdminDto o = q.options().get(i);
                        sb.append(o.correct() ? " *" : "  ").append((char) ('A' + i)).append(". ").append(o.content());
                    }
                    OUT.printf("#%-4d [%s] %s%n      %s%n", q.questionId(), q.topic() == null ? "-" : q.topic(), q.content(), sb);
                }
            }
            case QUESTION_SAVED -> {
                QuestionSaved q = msg.dataAs(QuestionSaved.class);
                OUT.println("✓ Câu hỏi #" + q.questionId() + ": " + q.action());
            }
            case QUESTION_IMPORT_RESULT -> {
                CsvImportResult r = msg.dataAs(CsvImportResult.class);
                OUT.println("✓ Đã nhập " + r.imported() + " câu" + (r.errors().isEmpty() ? "" : ", " + r.errors().size() + " dòng lỗi:"));
                for (ImportError e : r.errors()) OUT.println("   dòng " + e.line() + ": " + e.message());
            }
            case MONITOR_SNAPSHOT -> {
                MonitorSnapshot m = msg.dataAs(MonitorSnapshot.class);
                OUT.println("=== Theo dõi kỳ thi " + m.examId() + ": " + m.status()
                        + (m.endsAt() != null ? ", kết thúc " + TIME.format(Instant.ofEpochMilli(m.endsAt())) : "")
                        + " – " + m.students().size() + " thí sinh");
                OUT.printf("%-7s %-18s %-8s %-15s %-7s %-6s %-9s %s%n",
                        "Mã SV", "Họ tên", "Mạng", "Trạng thái", "Đã làm", "Đ.dấu", "Mất T.Đ", "Điểm");
                for (StudentProgress sp : m.students()) OUT.println(progressLine(sp));
            }
            case MONITOR_UPDATE -> OUT.println("  ↻ " + progressLine(msg.dataAs(MonitorUpdate.class).student()));
            case ERROR -> {
                ErrorData e = msg.dataAs(ErrorData.class);
                OUT.println("✗ [" + e.code() + "] " + e.message());
            }
            default -> { }
        }
    }

    private static String progressLine(StudentProgress sp) {
        return String.format("%-7s %-18s %-8s %-15s %-7s %-6d %-9d %s", sp.studentCode(), sp.fullName(),
                sp.online() ? "online" : "OFFLINE", sp.attemptStatus(), sp.answered() + "/" + sp.total(),
                sp.flagged(), sp.focusLost(), sp.score() == null ? "-" : String.format("%.2f", sp.score()));
    }

    private static void need(String[] p, int n) {
        if (p.length < n) throw new IllegalArgumentException("Thiếu tham số. Gõ 'help'.");
    }
}
