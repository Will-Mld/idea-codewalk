package dev.arahet.idea.core;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Runs the bundled Codewalk engine as a child process with a local Python (self-contained, no WSL).
 * The engine entry is {@code arahet_serve.py} (an optional wrapper script) when present, else {@code codewalk.py}.
 * Run state lives under {@code stateDir} (never in the project). The Azure key, when given, goes only into the
 * player's environment (CODEWALK_SPEECH_KEY, read by the plugin's engine copy): never into a file.
 * IDE-free; blocking: call off the EDT.
 */
public final class NativePlayer {
    public record Config(String python, Path engineDir, Path script, Path projectRoot, Path stateDir,
                         int portFrom, int portTo, String speechKey, String speechRegion, boolean sound) {
        public Config(String python, Path engineDir, Path script, Path projectRoot, Path stateDir, int portFrom, int portTo, String speechKey, String speechRegion) {
            this(python, engineDir, script, projectRoot, stateDir, portFrom, portTo, speechKey, speechRegion, true);
        }
    }

    /** The narration's audio cache of a project: the player fills it, an export takes recordings from it. */
    static Path audioCache(Path stateDir) { return stateDir.resolve("tts-cache"); }

    public static final class Running {
        public final Process process;
        public final int port;
        public final Path runDir;
        final Path keyFile;
        final OutputStream stdin;
        final boolean wrapper;                       // arahet_serve.py exits by itself when stdin closes
        Running(Process process, int port, Path runDir, Path keyFile, boolean wrapper) {
            this.process = process; this.port = port; this.runDir = runDir; this.keyFile = keyFile; this.stdin = process.getOutputStream(); this.wrapper = wrapper;
        }
        public String url() { return "http://127.0.0.1:" + port + "/"; }
        public boolean alive() { return process.isAlive(); }
    }

    private NativePlayer() {}

    /** The command line, without the environment (for tests and the log). */
    public static List<String> command(Config c, int port, Path runDir, Path positions) {
        Path engine = c.engineDir().toAbsolutePath();                  // the player runs in the project folder
        boolean wrapper = Files.isRegularFile(engine.resolve("arahet_serve.py"));
        // -E -s, not -I: isolated mode would drop the engine folder from sys.path (its sibling modules)
        List<String> cmd = new ArrayList<>(List.of(c.python(), "-X", "utf8", "-E", "-s", "-B",
                engine.resolve(wrapper ? "arahet_serve.py" : "codewalk.py").toString(), "serve",
                "--script", c.script().toString(), "--project-root", c.projectRoot().toString(), "--port", String.valueOf(port),
                "--run-dir", runDir.resolve("player").toString(), "--positions", positions.toString()));
        if (!wrapper) cmd.addAll(List.of("--no-ide", "--ide-start", "never", "--answerer", "off"));   // the wrapper adds these
        if (!c.sound()) cmd.addAll(List.of("--sound", "off"));
        return cmd;
    }

    /** The oldest Python the bundled engine supports. */
    public static final int MIN_PYTHON_MINOR = 10;

