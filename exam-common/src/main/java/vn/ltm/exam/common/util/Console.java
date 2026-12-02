package vn.ltm.exam.common.util;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

/**
 * In/đọc console bằng UTF-8 để hiển thị tiếng Việt.
 * Trên Windows cần chạy "chcp 65001" trong cửa sổ cmd trước khi mở chương trình.
 */
public final class Console {
    public static final PrintStream OUT = new PrintStream(System.out, true, StandardCharsets.UTF_8);
    public static final PrintStream ERR = new PrintStream(System.err, true, StandardCharsets.UTF_8);

    private Console() { }

    public static BufferedReader reader() {
        return new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
    }
}
