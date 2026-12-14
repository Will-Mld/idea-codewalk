package dev.arahet.idea.core;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Iterator;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Talks to a local Codewalk player: subscribes to {@code GET /api/events} on its own daemon thread (reconnecting
 * with back-off) and sends {@code POST /api/cmd}. IDE-free; callers hop to the UI thread themselves.
 * Loopback only: the host is fixed to 127.0.0.1.
 */
public final class PlayerClient {
    public interface Listener {
        void onEvent(PlayerEvent event);
        void onConnection(boolean connected, String detail);
    }

    private final int port;
    private final Listener listener;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private volatile boolean stopped;
    private volatile Stream<String> lines;
    private Thread thread;

    public PlayerClient(int port, Listener listener) {
        if (port < 1 || port > 65535) throw new IllegalArgumentException("port");
        this.port = port; this.listener = listener;
    }

    public String baseUrl() { return "http://127.0.0.1:" + port + "/"; }

    public synchronized void start() {
        if (thread != null) return;
        thread = new Thread(this::run, "arahet-codewalk-events-" + port);
        thread.setDaemon(true);
        thread.start();
    }

    public void stop() {
        stopped = true;
        Stream<String> s = lines;
        if (s != null) try { s.close(); } catch (RuntimeException ignored) {}
        Thread t = thread;
        if (t != null) t.interrupt();
    }

    private void run() {
        long backoff = 1000;
        while (!stopped) {
            try {
                HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl() + "api/events"))
                        .header("Accept", "text/event-stream").GET().build();
                HttpResponse<Stream<String>> res = http.send(req, HttpResponse.BodyHandlers.ofLines());
                if (res.statusCode() != 200) {
                    res.body().close();
                    listener.onConnection(false, "HTTP " + res.statusCode());
                } else {
                    listener.onConnection(true, null);
                    backoff = 1000;
                    SseParser parser = new SseParser();
                    try (Stream<String> body = res.body()) {
                        lines = body;
                        Iterator<String> it = body.iterator();
                        while (!stopped && it.hasNext()) {
                            String data = parser.feed(it.next());
                            if (data == null) continue;
                            PlayerEvent ev = PlayerEvent.parse(data);
                            if (ev != null) listener.onEvent(ev);
                        }
                    } finally {
                        lines = null;
                    }
                    if (!stopped) listener.onConnection(false, "stream ended");
                }
            } catch (IOException | RuntimeException e) {
                if (!stopped) listener.onConnection(false, e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage()));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            if (stopped) return;
            try { Thread.sleep(backoff); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
            backoff = Math.min(backoff * 2, 15000);
        }
    }

    /** The only commands the plugin sends (the player's names, see PLAYER-API.md). */
    public static final java.util.Set<String> COMMANDS = java.util.Set.of(
            "play", "pause", "continue", "next", "prev", "next-chapter", "prev-chapter", "restart-chapter",
            "next-item", "prev-item", "goto", "discuss", "reload", "ask", "answer", "speed", "voice", "sound", "stop-answer");

    /** Sends one command without arguments. See {@link #command(String, com.google.gson.JsonObject)}. */
    static final java.util.regex.Pattern SOURCE = java.util.regex.Pattern.compile("[a-z][a-z0-9:-]{0,62}");

    public CompletableFuture<Integer> command(String cmd) { return command(cmd, null); }

    /**
     * Sends one player command with optional arguments ({@code args}, e.g. {"text": …} for ask). Completes with the
     * HTTP status, -1 on a transport failure, or -2 (nothing sent) for a command outside {@link #COMMANDS}.
     */
    public CompletableFuture<Integer> command(String cmd, com.google.gson.JsonObject args) { return command(cmd, args, null); }

    /** {@code source}: what the player records as the command's origin (e.g. on a question); null or malformed = "idea-plugin". */
    public CompletableFuture<Integer> command(String cmd, com.google.gson.JsonObject args, String source) {
        if (cmd == null || !COMMANDS.contains(cmd)) return CompletableFuture.completedFuture(-2);
        return http.sendAsync(commandRequest(cmd, args, source), HttpResponse.BodyHandlers.discarding())
                .thenApply(HttpResponse::statusCode)
                .exceptionally(e -> -1);
    }

    /**
     * As {@link #command(String, com.google.gson.JsonObject, String)}, with the player's reply: a refused command
     * answers HTTP 200 with {"ok": false, "error": …}. Completes with {ok, error?, httpStatus} and never fails.
     */
    public CompletableFuture<com.google.gson.JsonObject> commandReply(String cmd, com.google.gson.JsonObject args, String source) {
        if (cmd == null || !COMMANDS.contains(cmd)) return CompletableFuture.completedFuture(reply(-2, null));
        return http.sendAsync(commandRequest(cmd, args, source), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
                .thenApply(r -> reply(r.statusCode(), r.body()))
                .exceptionally(e -> reply(-1, null));
    }

    private static com.google.gson.JsonObject reply(int code, String body) {
        com.google.gson.JsonObject o = null;
        try { if (body != null) o = com.google.gson.JsonParser.parseString(body).getAsJsonObject(); } catch (RuntimeException ignored) { }
        if (o == null) o = new com.google.gson.JsonObject();
        // Accepted only on an explicit "ok": true (review R2-02 #3: an empty or broken reply is not an acceptance)
        com.google.gson.JsonElement said = o.get("ok");
        boolean parsed = said != null && said.isJsonPrimitive() && said.getAsJsonPrimitive().isBoolean();
        boolean ok = code >= 200 && code < 300 && parsed && said.getAsBoolean();
        o.addProperty("ok", ok);
        o.addProperty("httpStatus", code);
        if (!ok && !o.has("error"))
            o.addProperty("error", code == -1 ? "the player can't be reached" : code >= 200 && code < 300 ? "no valid reply from the player" : "HTTP " + code);
        return o;
    }

    private HttpRequest commandRequest(String cmd, com.google.gson.JsonObject args, String source) {
        com.google.gson.JsonObject body = new com.google.gson.JsonObject();
        body.addProperty("cmd", cmd);
        if (args != null) body.add("args", args);
        body.addProperty("source", source != null && SOURCE.matcher(source).matches() ? source : "idea-plugin");
        return HttpRequest.newBuilder(URI.create(baseUrl() + "api/cmd"))
                .timeout(Duration.ofSeconds(10))
                .header("X-Codewalk", "1").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build();
    }

    /** GETs a player resource (e.g. /diagram/x.svg) as text; null on failure. Blocking: call off the EDT. */
    public String getText(String path) {
        if (path == null || !path.startsWith("/") || path.contains("..")) return null;
        try {
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(baseUrl() + path.substring(1)))
                    .timeout(Duration.ofSeconds(10)).GET().build(), HttpResponse.BodyHandlers.ofString());
            return r.statusCode() == 200 ? r.body() : null;
        } catch (IOException | RuntimeException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    /** Builds a listener-less handle for tests. */
    public static PlayerClient forTest(int port, Consumer<PlayerEvent> events) {
        return new PlayerClient(port, new Listener() {
            @Override public void onEvent(PlayerEvent event) { events.accept(event); }
            @Override public void onConnection(boolean connected, String detail) {}
        });
    }
}