    /** "3.12" etc., or an IOException explaining what is wrong with this Python. Blocking (runs it, at most 15 s). */
    public static String pythonVersion(String python) throws IOException {
        Process p = new ProcessBuilder(python, "-E", "-s", "-c", "import sys; print('%d.%d' % sys.version_info[:2])").redirectErrorStream(true).start();
        p.getOutputStream().close();
        try {
            if (!p.waitFor(15, TimeUnit.SECONDS)) { p.destroyForcibly(); throw new IOException(python + " did not answer within 15 s"); }
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); p.destroyForcibly(); throw new IOException("interrupted"); }
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        var m = java.util.regex.Pattern.compile("^(\\d+)\\.(\\d+)$").matcher(out);
        if (!m.find()) throw new IOException(python + " is not a working Python (" + (out.isEmpty() ? "exit " + p.exitValue() : out.lines().findFirst().orElse("")) + ")");
        if (Integer.parseInt(m.group(1)) != 3 || Integer.parseInt(m.group(2)) < MIN_PYTHON_MINOR)
            throw new IOException("Python " + out + " at " + python + " is too old: 3." + MIN_PYTHON_MINOR + " or newer is needed");
        return out;
    }

    public static Running start(Config c, Duration readyTimeout) throws IOException {
        if (c.python() == null || c.python().isBlank()) throw new IOException("No Python found: install Python 3." + MIN_PYTHON_MINOR + " or newer, then Settings › Tools › Codewalk › Detect");
        if (!Files.isRegularFile(c.engineDir().resolve("codewalk.py"))) throw new IOException("Codewalk engine not found in " + c.engineDir());
        pythonVersion(c.python());                               // a clear message instead of a crash
        sweep(c.stateDir());                                   // review: players and key files left by a crash or kill
        IOException last = null;
        for (int attempt = 0, from = c.portFrom(); attempt < 3; attempt++) {   // another IDE took the port
            int port = freePort(from, c.portTo());
            if (port < 0) break;
            try { return startOn(c, port, readyTimeout); }
            catch (PortTaken e) { last = e; from = port + 1; }
        }
        throw last != null ? last : new IOException("No free port in " + c.portFrom() + "–" + c.portTo());
    }

    private static final class PortTaken extends IOException { PortTaken(String m) { super(m); } }

    private static Running startOn(Config c, int port, Duration readyTimeout) throws IOException {
        Path runDir = c.stateDir().resolve("runs").resolve("run-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS")));
        Path positions = c.stateDir().resolve("positions"), cache = audioCache(c.stateDir());
        Files.createDirectories(runDir.resolve("player"));
        Files.createDirectories(positions);
        Files.createDirectories(cache);
        boolean azure = c.speechKey() != null && !c.speechKey().isBlank();
        Files.writeString(runDir.resolve("consent.json"), "{\"azure\": " + azure + ", \"claude\": false}\n", StandardCharsets.UTF_8);
        Path keyFile = null;                                  // release 0.1.0: no key file any more (kept for old runs' sweep)
        ProcessBuilder pb = new ProcessBuilder(command(c, port, runDir, positions))
                .directory(c.projectRoot().toFile())
                .redirectErrorStream(true)
                .redirectOutput(runDir.resolve("player.out").toFile());
        Map<String, String> env = pb.environment();
        ProcessEnv.apply(env);
        for (String k : List.copyOf(env.keySet())) if (k.startsWith("CODEWALK_") || k.startsWith("SPEECH_")) env.remove(k);
        env.put("CODEWALK_KEY_FILE", runDir.resolve("no-key.env").toString());   // never the engine's default ~/.config file
        if (azure) {
            env.put("CODEWALK_SPEECH_KEY", c.speechKey().trim());
            env.put("CODEWALK_SPEECH_REGION", c.speechRegion() == null || c.speechRegion().isBlank() ? "westus2" : c.speechRegion().trim());
        }
        env.put("CODEWALK_CONSENT_FILE", runDir.resolve("consent.json").toString());
        env.put("CODEWALK_CACHE_DIR", cache.toString());
        env.put("CODEWALK_IDEA_LAUNCHER", "disabled");
        env.put("CODEWALK_PAGE", c.engineDir().resolve("page.html").toString());
        env.put("PYTHONIOENCODING", "utf-8");
        env.put("CODEWALK_EXIT_ON_STDIN_EOF", "1");            // the player ends when the IDE dies
        Process p;
        try { p = pb.start(); }
        catch (IOException e) {                                   // review P1: never leave the key behind
            if (keyFile != null) Files.deleteIfExists(keyFile);
            throw new IOException("Could not start " + c.python() + ": " + e.getMessage());
        }
        Running r = new Running(p, port, runDir, keyFile, true);  // closing stdin ends the player (engine watches it)
        writeOwner(r);
        long end = System.nanoTime() + readyTimeout.toNanos();
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        while (System.nanoTime() < end) {
            if (!p.isAlive()) {
                stop(r);
                String out = "";
                try { out = Files.readString(runDir.resolve("player.out")); } catch (IOException ignored) {}
                if (out.contains("Address already in use") || out.contains("10048") || out.contains("only one usage of each socket address"))
                    throw new PortTaken("port " + port + " was taken");
                throw new IOException("The player exited (code " + p.exitValue() + "); see " + runDir.resolve("player.out"));
            }
            try {
                HttpResponse<Void> res = http.send(HttpRequest.newBuilder(URI.create(r.url() + "api/state")).timeout(Duration.ofSeconds(2)).build(), HttpResponse.BodyHandlers.discarding());
                if (res.statusCode() == 200 && ours(r)) { writeOwner(r); return r; }   // review: not some other server on the port
            } catch (IOException ignored) {
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt(); stop(r); throw new IOException("interrupted");
            }
            try { Thread.sleep(250); } catch (InterruptedException e) { Thread.currentThread().interrupt(); stop(r); throw new IOException("interrupted"); }
        }
        stop(r);
        throw new IOException("The player didn't answer within " + readyTimeout.toSeconds() + " s; see " + runDir.resolve("player.out"));
    }

    /** Stops the player and its child processes; deletes the per-run key file. Safe to call twice. */
    public static void stop(Running r) {
        if (r == null) return;
        try { r.stdin.close(); } catch (IOException ignored) {}            // the wrapper exits when stdin closes
        if (r.wrapper) try { r.process.waitFor(2, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        if (r.process.isAlive()) {
            r.process.descendants().forEach(ProcessHandle::destroy);
            r.process.destroy();
            try { if (!r.process.waitFor(5, TimeUnit.SECONDS)) { r.process.descendants().forEach(ProcessHandle::destroyForcibly); r.process.destroyForcibly(); } }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); r.process.destroyForcibly(); }
        }
        if (r.keyFile != null) try { Files.deleteIfExists(r.keyFile); } catch (IOException ignored) {}
    }

    /** Stops at once without waiting (project close, IDE exit): kills the tree and deletes the key file. */
    public static void kill(Running r) {
        if (r == null) return;
        r.process.descendants().forEach(ProcessHandle::destroyForcibly);
        r.process.destroyForcibly();
        if (r.keyFile != null) try { Files.deleteIfExists(r.keyFile); } catch (IOException ignored) {}
    }

    /** True when the engine on the port is ours: its server.json names our process (or its child: launcher shims). */
    static boolean ours(Running r) {
        try {
            String sj = Files.readString(r.runDir.resolve("player").resolve("server.json"));
            var m = java.util.regex.Pattern.compile("\"pid\"\\s*:\\s*(\\d+)").matcher(sj);
            if (!m.find()) return false;
            long pid = Long.parseLong(m.group(1));
            return pid == r.process.pid() || r.process.descendants().anyMatch(h -> h.pid() == pid);
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /** owner.json: our process and its children, with start times, so a later start can stop them after a crash. */
    private static void writeOwner(Running r) {
        StringBuilder sb = new StringBuilder("{\"processes\": [");
        List<ProcessHandle> all = new ArrayList<>();
        all.add(r.process.toHandle());
        r.process.descendants().forEach(all::add);
        for (int i = 0; i < all.size(); i++) {
            ProcessHandle h = all.get(i);
            sb.append(i == 0 ? "" : ", ").append("{\"pid\": ").append(h.pid()).append(", \"started\": \"")
              .append(h.info().startInstant().map(Object::toString).orElse("")).append("\"}");
        }
        try { Files.writeString(r.runDir.resolve("owner.json"), sb.append("]}\n").toString(), StandardCharsets.UTF_8); } catch (IOException ignored) {}
    }

    /**
     * Cleans up after crashes: stops players recorded in earlier runs' owner.json that still run (same pid AND same
     * start time, so a reused pid is never touched), deletes any leftover key file, keeps the newest 20 run folders.
     */
    public static void sweep(Path stateDir) {
        Path runs = stateDir.resolve("runs");
        if (!Files.isDirectory(runs)) return;
        List<Path> dirs = new ArrayList<>();
        try (var s = Files.list(runs)) { s.filter(Files::isDirectory).forEach(dirs::add); } catch (IOException e) { return; }
        dirs.sort(java.util.Comparator.comparing((Path d) -> d.getFileName().toString()).reversed());
        var entry = java.util.regex.Pattern.compile("\"pid\"\\s*:\\s*(\\d+)\\s*,\\s*\"started\"\\s*:\\s*\"([^\"]*)\"");
        for (Path d : dirs) {
            try {
                Path owner = d.resolve("owner.json");
                if (Files.isRegularFile(owner)) {
                    var m = entry.matcher(Files.readString(owner));
                    while (m.find()) {
                        long pid = Long.parseLong(m.group(1));
                        String started = m.group(2);
                        if (started.isEmpty()) continue;
                        ProcessHandle.of(pid).filter(ProcessHandle::isAlive)
                                .filter(h -> started.equals(h.info().startInstant().map(Object::toString).orElse("")))
                                .ifPresent(ProcessHandle::destroyForcibly);
                    }
                }
                Files.deleteIfExists(d.resolve("speech.env"));
            } catch (IOException | RuntimeException ignored) {}
        }
        for (int i = 20; i < dirs.size(); i++) deleteTree(dirs.get(i));
    }

    private static void deleteTree(Path dir) {
        try (var s = Files.walk(dir)) {
            s.sorted(java.util.Comparator.reverseOrder()).forEach(f -> { try { Files.deleteIfExists(f); } catch (IOException ignored) {} });
        } catch (IOException ignored) {}
    }

    /** First port in the range that binds on 127.0.0.1 now; -1 if none. */
    public static int freePort(int from, int to) {
        for (int p = from; p <= to; p++) {
            try (ServerSocket s = new ServerSocket()) {
                s.setReuseAddress(false);
                s.bind(new InetSocketAddress("127.0.0.1", p));
                return p;
            } catch (IOException ignored) {}
        }
        return -1;
    }
}
