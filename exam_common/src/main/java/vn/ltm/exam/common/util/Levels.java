package vn.ltm.exam.common.util;

import java.text.Normalizer;
import java.util.Locale;

/** Mức độ khó của câu hỏi: 1 = Dễ, 2 = Trung bình (mặc định), 3 = Khó. */
public final class Levels {
    public static final int EASY = 1;
    public static final int MEDIUM = 2;
    public static final int HARD = 3;

    private Levels() { }

    /** Đọc "1/2/3", "Dễ/Trung bình/Khó" (có hoặc không dấu), "TB", "easy/medium/hard". Trống = Trung bình; sai = null. */
    public static Integer parse(String text) {
        if (text == null || text.isBlank()) return MEDIUM;
        String s = Normalizer.normalize(text.trim(), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT).replace('đ', 'd').replaceAll("\\s+", " ");
        return switch (s) {
            case "1", "de", "easy" -> EASY;
            case "2", "trung binh", "tb", "medium" -> MEDIUM;
            case "3", "kho", "hard" -> HARD;
            default -> null;
        };
    }

    public static String label(int level) {
        return level == EASY ? "Dễ" : level == HARD ? "Khó" : "Trung bình";
    }

    /** Chia đều total câu cho 3 mức; phần dư ưu tiên Trung bình rồi Dễ. Trả về {dễ, trung bình, khó}. */
    public static int[] splitEvenly(int total) {
        int base = total / 3, rest = total % 3;
        return new int[]{base + (rest > 1 ? 1 : 0), base + (rest > 0 ? 1 : 0), base};
    }
}
