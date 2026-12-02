package vn.ltm.exam.common.protocol;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Kiểm tra quy ước "mỗi thông điệp một dòng" ngay từ Giai đoạn 1 */
class JsonCodecTest {

    @Test
    void encodeIsSingleLineEvenWithNewlinesInContent() {
        JsonObject data = new JsonObject();
        data.addProperty("content", "Dòng 1\nDòng 2");
        String line = JsonCodec.encode(new Message(MessageType.QUESTION_CREATE, "c-1", data));

        assertFalse(line.contains("\n"), "JSON phải nằm trên đúng 1 dòng");
        Message back = JsonCodec.decode(line);
        assertEquals(MessageType.QUESTION_CREATE, back.getType());
        assertEquals("c-1", back.getReqId());
        assertEquals("Dòng 1\nDòng 2", back.getData().get("content").getAsString());
    }
}
