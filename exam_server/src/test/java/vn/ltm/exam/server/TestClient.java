package vn.ltm.exam.server;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import vn.ltm.exam.common.protocol.JsonCodec;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/** Client WebSocket tối giản: nói đúng giao thức JSON mà trang web dùng. */
final class TestClient implements AutoCloseable, WebSocket.Listener {
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private final List<JsonObject> inbox = new ArrayList<>();
    private final StringBuilder partial = new StringBuilder();
    private final WebSocket ws;
    private int seq;
    private boolean closed;

    TestClient(int port, String role) throws Exception {
        ws = HTTP.newWebSocketBuilder().buildAsync(URI.create("ws://localhost:" + port + "/ws/" + role), this).get(10, TimeUnit.SECONDS);
    }

    @Override public CompletionStage<?> onText(WebSocket w, CharSequence data, boolean last) {
        partial.append(data);
        if (last) {
            JsonObject m = JsonParser.parseString(partial.toString()).getAsJsonObject();
            partial.setLength(0);
            synchronized (inbox) { inbox.add(m); inbox.notifyAll(); }
        }
        w.request(1);
        return null;
    }

    @Override public CompletionStage<?> onClose(WebSocket w, int code, String reason) {
        synchronized (inbox) { closed = true; inbox.notifyAll(); }
        return null;
    }

    @Override public void onError(WebSocket w, Throwable t) { onClose(w, 0, ""); }

    synchronized String send(String type, Object data) {
        String id = "r" + (++seq);
        String json = "{\"type\":\"" + type + "\",\"reqId\":\"" + id + "\",\"ts\":0,\"data\":" + JsonCodec.gson().toJson(data) + "}";
        ws.sendText(json, true).join();
        return id;
    }

    /** Gửi rồi chờ thông điệp có cùng reqId. */
    JsonObject ask(String type, Object data) {
        String id = send(type, data);
        return take("trả lời của " + type, m -> m.has("reqId") && !m.get("reqId").isJsonNull() && id.equals(m.get("reqId").getAsString()));
    }

    /** Như ask() nhưng bắt buộc đúng loại trả lời; trả về phần data. */
    JsonObject ask(String type, Object data, String expect) {
        JsonObject m = ask(type, data);
        if (!expect.equals(m.get("type").getAsString())) throw new AssertionError(type + " -> " + m);
        return m.getAsJsonObject("data");
    }

    String error(String type, Object data) {
        return ask(type, data, "ERROR").get("code").getAsString();
    }

    JsonObject await(String type) {
        return await(type, d -> true);
    }

    JsonObject await(String type, Predicate<JsonObject> ok) {
        return take(type, m -> type.equals(m.get("type").getAsString()) && ok.test(m.getAsJsonObject("data"))).getAsJsonObject("data");
    }

    boolean has(String type) {
        synchronized (inbox) { return inbox.stream().anyMatch(m -> type.equals(m.get("type").getAsString())); }
    }

    private JsonObject take(String what, Predicate<JsonObject> ok) {
        long until = System.currentTimeMillis() + 15_000;
        synchronized (inbox) {
            while (true) {
                for (int i = 0; i < inbox.size(); i++) if (ok.test(inbox.get(i))) return inbox.remove(i);
                long left = until - System.currentTimeMillis();
                if (left <= 0 || closed) throw new AssertionError("Không nhận được " + what + (closed ? " (kết nối đã đóng)" : "") + "; hộp thư: " + inbox);
                try { inbox.wait(left); } catch (InterruptedException e) { throw new AssertionError(e); }
            }
        }
    }

    JsonObject login(String role, String user, String pass) {
        return ask("LOGIN", Map.of("role", role, "username", user, "password", pass), "LOGIN_OK");
    }

    @Override public void close() { ws.abort(); }
}
