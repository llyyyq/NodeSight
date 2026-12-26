package io.github.llyyyq.nodesight.center.transport;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

final class WebSocketPeer implements WebSocket.Listener {
    private static final ObjectMapper JSON = new ObjectMapper();
    WebSocket socket;
    private int closeCode;
    private final BlockingQueue<String> events = new LinkedBlockingQueue<>();
    private final StringBuilder text = new StringBuilder();

    @Override
    public CompletableFuture<?> onText(WebSocket ws, CharSequence data, boolean last) {
        text.append(data);
        if (last) {
            events.add(text.toString());
            text.setLength(0);
        }
        ws.request(1);
        return null;
    }

    @Override
    public CompletableFuture<?> onClose(WebSocket ws, int statusCode, String reason) {
        closeCode = statusCode;
        events.add("closed");
        return null;
    }

    @Override
    public CompletableFuture<?> onPong(WebSocket ws, ByteBuffer data) {
        events.add("pong");
        ws.request(1);
        return null;
    }

    void expectPongBeforeAck() throws Exception {
        socket.sendPing(ByteBuffer.wrap(new byte[]{1})).get(1, TimeUnit.SECONDS);
        assertEquals("pong", events.poll(1, TimeUnit.SECONDS));
    }

    void send(String message) {
        socket.sendText(message, true).orTimeout(5, TimeUnit.SECONDS).join();
    }

    JsonNode read() throws Exception {
        String message = events.poll(5, TimeUnit.SECONDS);
        assertNotNull(message);
        org.junit.jupiter.api.Assertions.assertNotEquals("closed", message, "expected JSON before close " + closeCode);
        return JSON.readTree(message);
    }

    void expectBusy() throws Exception {
        assertEquals("closed", events.poll(1, TimeUnit.SECONDS));
        assertEquals(1013, closeCode);
    }

    void expectClosed(int code) throws Exception {
        expectClosed();
        assertEquals(code, closeCode);
    }

    void expectClosed() throws Exception {
        assertEquals("closed", events.poll(5, TimeUnit.SECONDS));
    }
}
