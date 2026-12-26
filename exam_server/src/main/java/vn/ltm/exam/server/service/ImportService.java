package vn.ltm.exam.server.service;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import vn.ltm.exam.common.dto.Dtos.CsvImportResult;
import vn.ltm.exam.common.dto.Dtos.ImportError;
import vn.ltm.exam.common.protocol.ErrorCode;
import vn.ltm.exam.common.util.DocxText;
import vn.ltm.exam.common.util.QuestionTextParser;
import vn.ltm.exam.server.handler.ApiException;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

/**
 * Nhập file do trang web quản trị tải lên qua HTTP (không đi qua WebSocket vốn giới hạn 64 KB mỗi thông điệp).
 * Quyền: quản trị đã đăng nhập xin một mã dùng MỘT lần qua WebSocket rồi gửi kèm file.
 */
public class ImportService {
    public static final int MAX_UPLOAD_BYTES = 100 * 1024 * 1024;
    private static final long TOKEN_TTL_MS = 10 * 60_000L;
    private static final int MAX_REPORTED = 50;

    /** Kết quả trả về trình duyệt: preview = true thì chưa ghi gì vào CSDL. */
    /** duplicates: số mục bỏ qua vì trùng; note: thông tin thêm cho người dùng (có thể null). */
    public record Report(boolean preview, String kind, int count, int errorCount, List<ImportError> errors,
                         int duplicates, String note,
                         /** Mật khẩu sinh cho thí sinh mới; chỉ có ở kind = students. */
                         List<vn.ltm.exam.common.dto.Dtos.Credential> issued) { }

    private record Ticket(long adminId, String admin, long expiresAt) { }

    private final QuestionService questions;
    private final AccountService accounts;
    private final Map<String, Ticket> tickets = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();
    /** Mỗi lúc chỉ xử lý một file để không tranh bộ nhớ với phòng thi. */
    private final Semaphore busy = new Semaphore(1);

    public ImportService(QuestionService questions, AccountService accounts) {
        this.questions = questions;
        this.accounts = accounts;
    }

    public String issueToken(long adminId, String admin) {
        long now = System.currentTimeMillis();
        tickets.values().removeIf(t -> t.expiresAt() < now);
        byte[] raw = new byte[24];
        random.nextBytes(raw);
        String token = HexFormat.of().formatHex(raw);
        tickets.put(token, new Ticket(adminId, admin, now + TOKEN_TTL_MS));
        return token;
    }

    public boolean isValidToken(String token) {
        Ticket t = token == null ? null : tickets.get(token);
        return t != null && t.expiresAt() >= System.currentTimeMillis();
    }

    /**
     * @param kind "questions" (CSV, DOCX, PDF, TXT) hoặc "students" (CSV)
     * @param preview true: với Word/PDF/TXT chỉ đếm số câu nhận dạng được; CSV luôn được nhập ngay
     */
    public Report handle(String token, String kind, String fileName, byte[] data, boolean preview) {
        return handle(token, kind, fileName, data, preview, null);
    }

    /** kind "roster": thêm thí sinh có mã SV trong file (CSV, DOCX, PDF, TXT) vào phòng examId. */
    public Report handle(String token, String kind, String fileName, byte[] data, boolean preview, Long examId) {
        Ticket t = token == null ? null : tickets.remove(token);
        if (t == null || t.expiresAt() < System.currentTimeMillis()) {
            throw new ApiException(ErrorCode.FORBIDDEN, "Phiên tải file hết hạn, hãy thử lại");
        }
        if (!busy.tryAcquire()) fail("Đang xử lý một file khác, hãy thử lại sau");
        try {
            if ("roster".equals(kind)) {
                if (examId == null) fail("Thiếu phòng thi");
                String name = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
                String text = fileText(name, data);
                if (text.isBlank()) fail("Không đọc được chữ trong file (PDF dạng ảnh quét chưa hỗ trợ)");
                AccountService.RosterImport r = accounts.assignFromText(examId, text, t.admin());
                List<ImportError> errs = r.notFound().stream()
                        .map(c -> new ImportError(0, "Không có tài khoản thí sinh mã " + c)).toList();
                return new Report(false, "ROSTER", r.added(), errs.size(), errs.stream().limit(MAX_REPORTED).toList(),
                        r.alreadyInRoom() + r.inOtherRoom().size(), rosterNote(r), List.of());
            }
            if ("students".equals(kind)) {
                CsvImportResult r = accounts.importStudents(utf8(data), t.admin());
                return new Report(false, "CSV", r.imported(), r.errors().size(),
                        r.errors().stream().limit(MAX_REPORTED).toList(), r.duplicates(), r.note(), r.issued());
            }
            return importQuestions(t, fileName == null ? "" : fileName.toLowerCase(Locale.ROOT), data, preview);
        } catch (OutOfMemoryError e) {
            throw new ApiException(ErrorCode.VALIDATION_FAILED, "File quá lớn so với bộ nhớ server, hãy chia nhỏ");
        } finally {
            busy.release();
        }
    }

