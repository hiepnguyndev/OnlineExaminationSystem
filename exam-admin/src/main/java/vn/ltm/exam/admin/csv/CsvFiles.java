package vn.ltm.exam.admin.csv;

import vn.ltm.exam.common.dto.Dtos.ResultRow;
import vn.ltm.exam.common.dto.Dtos.Results;
import vn.ltm.exam.common.util.Csv;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/** Đọc file CSV câu hỏi và ghi file CSV bảng điểm (không chứa logic giao diện). */
public final class CsvFiles {
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss").withZone(ZoneId.systemDefault());
    /** Giới hạn kích thước file nhập để không vượt giới hạn 1 thông điệp của giao thức. */
    public static final long MAX_IMPORT_BYTES = 3_000_000;

    private CsvFiles() { }

    /** Đọc toàn bộ file CSV dạng UTF-8 (BOM, nếu có, được Csv.parse bỏ qua ở phía server). */
    public static String readText(Path file) throws IOException {
        long size = Files.size(file);
        if (size > MAX_IMPORT_BYTES) {
            throw new IOException("File quá lớn (" + size / 1024 + " KB), tối đa " + MAX_IMPORT_BYTES / 1024 + " KB");
        }
        return Files.readString(file, StandardCharsets.UTF_8);
    }

    /**
     * Xuất bảng điểm. Ghi BOM UTF-8 ở đầu file để Excel nhận đúng tiếng Việt khi mở trực tiếp.
     * @return số dòng dữ liệu đã ghi
     */
    public static int exportResults(Results results, Path file) throws IOException {
        try (BufferedWriter w = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            w.write('﻿');
            w.write(Csv.toLine(List.of("Kỳ thi", results.examName())));
            w.write("\r\n");
            w.write(Csv.toLine(List.of("STT", "Mã SV", "Họ tên", "Lớp", "Trạng thái",
                    "Số câu đúng", "Tổng số câu", "Điểm", "Thời gian nộp")));
            w.write("\r\n");
            int i = 0;
            for (ResultRow r : results.rows()) {
                w.write(Csv.toLine(List.of(
                        String.valueOf(++i),
                        r.studentCode(),
                        r.fullName(),
                        r.className() == null ? "" : r.className(),
                        statusText(r),
                        r.correctCount() == null ? "" : String.valueOf(r.correctCount()),
                        r.totalQuestions() == null ? "" : String.valueOf(r.totalQuestions()),
                        r.score() == null ? "" : String.format(Locale.ROOT, "%.2f", r.score()),
                        r.submittedAt() == null ? "" : TIME.format(Instant.ofEpochMilli(r.submittedAt())))));
                w.write("\r\n");
            }
            return i;
        }
    }

    public static String statusText(ResultRow r) {
        return switch (r.attemptStatus()) {
            case WAITING -> "Chưa làm";
            case IN_PROGRESS -> "Đang làm";
            case SUBMITTED -> "Đã nộp";
            case AUTO_SUBMITTED -> "Tự động nộp";
        };
    }
}
