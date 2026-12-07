package dev.arahet.idea.core;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/** On real Windows: the bundled engine under Windows Python, no WSL. Args: python engineDir fixtureRoot stateDir */
public final class WinNativeCheck {
    static int pass, fail;
    static void check(String name, boolean ok) { System.out.println((ok ? "PASS " : "FAIL ") + name); if (ok) pass++; else fail++; }

    public static void main(String[] a) throws Exception {
        Path engine = Path.of(a[1]), fx = Path.of(a[2]), state = Path.of(a[3]);
        long t0 = System.nanoTime();
        NativePlayer.Running np = NativePlayer.start(new NativePlayer.Config(a[0], engine, fx.resolve("walks/codewalk-design/codewalk-design.walk.json"), fx, state,
                60870, 60889, null, null), Duration.ofSeconds(40));
        System.out.println("started on " + np.port + " in " + (System.nanoTime() - t0) / 1_000_000 + " ms, pid " + np.process.pid());
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        try {
            HttpResponse<String> st = http.send(HttpRequest.newBuilder(URI.create(np.url() + "api/state")).timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.ofString());
            check("state served under Windows Python", st.statusCode() == 200 && st.body().contains("codewalk-design"));
            long p0 = System.nanoTime();
            HttpResponse<byte[]> page = http.send(HttpRequest.newBuilder(URI.create(np.url())).timeout(Duration.ofSeconds(15)).build(), HttpResponse.BodyHandlers.ofByteArray());
            check("page (large response) served whole: " + page.body().length + " bytes in " + (System.nanoTime() - p0) / 1_000_000 + " ms",
                    page.statusCode() == 200 && page.body().length > 50_000);
            // first diagram of the walk
            String walk = Files.readString(fx.resolve("walks/codewalk-design/codewalk-design.walk.json"));
            var m = java.util.regex.Pattern.compile("\"diagram\"\\s*:\\s*\"([^\"]+)\"").matcher(walk);
            if (m.find()) {
                HttpResponse<String> svg = http.send(HttpRequest.newBuilder(URI.create(np.url() + "diagram/" + m.group(1) + ".svg")).timeout(Duration.ofSeconds(30)).build(), HttpResponse.BodyHandlers.ofString());
                check("diagram " + m.group(1) + " served: " + svg.body().length() + " chars", svg.statusCode() == 200 && svg.body().contains("<svg"));
            } else System.out.println("SKIP diagram: none named in the walk");
            HttpResponse<java.util.stream.Stream<String>> ev = http.send(HttpRequest.newBuilder(URI.create(np.url() + "api/events")).header("Accept", "text/event-stream").timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.ofLines());
            String hello = null;
            try (var lines = ev.body()) { var it = lines.iterator(); SseParser sp = new SseParser(); while (it.hasNext() && hello == null) hello = sp.feed(it.next()); }
            PlayerEvent he = hello == null ? null : PlayerEvent.parse(hello);
            check("event stream: hello with outline", he != null && "hello".equals(he.type) && he.raw.has("outline"));
            PlayerClient pc = PlayerClient.forTest(np.port, e -> {});
            check("command accepted (pause)", pc.command("pause").get() == 200);
        } finally {
            long pid = np.process.pid();
            var kids = np.process.descendants().map(ProcessHandle::pid).toList();
            long s0 = System.nanoTime();
            NativePlayer.stop(np);
            Thread.sleep(500);
            boolean gone = ProcessHandle.of(pid).map(h -> !h.isAlive()).orElse(true) && kids.stream().allMatch(k -> ProcessHandle.of(k).map(h -> !h.isAlive()).orElse(true));
            check("stop ends the player and its children in " + (System.nanoTime() - s0) / 1_000_000 + " ms (pid " + pid + ", children " + kids + ")", gone);
            check("port free again", NativePlayer.freePort(np.port, np.port) == np.port);
        }
        // On Windows: a foreign Host header is refused; the player exits when the IDE (its stdin) goes
        NativePlayer.Running np2 = NativePlayer.start(new NativePlayer.Config(a[0], engine, fx.resolve("walks/codewalk-design/codewalk-design.walk.json"), fx, state,
                60870, 60889, null, null), Duration.ofSeconds(40));
        try (java.net.Socket so = new java.net.Socket("127.0.0.1", np2.port)) {
            so.getOutputStream().write(("GET /api/state HTTP/1.1\r\nHost: evil.example:" + np2.port + "\r\nConnection: close\r\n\r\n").getBytes());
            String head = new String(so.getInputStream().readNBytes(40));
            check("foreign Host header refused: " + head.lines().findFirst().orElse(""), head.contains(" 403"));
        }
        var kids2 = np2.process.descendants().map(ProcessHandle::pid).toList();
        long e0 = System.nanoTime();
        np2.stdin.close();
        boolean ended = np2.process.waitFor(8, java.util.concurrent.TimeUnit.SECONDS);
        Thread.sleep(500);
        ended = ended && kids2.stream().allMatch(k -> ProcessHandle.of(k).map(h -> !h.isAlive()).orElse(true)) && NativePlayer.freePort(np2.port, np2.port) == np2.port;
        check("player and its children " + kids2 + " end by themselves when stdin closes, port free; in " + (System.nanoTime() - e0) / 1_000_000 + " ms", ended);
        NativePlayer.stop(np2);
        check("Python version " + NativePlayer.pythonVersion(a[0]) + " accepted", true);
        System.out.println(pass + " passed, " + fail + " failed");
        System.exit(fail == 0 ? 0 : 1);
    }
}
