package vn.ltm.exam.common.util;

import java.util.ArrayList;
import java.util.List;

/**
 * Đọc/ghi CSV theo RFC 4180 (đủ dùng cho đồ án, không cần thư viện ngoài):
 *  - ô có dấu phẩy, dấu ngoặc kép hoặc xuống dòng phải đặt trong "..."; dấu " bên trong viết thành "".
 *  - chấp nhận cả \n và \r\n; bỏ qua BOM UTF-8 ở đầu file (Excel hay thêm).
 */
public final class Csv {
    private Csv() { }

    /** Một dòng CSV kèm số dòng (bắt đầu từ 1) trong file gốc để báo lỗi chính xác. */
    public record Row(int line, List<String> cells) {
        public String get(int i) {
            return i < cells.size() ? cells.get(i).trim() : "";
        }

        public boolean isBlank() {
            return cells.stream().allMatch(c -> c.trim().isEmpty());
        }
    }

    public static List<Row> parse(String text) {
        List<Row> rows = new ArrayList<>();
        if (text == null || text.isEmpty()) return rows;
        if (text.charAt(0) == '﻿') text = text.substring(1);

        List<String> cells = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean inQuotes = false;
        int line = 1;
        int rowStartLine = 1;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        cell.append('"');
                        i++;
                    } else {
                        inQuotes = false;
                    }
                } else {
                    if (c == '\n') line++;
                    cell.append(c);
                }
            } else if (c == '"') {
                inQuotes = true;
            } else if (c == ',') {
                cells.add(cell.toString());
                cell.setLength(0);
            } else if (c == '\n' || c == '\r') {
                if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
                cells.add(cell.toString());
                cell.setLength(0);
                rows.add(new Row(rowStartLine, cells));
                cells = new ArrayList<>();
                line++;
                rowStartLine = line;
            } else {
                cell.append(c);
            }
        }
        if (cell.length() > 0 || !cells.isEmpty()) {
            cells.add(cell.toString());
            rows.add(new Row(rowStartLine, cells));
        }
        return rows;
    }

    /** Đặt ô trong ngoặc kép khi cần. */
    public static String escape(String value) {
        if (value == null) return "";
        boolean needQuote = value.indexOf(',') >= 0 || value.indexOf('"') >= 0
                || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0;
        return needQuote ? '"' + value.replace("\"", "\"\"") + '"' : value;
    }

    public static String toLine(List<String> values) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(escape(values.get(i)));
        }
        return sb.toString();
    }
}
