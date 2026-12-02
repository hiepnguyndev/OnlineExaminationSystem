package vn.ltm.exam.client;

import vn.ltm.exam.client.service.ClientListener;
import vn.ltm.exam.client.service.ExamClientService;
import vn.ltm.exam.client.service.ExamSessionState;
import vn.ltm.exam.common.dto.Dtos.AnswerAck;
import vn.ltm.exam.common.dto.Dtos.ErrorData;
import vn.ltm.exam.common.dto.Dtos.FlagAck;
import vn.ltm.exam.common.dto.Dtos.JoinOk;
import vn.ltm.exam.common.dto.Dtos.LoginOk;
import vn.ltm.exam.common.dto.Dtos.OptionDto;
import vn.ltm.exam.common.dto.Dtos.PaperDto;
import vn.ltm.exam.common.dto.Dtos.QuestionDto;
import vn.ltm.exam.common.dto.Dtos.SubmitResult;
import vn.ltm.exam.common.dto.Dtos.TimeSync;
import vn.ltm.exam.common.model.Enums.ExamStatus;
import vn.ltm.exam.common.net.ConnectionConfig;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintStream;
import java.util.List;

import static vn.ltm.exam.common.util.Console.OUT;
import static vn.ltm.exam.common.util.Console.reader;

/**
 * Client thí sinh dạng dòng lệnh (GĐ 2-4). Chỉ đọc lệnh và in kết quả;
 * mọi xử lý mạng/nghiệp vụ (kể cả heartbeat, kết nối lại) nằm trong ExamClientService.
 * Chạy: java ... ClientMain [host=localhost] [port=5555] [--tls client-truststore.p12 matkhau]
 * (hoặc khai báo trong client.properties – xem ConnectionConfig)
 */
public class ClientMain implements ClientListener {
    private static final String HELP = """
            Lệnh:
              login <mã SV> <mật khẩu>   đăng nhập            vd: login SV001 123456
              join <mã phòng>            vào phòng thi        vd: join P101
              list                       danh sách câu  ([x] đã lưu, [~] chưa lưu xong, F = đánh dấu)
              q <số câu>                 xem 1 câu            vd: q 3
              a <số câu> <A-F>           chọn đáp án          vd: a 3 B
              c <số câu>                 bỏ chọn đáp án
              f <số câu>                 đánh dấu / bỏ đánh dấu câu
              time                       thời gian còn lại
              submit                     nộp bài (hỏi xác nhận)
              focus off | focus on       (kiểm thử) giả lập cửa sổ mất / lấy lại tiêu điểm
              help | quit""";

    private final ExamClientService service = new ExamClientService();
    private final PrintStream out = OUT;
    private boolean confirmingSubmit;

    public static void main(String[] args) throws IOException {
        new ClientMain().run(ConnectionConfig.load(args));
    }

    private void run(ConnectionConfig cfg) throws IOException {
        service.addListener(this);
        String target = cfg.host() + ":" + cfg.port();
        try {
            service.connect(cfg);
        } catch (IOException e) {
            out.println("Không kết nối được tới " + target + " – " + e.getMessage());
            return;
        }
        out.println("Đã kết nối " + target + (cfg.tls() ? " (TLS)" : "") + ". Gõ 'help' để xem lệnh.");
        BufferedReader in = reader();
        String line;
        // isActive(): vẫn nhận lệnh khi đang tự kết nối lại (đáp án được giữ và gửi lại sau)
        while (service.isActive() && (line = in.readLine()) != null) {
            String[] p = line.trim().split("\\s+");
            if (p[0].isEmpty()) continue;
            try {
                if (!handle(p)) break;
            } catch (IllegalArgumentException | IllegalStateException e) {
                out.println("! " + e.getMessage());
            } catch (IOException e) {
                out.println("! " + e.getMessage());
            }
        }
        service.logout();
    }

    /** @return false để thoát */
    private boolean handle(String[] p) throws IOException {
        String cmd = p[0].toLowerCase();
        if (confirmingSubmit) {                       // đang chờ xác nhận nộp bài
            confirmingSubmit = false;
            if (cmd.equals("y") || cmd.equals("yes")) service.submit();
            else out.println("Đã hủy nộp bài.");
            return true;
        }
        switch (cmd) {
            case "login"  -> { need(p, 3); service.login(p[1], p[2]); }
            case "join"   -> { need(p, 2); service.joinRoom(p[1]); }
            case "list"   -> printList();
            case "q"      -> { need(p, 2); printQuestion(index(p[1])); }
            case "a"      -> { need(p, 3); answer(index(p[1]), letter(p[2])); }
            case "c"      -> { need(p, 2); answer(index(p[1]), null); }
            case "f"      -> { need(p, 2); service.toggleFlag(index(p[1])); }
            case "time"   -> printTime();
            case "submit" -> askSubmit();
            case "focus"  -> { need(p, 2); service.focusChanged(p[1].equalsIgnoreCase("on")); }
            case "help"   -> out.println(HELP);
            case "quit", "exit" -> { return false; }
            default -> out.println("Lệnh không hợp lệ. Gõ 'help'.");
        }
        return true;
    }

    private void answer(int idx, Integer option) {
        if (!service.answer(idx, option)) {
            out.println("  ~ Đang mất kết nối: đã ghi nhận tạm, sẽ tự gửi khi kết nối lại");
        }
    }

    // ------------------------------------------------------------ hiển thị

