package vn.ltm.exam.server.net;

import org.junit.jupiter.api.Test;
import vn.ltm.exam.common.protocol.Message;
import vn.ltm.exam.common.protocol.MessageType;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class WebSocketChannelTest {

    @Test
    void readLineReturnsFramesInOrderThenNullAfterRemoteClose() throws Exception {
        WebSocketChannel ch = new WebSocketChannel(s -> { }, () -> { }, "1.2.3.4");
        ch.onText("a");
        ch.onText("b");
        assertEquals("a", ch.readLine());
        assertEquals("b", ch.readLine());
        ch.onRemoteClosed();
        assertNull(ch.readLine());
        assertNull(ch.readLine(), "EOF phải lặp lại cho mọi lần đọc sau");
        assertTrue(ch.isClosed());
    }

    @Test
    void closeWakesUpBlockedReaderAndClosesSocketOnce() throws Exception {
        AtomicBoolean closedCalls = new AtomicBoolean();
        int[] count = {0};
        WebSocketChannel ch = new WebSocketChannel(s -> { }, () -> { count[0]++; closedCalls.set(true); }, "x");
        CountDownLatch done = new CountDownLatch(1);
        String[] result = {"chưa"};
        Thread reader = new Thread(() -> {
            try { result[0] = ch.readLine(); } catch (IOException e) { result[0] = "lỗi"; }
            done.countDown();
        });
        reader.start();
        Thread.sleep(100);
        ch.close();
        ch.close();
        assertTrue(done.await(2, TimeUnit.SECONDS), "luồng đọc phải được đánh thức");
        assertNull(result[0]);
        assertEquals(1, count[0], "closer chỉ được gọi một lần");
    }

    @Test
    void sendEncodesEnvelopeAndFailsAfterClose() throws Exception {
        List<String> sent = new ArrayList<>();
        WebSocketChannel ch = new WebSocketChannel(sent::add, () -> { }, "x");
        ch.send(Message.of(MessageType.PONG, "w-1", null));
        assertEquals(1, sent.size());
        assertTrue(sent.get(0).contains("\"type\":\"PONG\"") && sent.get(0).contains("\"reqId\":\"w-1\""), sent.get(0));
        assertFalse(sent.get(0).contains("\n"), "mỗi frame là một JSON một dòng");
        ch.close();
        assertThrows(IOException.class, () -> ch.send(Message.of(MessageType.PONG, null, null)));
    }

    @Test
    void senderFailureBecomesIoException() {
        WebSocketChannel ch = new WebSocketChannel(s -> { throw new IllegalStateException("đứt"); }, () -> { }, "x");
        assertThrows(IOException.class, () -> ch.send(Message.of(MessageType.PONG, null, null)));
    }

    @Test
    void floodingClientIsDisconnected() throws Exception {
        boolean[] closed = {false};
        WebSocketChannel ch = new WebSocketChannel(s -> { }, () -> closed[0] = true, "x");
        for (int i = 0; i < 5000; i++) ch.onText("spam");
        assertTrue(closed[0]);
        assertNull(ch.readLine());
    }
}