    private Report importQuestions(Ticket t, String name, byte[] data, boolean preview) {
        if (name.endsWith(".csv")) return importCsv(t, utf8(data), List.of());
        String text;
        String kind;
        try {
            if (name.endsWith(".docx")) {
                text = DocxText.extract(data);
                kind = "Word";
            } else if (name.endsWith(".pdf")) {
                text = pdfText(data);
                kind = "PDF";
            } else if (name.endsWith(".txt")) {
                text = utf8(data);
                kind = "TXT";
                if (text.startsWith("content,")) return importCsv(t, text, List.of());
            } else {
                throw new ApiException(ErrorCode.VALIDATION_FAILED, "Chỉ nhận file .csv, .docx, .pdf hoặc .txt");
            }
        } catch (IOException e) {
            throw new ApiException(ErrorCode.VALIDATION_FAILED, "Không đọc được file: " + e.getMessage());
        }
        if (text.isBlank()) fail("Không đọc được chữ trong file (PDF dạng ảnh quét chưa hỗ trợ)");
        QuestionTextParser.Result parsed = QuestionTextParser.parse(text, null);
        List<ImportError> problems = parsed.errors().stream().map(e -> new ImportError(e.line(), e.message())).toList();
        if (parsed.questions().isEmpty()) return report(true, kind, 0, problems, 0, null);
        if (preview) {
            CsvImportResult dry = questions.importCsv(parsed.toCsv(), t.adminId(), t.admin(), true);
            List<ImportError> all = new java.util.ArrayList<>(problems);
            all.addAll(dry.errors());
            return report(true, kind, dry.imported(), all, dry.duplicates(), null);
        }
        return importCsv(t, parsed.toCsv(), problems);
    }

    private static String fileText(String name, byte[] data) {
        try {
            if (name.endsWith(".docx")) return DocxText.extract(data);
            if (name.endsWith(".pdf")) return pdfText(data);
            if (name.endsWith(".csv") || name.endsWith(".txt")) return utf8(data);
        } catch (IOException e) {
            throw new ApiException(ErrorCode.VALIDATION_FAILED, "Không đọc được file: " + e.getMessage());
        }
        throw new ApiException(ErrorCode.VALIDATION_FAILED, "Chỉ nhận file .csv, .docx, .pdf hoặc .txt");
    }

    private Report importCsv(Ticket t, String csv, List<ImportError> earlier) {
        CsvImportResult r = questions.importCsv(csv, t.adminId(), t.admin());
        List<ImportError> all = new java.util.ArrayList<>(earlier);
        all.addAll(r.errors());
        return report(false, "CSV", r.imported(), all, r.duplicates(), r.note());
    }

    private static Report report(boolean preview, String kind, int count, List<ImportError> errors, int duplicates, String note) {
        return new Report(preview, kind, count, errors.size(), errors.stream().limit(MAX_REPORTED).toList(), duplicates, note, List.of());
    }

    private static String rosterNote(AccountService.RosterImport r) {
        List<String> parts = new java.util.ArrayList<>();
        if (r.alreadyInRoom() > 0) parts.add(r.alreadyInRoom() + " thí sinh đã có trong phòng này");
        if (!r.inOtherRoom().isEmpty()) {
            parts.add(r.inOtherRoom().size() + " thí sinh đã thuộc phòng khác của cùng kỳ thi (không thêm): "
                    + String.join(", ", r.inOtherRoom().stream().limit(30).toList())
                    + (r.inOtherRoom().size() > 30 ? " ..." : ""));
        }
        return parts.isEmpty() ? null : String.join("; ", parts);
    }

    static String utf8(byte[] data) {
        try {
            String s = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString();
            return s.startsWith("﻿") ? s.substring(1) : s;
        } catch (CharacterCodingException e) {
            throw new ApiException(ErrorCode.VALIDATION_FAILED,
                    "File không phải UTF-8 (trong Excel chọn \"CSV UTF-8\" khi lưu)");
        }
    }

    private static String pdfText(byte[] data) throws IOException {
        try (PDDocument doc = PDDocument.load(data)) {
            if (doc.isEncrypted()) throw new IOException("PDF có mật khẩu");
            PDFTextStripper s = new PDFTextStripper();
            s.setSortByPosition(true);
            return s.getText(doc);
        }
    }

    private static void fail(String message) {
        throw new ApiException(ErrorCode.VALIDATION_FAILED, message);
    }
}
