package vn.ltm.exam.common.protocol;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * "Phong bì" chung cho mọi thông điệp. Trên dây mỗi Message là MỘT dòng JSON:
 * {"type":"LOGIN","reqId":"c-1","ts":1764636000000,"data":{...}}
 *
 * - reqId: client tự sinh cho mỗi yêu cầu; server chép lại vào phản hồi để client ghép cặp.
 *          Thông điệp server tự đẩy (push) có reqId = null.
 * - ts   : thời điểm gửi (epoch ms) – chỉ để log/debug, server KHÔNG tin ts của client.
 * - data : payload, cấu trúc tùy theo type (xem package common.dto).
 */
public class Message {
    private MessageType type;
    private String reqId;
    private long ts;
    private JsonObject data;

    public Message() { }

    public Message(MessageType type, String reqId, JsonObject data) {
        this.type = type;
        this.reqId = reqId;
        this.ts = System.currentTimeMillis();
        this.data = data != null ? data : new JsonObject();
    }

    /** Tạo thông điệp từ một DTO bất kỳ (record/POJO) – Gson chuyển DTO thành JsonObject. */
    public static Message of(MessageType type, String reqId, Object payload) {
        JsonObject data;
        if (payload == null) {
            data = new JsonObject();
        } else if (payload instanceof JsonObject jo) {
            data = jo;
        } else {
            JsonElement tree = JsonCodec.gson().toJsonTree(payload);
            data = tree.isJsonObject() ? tree.getAsJsonObject() : new JsonObject();
        }
        return new Message(type, reqId, data);
    }

    /** Đọc payload thành DTO. Thiếu data thì coi như object rỗng. */
    public <T> T dataAs(Class<T> cls) {
        return JsonCodec.gson().fromJson(data != null ? data : new JsonObject(), cls);
    }

    public MessageType getType() { return type; }
    public String getReqId()     { return reqId; }
    public long getTs()          { return ts; }
    public JsonObject getData()  { return data; }
}
