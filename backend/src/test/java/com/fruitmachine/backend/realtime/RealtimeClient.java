package com.fruitmachine.backend.realtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;

/** A browser-like client (JDK WebSocket; answers pings by itself). */
final class RealtimeClient implements WebSocket.Listener, AutoCloseable {
    static final String ORIGIN = "http://localhost:5173";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    final List<JsonNode> received = new CopyOnWriteArrayList<>();
    private final CompletableFuture<Integer> closed = new CompletableFuture<>();
    private final StringBuilder part = new StringBuilder();
    private WebSocket socket;
    private volatile String closeReason;

    static RealtimeClient open(int port) {
        var client = new RealtimeClient();
        client.socket = HTTP.newWebSocketBuilder().header("Origin", ORIGIN).buildAsync(uri(port), client).orTimeout(10, TimeUnit.SECONDS).join();
        return client;
    }

    /** Opens, authenticates and waits for READY. */
    static RealtimeClient ready(int port, String token) {
        var client = open(port).auth(token);
        client.await(m -> m.path("type").asText().equals("READY"));
        return client;
    }

    /** Issue #187: the same as a kiosk. */
    static RealtimeClient readyKiosk(int port, String key) {
        var client = open(port).authKiosk(key);
        client.await(m -> m.path("type").asText().equals("READY"));
        return client;
    }

    static int refusedStatus(int port, String origin) {
        try {
            HTTP.newWebSocketBuilder().header("Origin", origin).buildAsync(uri(port), new WebSocket.Listener() { }).join().abort();
            return 101;
        } catch (CompletionException ex) {
            return ((WebSocketHandshakeException) ex.getCause()).getResponse().statusCode();
        }
    }

    private static URI uri(int port) {
        return URI.create("ws://127.0.0.1:" + port + "/ws/v1/realtime");
    }

    RealtimeClient auth(String token) {
        return send("{\"type\":\"AUTH\",\"accessToken\":\"" + token + "\"}");
    }

    RealtimeClient authKiosk(String key) {
        return send("{\"type\":\"AUTH\",\"kioskKey\":\"" + key + "\"}");
    }

    RealtimeClient send(String text) {
        socket.sendText(text, true).join();
        return this;
    }

    @Override
    public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
        part.append(data);
        if (last) {
            try {
                received.add(JSON.readTree(part.toString()));
            } catch (Exception ex) {
                closed.completeExceptionally(ex);
            }
            part.setLength(0);
        }
        ws.request(1);
        return null;
    }

    @Override
    public CompletionStage<?> onClose(WebSocket ws, int statusCode, String reason) {
        closeReason = reason;
        closed.complete(statusCode);
        return null;
    }

    @Override
    public void onError(WebSocket ws, Throwable error) {
        closed.complete(-1);
    }

    int closeCode() {
        return closed.orTimeout(12, TimeUnit.SECONDS).join();
    }

    /** Code and reason, e.g. "4401 SESSION_REPLACED". */
    String closeStatus() {
        return closeCode() + " " + closeReason;
    }

    boolean isOpen() {
        return !closed.isDone();
    }

    /** The message arrives within the 2 seconds promised to the screens. */
    JsonNode await(Predicate<JsonNode> wanted) {
        waitUntil(() -> received.stream().anyMatch(wanted), Duration.ofSeconds(2), () -> "received " + received);
        return received.stream().filter(wanted).findFirst().orElseThrow();
    }

    JsonNode awaitChange(String topic, Object id) {
        return await(change(topic, id));
    }

    static Predicate<JsonNode> change(String topic, Object id) {
        return m -> m.path("topic").asText().equals(topic) && (id == null ? !m.has("id") : m.path("id").asText().equals(id.toString()));
    }

    long changes(String topic) {
        return received.stream().filter(m -> m.path("topic").asText().equals(topic)).count();
    }

    static void waitUntil(BooleanSupplier condition, Duration limit, java.util.function.Supplier<String> state) {
        long end = System.nanoTime() + limit.toNanos();
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).as(state).isLessThan(end);
            pause(20);
        }
    }

    static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
    }

    @Override
    public void close() {
        socket.abort();
    }
}
