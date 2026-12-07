package dev.arahet.idea.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Answers a walk question with a local AI CLI: the Claude Code CLI or the Codex CLI.
 * Quick answers run one fresh, read-only turn; "Go deeper" resumes the configured T2 session. The prompt goes in
 * on stdin (no Windows quoting or length issues). IDE-free; blocking: call off the EDT.
 */
public final class AnswerCli {
    public enum Kind { CLAUDE, CODEX }

    /**
     * session == null: a fresh quick turn; otherwise resume that session (T2).
     * {@code codexApp}: the Codex app's background service ("unix://…/app-server-control.sock"); a Codex T2 then runs as
     * a turn of the live session through it, as the app itself does.
     * {@code wslDistro}: run Claude inside that WSL distribution (a T2 session made by Claude in WSL).
     */
    public record Request(Kind kind, String exe, String model, String effort, Path workDir, String prompt, String session, Duration timeout,
                          String codexApp, String wslDistro, boolean ownSession) {
        public Request(Kind kind, String exe, String model, String effort, Path workDir, String prompt, String session, Duration timeout) {
            this(kind, exe, model, effort, workDir, prompt, session, timeout, null, null, false);
        }
        public Request(Kind kind, String exe, String model, String effort, Path workDir, String prompt, String session, Duration timeout,
                       String codexApp, String wslDistro) {
            this(kind, exe, model, effort, workDir, prompt, session, timeout, codexApp, wslDistro, false);
        }
        Request direct() { return new Request(kind, exe, model, effort, workDir, prompt, session, timeout, null, wslDistro, ownSession); }
    }

    /** A primed quick-answer session: its id, or why it couldn't be made. */
    public record Primed(String threadId, String error, long ms) {}