    private void printList() {
        ExamSessionState st = service.state();
        if (!st.hasPaper()) { out.println("Chưa có đề (chờ giám thị bắt đầu)."); return; }
        List<QuestionDto> qs = st.questions();
        for (int i = 0; i < qs.size(); i++) {
            QuestionDto q = qs.get(i);
            long id = q.questionId();
            String mark = st.isPending(id) ? "[~]" : st.selectedOption(id) != null ? "[x]" : "[ ]";
            out.printf("%s%s Câu %2d: %s%n", mark, st.isFlagged(id) ? "F" : " ", i + 1, shorten(q.content()));
        }
        out.printf("Đã trả lời %d/%d câu%s. ", st.answeredCount(), qs.size(),
                st.pendingCount() > 0 ? " (" + st.pendingCount() + " câu chưa lưu xong)" : "");
        printTime();
    }

    private void printQuestion(int idx) {
        QuestionDto q = service.state().question(idx);
        if (q == null) { out.println("Không có câu " + (idx + 1)); return; }
        Long sel = service.state().selectedOption(q.questionId());
        out.println("Câu " + (idx + 1) + (service.state().isFlagged(q.questionId()) ? " [ĐÃ ĐÁNH DẤU]" : "") + ": " + q.content());
        List<OptionDto> opts = q.options();
        for (int i = 0; i < opts.size(); i++) {
            boolean chosen = sel != null && sel == opts.get(i).optionId();
            out.printf("   %s %c. %s%n", chosen ? "=>" : "  ", (char) ('A' + i), opts.get(i).content());
        }
    }

    private void askSubmit() {
        ExamSessionState st = service.state();
        if (!st.hasPaper() || st.isFinished()) { out.println("Không có bài để nộp."); return; }
        int left = st.questions().size() - st.answeredCount();
        out.println((left > 0 ? "Còn " + left + " câu chưa trả lời. " : "") + "Nộp bài? (y/n)");
        confirmingSubmit = true;
    }

    private void printTime() {
        long s = service.state().remainingSeconds();
        out.printf("Còn lại %02d:%02d%n", s / 60, s % 60);
    }

    // ------------------------------------------------------------ sự kiện từ server (luồng mạng)

    @Override public void onLoggedIn(LoginOk info) {
        out.println("✓ Xin chào " + info.fullName() + " (" + info.username() + ")");
    }

    @Override public void onJoined(JoinOk info) {
        out.printf("✓ Vào phòng: %s – %d câu, %d phút. Trạng thái: %s%n",
                info.examName(), info.questionCount(), info.durationMinutes(), info.status());
        if (info.status() == ExamStatus.OPEN) out.println("  Đang chờ giám thị bắt đầu...");
    }

    @Override public void onExamStarted(PaperDto paper) {
        boolean restored = !paper.answers().isEmpty() || !paper.flagged().isEmpty();
        out.println("✓ " + (restored ? "KHÔI PHỤC BÀI LÀM" : "BẮT ĐẦU LÀM BÀI") + " – " + paper.questions().size() + " câu"
                + (restored ? ", " + paper.answers().size() + " đáp án đã lưu, " + paper.flagged().size() + " câu đánh dấu" : ""));
        printTime();
        if (!restored) out.println("  Gõ 'list' để xem danh sách, 'q 1' để xem câu 1.");
    }

    @Override public void onAnswerSaved(AnswerAck ack) {
        out.println("  ✓ Đã lưu" + (ack.optionId() == null ? " (bỏ chọn)" : ""));
    }

    @Override public void onFlagSaved(FlagAck ack) {
        out.println("  ✓ " + (ack.flagged() ? "Đã đánh dấu" : "Đã bỏ đánh dấu"));
    }

    @Override public void onTimeSync(TimeSync sync) {
        if ("EXTENDED".equals(sync.reason())) {
            out.print("⏰ Giám thị đã gia hạn thời gian. ");
            printTime();
        }
    }

    @Override public void onExamEnded(String reason) {
        out.println("⏰ " + ("TIME_UP".equals(reason) ? "HẾT GIỜ LÀM BÀI" : "GIÁM THỊ ĐÃ KẾT THÚC KỲ THI"));
    }

    @Override public void onSubmitted(SubmitResult r) {
        out.printf("✓ %s: đúng %d/%d câu – điểm %.2f%n",
                r.auto() ? "Hệ thống đã tự nộp bài" : "Đã nộp bài", r.correctCount(), r.totalQuestions(), r.score());
    }

    @Override public void onKicked(String reason, String message) {
        out.println("✗ Server ngắt kết nối: " + message);
    }

    @Override public void onReconnecting(int attempt, String reason) {
        if (attempt == 1) out.println("… Mất kết nối (" + reason + "). Đang tự kết nối lại – bạn vẫn có thể tiếp tục chọn đáp án.");
        else if (attempt % 10 == 0) out.println("… Vẫn đang thử kết nối lại (lần " + attempt + ")");
    }

    @Override public void onReconnected(int resent) {
        out.println("✓ Đã kết nối lại" + (resent > 0 ? ", gửi lại " + resent + " đáp án chưa lưu" : ""));
    }

    @Override public void onError(ErrorData e) {
        out.println("✗ [" + e.code() + "] " + e.message());
    }

    @Override public void onDisconnected(String reason) {
        out.println("✗ " + reason + ". Nhấn Enter để thoát.");
    }

    // ------------------------------------------------------------ tiện ích

    private static void need(String[] p, int n) {
        if (p.length < n) throw new IllegalArgumentException("Thiếu tham số. Gõ 'help'.");
    }

    private static int index(String s) {
        try {
            return Integer.parseInt(s) - 1;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Số câu không hợp lệ: " + s);
        }
    }

    private static Integer letter(String s) {
        char c = Character.toUpperCase(s.charAt(0));
        if (s.length() != 1 || c < 'A' || c > 'F') throw new IllegalArgumentException("Đáp án phải là A-F");
        return c - 'A';
    }

    private static String shorten(String s) {
        return s.length() > 60 ? s.substring(0, 57) + "..." : s;
    }
}
