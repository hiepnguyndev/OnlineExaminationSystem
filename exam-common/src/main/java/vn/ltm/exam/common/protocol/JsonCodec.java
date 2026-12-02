package vn.ltm.exam.common.protocol;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

/**
 * Mã hóa/giải mã Message <-> 1 dòng JSON.
 * Gson mặc định không xuống dòng (không pretty-print), nên chuỗi JSON luôn nằm trên 1 dòng;
 * ký tự '\n' trong nội dung câu hỏi được escape thành "\\n" nên không phá vỡ framing.
 * Gson là thread-safe -> dùng chung một instance.
 */
public final class JsonCodec {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private JsonCodec() { }

    public static String encode(Message msg) {
        return GSON.toJson(msg);
    }

    public static Message decode(String line) {
        return GSON.fromJson(line, Message.class);
    }

    public static Gson gson() {
        return GSON;
    }
}
