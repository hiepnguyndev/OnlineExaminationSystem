package vn.ltm.exam.admin.csv;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import vn.ltm.exam.common.util.DocxText;
import vn.ltm.exam.common.util.QuestionTextParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * Đọc file câu hỏi (.csv, .docx, .pdf, .txt) và đổi về CSV chuẩn của server (content,topic,A,B,C,D,correct).
 * Docx/PDF/TXT phải theo mẫu: "Câu 1: ... / A. ... / B. ... / C. ... / D. ... / Đáp án: B".
 */
public final class QuestionFiles {
    public static final long MAX_DOC_BYTES = 20_000_000;

    private QuestionFiles() { }

    /** @param questions số câu nhận dạng được (-1 nếu là CSV: server sẽ tự phân tích) */
    public record Loaded(String csv, int questions, List<QuestionTextParser.Error> problems, String kind) { }

    public static Loaded load(Path file) throws IOException {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".csv")) {
            return new Loaded(CsvFiles.readText(file), -1, List.of(), "CSV");
        }
        long size = Files.size(file);
        if (size > MAX_DOC_BYTES) {
            throw new IOException("File quá lớn (" + size / 1024 / 1024 + " MB), tối đa " + MAX_DOC_BYTES / 1024 / 1024 + " MB");
        }
        String text;
        String kind;
        if (name.endsWith(".docx")) {
            text = DocxText.extract(file);
            kind = "Word";
        } else if (name.endsWith(".pdf")) {
            text = pdfText(file);
            kind = "PDF";
        } else if (name.endsWith(".txt") || name.endsWith(".md")) {
            text = Files.readString(file, StandardCharsets.UTF_8);
            kind = "văn bản";
        } else {
            throw new IOException("Định dạng không hỗ trợ (dùng .csv, .docx, .pdf hoặc .txt)");
        }
        if (text.isBlank()) {
            throw new IOException("Không đọc được chữ trong file " + kind
                    + (kind.equals("PDF") ? " (PDF dạng ảnh quét chưa hỗ trợ, hãy dùng PDF có chữ hoặc Word)" : ""));
        }
        QuestionTextParser.Result r = QuestionTextParser.parse(text, null);
        String csv = r.toCsv();
        if (csv.length() > CsvFiles.MAX_IMPORT_BYTES) {
            throw new IOException("Quá nhiều câu hỏi trong một lần nhập, hãy chia nhỏ file");
        }
        return new Loaded(csv, r.questions().size(), r.errors(), kind);
    }

    private static String pdfText(Path file) throws IOException {
        try (PDDocument doc = PDDocument.load(file.toFile())) {
            if (doc.isEncrypted()) throw new IOException("PDF có mật khẩu, không đọc được");
            PDFTextStripper s = new PDFTextStripper();
            s.setSortByPosition(true);
            return s.getText(doc);
        }
    }
}