    /**
     * Starts the quick-answer session for a project (Codex): one read-only turn that reads the project overview and
     * answers READY. Run directly, not through the Codex app, because only a new local session can be made read-only in
     * the project folder; later turns may go through the app and keep that sandbox (a write was blocked).
     */
    public static Primed primeCodex(String exe, String model, String effort, Path workDir, String prompt, Duration timeout) {
        long t0 = System.nanoTime();
        List<String> cmd = new ArrayList<>();
        String lower = exe.toLowerCase(Locale.ROOT);
        boolean viaCmd = lower.endsWith(".cmd") || lower.endsWith(".bat");
        if (viaCmd) { cmd.add("cmd.exe"); cmd.add("/c"); }
        cmd.add(exe);
        cmd.addAll(List.of("exec", "--json", "--skip-git-repo-check", "-s", "read-only", "-C", workDir.toString()));
        if (notBlank(model)) cmd.addAll(List.of("-m", model.trim()));
        if (notBlank(effort)) cmd.addAll(List.of("-c", "model_reasoning_effort=" + effort.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z]", "")));
        cmd.add("-");
        Process p = null;
        try {
            if (viaCmd) checkCmdSafe(cmd);
            ProcessBuilder pb = new ProcessBuilder(cmd);
            ProcessEnv.apply(pb.environment(), exe);
            pb.directory(workDir.toFile());
            p = pb.start();
            try (OutputStream in = p.getOutputStream()) { in.write(prompt.getBytes(StandardCharsets.UTF_8)); }
            ByteArrayOutputStream so = new ByteArrayOutputStream(), se = new ByteArrayOutputStream();
            Thread a = pump(p.getInputStream(), so), b = pump(p.getErrorStream(), se);
            if (!p.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) { kill(p); return new Primed(null, "no reply within " + timeout.toSeconds() + " s", ms(t0)); }
            a.join(2000); b.join(2000);
            String id = threadIdFromJson(so.toString(StandardCharsets.UTF_8));
            if (p.exitValue() != 0 || id == null) {
                String err = se.toString(StandardCharsets.UTF_8).strip();
                return new Primed(null, "exit " + p.exitValue() + (err.isEmpty() ? "" : ": " + tail(err, 300)), ms(t0));
            }
            return new Primed(id, null, ms(t0));
        } catch (IOException | IllegalArgumentException e) {
            return new Primed(null, e.getMessage(), ms(t0));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Primed(null, "cancelled", ms(t0));
        } finally {
            if (p != null && p.isAlive()) kill(p);
        }
    }

    private static final java.util.regex.Pattern THREAD_STARTED =
            java.util.regex.Pattern.compile("\"type\"\\s*:\\s*\"thread\\.started\"[^}]*?\"thread_id\"\\s*:\\s*\"([0-9a-fA-F-]{36})\"");

    /** The session id from codex exec --json output ({"type":"thread.started","thread_id":"…"}). */
    static String threadIdFromJson(String jsonl) {
        java.util.regex.Matcher m = THREAD_STARTED.matcher(jsonl);
        return m.find() ? m.group(1) : null;
    }
    /** {@code via}: how the answer was reached, e.g. "via the Codex app" (empty for a plain run). */
    public record Result(boolean ok, String text, String error, long ms, String via) {
        Result(boolean ok, String text, String error, long ms) { this(ok, text, error, ms, ""); }
    }

    /** The Codex app's background service address, if the app's control socket exists (CODEX_HOME or ~/.codex). */
    public static String codexAppAddress(String codexHome, String userHome) {
        Path home = codexHome != null && !codexHome.isBlank() ? Path.of(codexHome) : userHome == null ? null : Path.of(userHome, ".codex");
        if (home == null) return null;
        Path sock = home.resolve("app-server-control").resolve("app-server-control.sock");
        return Files.exists(sock) ? "unix://" + sock : null;
    }

    private static final java.util.regex.Pattern WSL_ARG = java.util.regex.Pattern.compile("[^\\s'\"`$;&|<>()\\\\]+");
    private static final java.util.regex.Pattern DISTRO = java.util.regex.Pattern.compile("[A-Za-z0-9._-]{1,64}");

    private AnswerCli() {}

    /** The command line for a request; {@code outFile} receives Codex's last message. */
    public static List<String> command(Request r, Path outFile) {
        List<String> cmd = new ArrayList<>();
        String exe = r.exe();
        String lower = exe.toLowerCase(Locale.ROOT);
        boolean wsl = r.kind() == Kind.CLAUDE && notBlank(r.wslDistro());
        boolean viaCmd = !wsl && (lower.endsWith(".cmd") || lower.endsWith(".bat"));
        if (wsl) {
            // Claude inside WSL: wsl.exe starts bash as a login shell (for the user's PATH) and hands it the arguments
            // as argv; "set -f" turns off globbing, and every argument is checked to hold no spaces or shell characters.
            if (!DISTRO.matcher(r.wslDistro().trim()).matches()) throw new IllegalArgumentException("\"" + r.wslDistro() + "\" is not a WSL distribution name");
            cmd.addAll(List.of(wslExe(), "-d", r.wslDistro().trim()));
            if (r.workDir() != null) cmd.addAll(List.of("--cd", r.workDir().toString()));
            cmd.addAll(List.of("--exec", "bash", "-lc", "set -f; exec claude $@", "bash"));
        } else {
            if (viaCmd) { cmd.add("cmd.exe"); cmd.add("/c"); }
            cmd.add(exe);
        }
        int first = cmd.size();
        boolean resume = r.session() != null && !r.session().isBlank();
        if (r.kind() == Kind.CLAUDE) {
            cmd.addAll(List.of("-p", "--output-format", "text"));
            if (notBlank(r.model())) cmd.addAll(List.of("--model", r.model().trim()));
            // --fork-session: the answer goes into a copy, never into the session itself, which may be live in another
            // window (the T2 was a running Claude Code session); the copy keeps all of the session's context.
            if (resume) cmd.addAll(List.of("--resume", r.session().trim(), "--fork-session"));
            // read-only tools only, also when resuming the user's session; quick answers ignore the
            // project's own Claude settings and MCP servers (#8: an opened repository is not trusted by the CLI)
            cmd.addAll(List.of("--tools", "Read,Grep,Glob", "--allowedTools", "Read,Grep,Glob"));
            if (!resume) cmd.addAll(List.of("--strict-mcp-config", "--setting-sources", "user"));
        } else {
            cmd.add("exec");
            if (resume) cmd.addAll(List.of("resume", r.session().trim()));
            cmd.add("--skip-git-repo-check");
            boolean app = resume && notBlank(r.codexApp());
            if (app) {
                // A turn of the live session, run by the Codex app's service: no second writer, so no "thread-store
                // conflict". For the user's own session, model, effort and permissions stay the session's (overrides
                // would change it for later turns too); the prompt asks it not to change files. For the plugin's own
                // quick-answer session, model and effort are set (it keeps its read-only sandbox).
                cmd.addAll(List.of("--remote", r.codexApp().trim()));
                if (r.ownSession()) {
                    if (notBlank(r.model())) cmd.addAll(List.of("-m", r.model().trim()));
                    if (notBlank(r.effort())) cmd.addAll(List.of("-c", "model_reasoning_effort=" + r.effort().trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z]", "")));
                }
            } else {
                if (!resume) cmd.addAll(List.of("-s", "read-only", "-C", r.workDir().toString(), "--ephemeral"));
                else cmd.addAll(List.of("-c", "sandbox_mode=read-only"));              // Go deeper reads only
                if (notBlank(r.model())) cmd.addAll(List.of("-m", r.model().trim()));
                // no quotes: Codex takes a value that isn't TOML as a plain string, and quotes can't pass cmd.exe safely (#3)
                if (notBlank(r.effort())) cmd.addAll(List.of("-c", "model_reasoning_effort=" + r.effort().trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z]", "")));
            }
            cmd.addAll(List.of("-o", outFile.toString(), "-"));
        }
        if (viaCmd) checkCmdSafe(cmd);
        if (wsl) for (int i = first; i < cmd.size(); i++)
            if (!WSL_ARG.matcher(cmd.get(i)).matches()) throw new IllegalArgumentException("\"" + cmd.get(i) + "\" can't be passed safely to Claude in WSL");
        return cmd;
    }

    private static final java.util.regex.Pattern CMD_UNSAFE = java.util.regex.Pattern.compile("[\"%!^&|<>\\p{Cntrl}]");

    /**
     * Arguments of a .cmd/.bat CLI are parsed again by cmd.exe, where &amp; | &lt; &gt; ^ % ! and " change the meaning
     * (review: a session name like "x&amp;calc" would run calc). Those characters are refused; spaces, accents and
     * brackets are fine (Java quotes such arguments). The prompt goes on stdin and is never parsed by cmd.exe.
     */
    static void checkCmdSafe(List<String> cmd) {
        for (int i = 3; i < cmd.size(); i++)
            if (cmd.get(i).isEmpty() || CMD_UNSAFE.matcher(cmd.get(i)).find())
                throw new IllegalArgumentException("\"" + cmd.get(i) + "\" can't be passed safely to a .cmd program: avoid \" % ! ^ & | < >");
    }

    static String wslExe() {
        String test = System.getProperty("codewalk.wslExe");     // the isolated onboarding test's stand-in, never set otherwise
        if (test != null && !test.isBlank()) return test;
        String root = System.getenv("SystemRoot");
        if (root != null && Files.isRegularFile(Path.of(root, "System32", "wsl.exe"))) return Path.of(root, "System32", "wsl.exe").toString();
        return "wsl.exe";
    }

    /**
     * Runs the request. A Codex T2 goes through the Codex app when its service is there; if that can't connect (the
     * app is closed, an old socket file), the session is resumed directly instead.
     */
    public static Result run(Request r) {
        boolean app = r.kind() == Kind.CODEX && r.session() != null && !r.session().isBlank() && notBlank(r.codexApp());
        if (!app) return runOnce(r);
        Result viaApp = runOnce(r);
        if (viaApp.ok()) return new Result(true, viaApp.text(), null, viaApp.ms(), "via the Codex app");
        if (viaApp.ms() > 30_000 || "cancelled".equals(viaApp.error())) return viaApp;   // it ran and failed: don't run twice
        Result direct = runOnce(r.direct());
        if (direct.ok()) return direct;
        return new Result(false, null, "through the Codex app: " + viaApp.error() + "; directly: " + direct.error(), viaApp.ms() + direct.ms());
    }

    private static Result runOnce(Request r) {
        long t0 = System.nanoTime();
        Path out = null;
        Process p = null;
        boolean inWsl = r.kind() == Kind.CLAUDE && notBlank(r.wslDistro());
        try {
            if (inWsl) {                                          // a mistyped distro: say so, with the installed ones
                List<String> installed = Wsl.installed(15);
                String why = installed == null ? null : Wsl.problem(r.wslDistro(), installed);
                if (why != null) return new Result(false, null, why, ms(t0));
            }
            out = Files.createTempFile("arahet-answer-", ".txt");
            ProcessBuilder pb = new ProcessBuilder(command(r, out)).redirectErrorStream(false);
            if (inWsl) pb.environment().put("WSL_UTF8", "1");      // wsl.exe's own messages in UTF-8, not UTF-16
            else ProcessEnv.apply(pb.environment(), r.exe());
            if (r.workDir() != null) pb.directory(r.workDir().toFile());
            p = pb.start();
            try (OutputStream in = p.getOutputStream()) { in.write(r.prompt().getBytes(StandardCharsets.UTF_8)); }
            catch (IOException e) { kill(p); throw e; }
            ByteArrayOutputStream so = new ByteArrayOutputStream(), se = new ByteArrayOutputStream();
            Thread a = pump(p.getInputStream(), so), b = pump(p.getErrorStream(), se);
            if (!p.waitFor(r.timeout().toMillis(), TimeUnit.MILLISECONDS)) {
                kill(p);
                return new Result(false, null, "no answer within " + r.timeout().toSeconds() + " s", ms(t0));
            }
            a.join(2000); b.join(2000);
            String stdout = inWsl ? Wsl.decode(so.toByteArray()) : so.toString(StandardCharsets.UTF_8);
            String text = r.kind() == Kind.CODEX ? Files.readString(out, StandardCharsets.UTF_8) : stdout;
            text = text == null ? "" : text.strip();
            if (p.exitValue() != 0 || text.isEmpty()) {
                String err = (inWsl ? Wsl.decode(se.toByteArray()) : se.toString(StandardCharsets.UTF_8)).strip();
                if (err.isEmpty()) err = stdout.strip();     // Claude prints e.g. "Credit balance is too low" on stdout; wsl.exe its errors
                return new Result(false, null, "exit " + p.exitValue() + (err.isEmpty() ? "" : ": " + tail(err, 300)), ms(t0));
            }
            return new Result(true, text, null, ms(t0));
        } catch (IOException | IllegalArgumentException e) {
            return new Result(false, null, e.getMessage(), ms(t0));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (p != null) kill(p);
            return new Result(false, null, "cancelled", ms(t0));
        } finally {
            if (p != null && p.isAlive()) kill(p);                // never leave a CLI behind
            if (out != null) try { Files.deleteIfExists(out); } catch (IOException ignored) {}
        }
    }

    /** A question for the primed quick-answer session (it already holds the project overview). */
    public static String primedPrompt(String question, String phraseText, String codeRef, String codeExcerpt) {
        StringBuilder s = new StringBuilder();
        s.append("Quick question while listening. Answer briefly (2-5 sentences, plain text, no markdown) from the project overview at the start ")
         .append("of this conversation, the narration and the excerpt below. Open at most one more file, and only if the answer depends on it. ")
         .append("If you still can't answer, say so in one sentence and suggest \"Go deeper\". Refer to code as file:line. Do not change any files.\n\n");
        if (notBlank(phraseText)) s.append("Narrated phrase: ").append(phraseText.strip()).append("\n");
        if (notBlank(codeRef)) s.append("Code shown: ").append(codeRef).append("\n");
        if (notBlank(codeExcerpt)) s.append("```\n").append(codeExcerpt.strip()).append("\n```\n");
        s.append("\nQuestion: ").append(question.strip()).append("\n");
        return s.toString();
    }

    /** The prompt for a walk question: the question, the narrated phrase and its code excerpt. */
    public static String prompt(String question, String phraseText, String codeRef, String codeExcerpt, boolean deeper) {
        StringBuilder s = new StringBuilder();
        s.append("You answer a question asked while listening to a narrated code walkthrough (Codewalk).\n");
        s.append(deeper ? "This is a 'go deeper' request: give a thorough but focused answer. Do not change any files.\n"
                        : "Answer briefly (2-5 sentences, plain text, no markdown). This is a quick answer while the listener waits: answer only from "
                        + "the narration and the code excerpt below, without running commands or opening files. If they are not enough, say so in one "
                        + "sentence and suggest \"Go deeper\". Do not change any files.\n");
        s.append("Refer to code as file:line where it helps. If the code does not show the answer, say so rather than guess.\n\n");
        if (notBlank(phraseText)) s.append("Narrated phrase: ").append(phraseText.strip()).append("\n");
        if (notBlank(codeRef)) s.append("Code shown: ").append(codeRef).append("\n");
        if (notBlank(codeExcerpt)) s.append("```\n").append(codeExcerpt.strip()).append("\n```\n");
        s.append("\nQuestion: ").append(question.strip()).append("\n");
        return s.toString();
    }

    private static boolean notBlank(String s) { return s != null && !s.isBlank(); }
    private static long ms(long t0) { return (System.nanoTime() - t0) / 1_000_000; }
    private static String tail(String s, int n) { return s.length() <= n ? s : "…" + s.substring(s.length() - n); }
    private static void kill(Process p) { p.descendants().forEach(ProcessHandle::destroyForcibly); p.destroyForcibly(); }
    private static Thread pump(InputStream in, ByteArrayOutputStream sink) {
        Thread t = new Thread(() -> { try (in) { in.transferTo(sink); } catch (IOException ignored) {} }, "arahet-answer-io");
        t.setDaemon(true); t.start(); return t;
    }
}
