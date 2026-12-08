package dev.arahet.idea.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Writes a new walk for the open project with a local agent CLI (Codex or Claude), from Codewalk's default creation
 * prompt ({@code prompts/create-walk.md}, bundled) or from the user's own prompt files. Fills the prompt for this
 * machine (paths, the Windows Python validate command, PlantUML through IDEA's Java), adds the accuracy rules and an
 * "unattended run" block, and runs the CLI with output to a log file. IDE-free; blocking parts: call off the EDT.
 */
public final class WalkGenerator {
    /** What the prompt is filled with. plantumlJar/java may be null (no PlantUML here). */
    public record Spec(String projectRoot, String engineDir, String python, String walkName, String purpose, String depth,
                       String plan, String java, String plantumlJar) {}

    private WalkGenerator() {}

    /** A safe folder/file name for a walk: lower case, a-z 0-9 and '-', 2–48 characters. */
    public static String slug(String name) {
        String s = name == null ? "" : name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        if (s.length() > 48) s = s.substring(0, 48).replaceAll("-+$", "");
        return s.length() < 2 ? "walk" : s;
    }

    /** The prompt part of create-walk.md: everything after its first "---" line. */
    public static String body(String createWalkMd) {
        int i = createWalkMd.indexOf("\n---\n");
        if (i < 0) i = createWalkMd.indexOf("\r\n---\r\n");
        return (i < 0 ? createWalkMd : createWalkMd.substring(createWalkMd.indexOf('\n', i + 1) + 1)).replace("\r\n", "\n").strip();
    }

    /** The default plan (the numbered list under "**Plan**"), for the dialog to show and edit. */
    public static String defaultPlan(String createWalkMd) {
        Matcher m = Pattern.compile("\\*\\*Plan\\*\\*[^\\n]*\\n((?:\\d+\\..*\\n?)+)").matcher(createWalkMd.replace("\r\n", "\n"));
        return m.find() ? m.group(1).strip() : "";
    }

    /**
     * Builds the full prompt. {@code template} is create-walk.md (default) or a user prompt; both get the same
     * placeholders filled. The default template's purpose, depth and plan are replaced by the spec's.
     */
    public static String prompt(String template, boolean isDefault, String addendum, Spec s) { return prompt(template, isDefault, addendum, s, true); }

    /** Used when the dialog's field is left blank (default prompt only; a user prompt keeps its own words). */
    public static final String DEFAULT_PURPOSE = "A developer new to this project: understand what it does, how it is built and run, and where to start reading.";
    public static final String DEFAULT_DEPTH = "About 15 minutes; every main module, smaller parts only briefly.";

    private static boolean blank(String v) { return v == null || v.isBlank(); }

    /** {@code canRun} false: the agent has no shell (Claude generation); the plugin renders and validates afterwards. */
    public static String prompt(String template, boolean isDefault, String addendum, Spec s, boolean canRun) {
        String p = isDefault ? body(template) : template.replace("\r\n", "\n").strip();
        Path engine = Path.of(s.engineDir());
        String walkFile = "walks/" + s.walkName() + "/" + s.walkName() + ".walk.json";
        String py = quote(s.python()) + " " + quote(engine.resolve("codewalk.py").toString());
        if (isDefault) {
            p = p.replaceAll("`<who will listen[^`]*>`", java.util.regex.Matcher.quoteReplacement(blank(s.purpose()) ? DEFAULT_PURPOSE : s.purpose().strip()));
            p = p.replaceAll("`<for example:[^`]*>`", java.util.regex.Matcher.quoteReplacement(blank(s.depth()) ? DEFAULT_DEPTH : s.depth().strip()));
            if (s.plan() != null && !s.plan().isBlank())
                p = p.replaceFirst("(\\*\\*Plan\\*\\*[^\\n]*\\n)(?:\\d+\\..*\\n?)+", java.util.regex.Matcher.quoteReplacement("**Plan** (one chapter per part):\n" + s.plan().strip() + "\n"));
            p = p.replace("a complete example is\n  `walks/marketstore/marketstore.walk.json`", "a complete example is\n  `" + engine.resolve("examples").resolve("codewalk-design.walk.json") + "`");
            p = p.replace("a complete example is `walks/marketstore/marketstore.walk.json`", "a complete example is `" + engine.resolve("examples").resolve("codewalk-design.walk.json") + "`");
        }
        if (!isDefault) {
            // A user prompt: fill <purpose> / <depth> where it asks for them; otherwise add what the dialog says, if anything.
            StringBuilder extra = new StringBuilder();
            if (p.contains("<purpose>")) p = p.replace("<purpose>", blank(s.purpose()) ? DEFAULT_PURPOSE : s.purpose().strip());
            else if (!blank(s.purpose())) extra.append("- Purpose and audience: ").append(s.purpose().strip()).append("\n");
            if (p.contains("<depth>")) p = p.replace("<depth>", blank(s.depth()) ? DEFAULT_DEPTH : s.depth().strip());
            else if (!blank(s.depth())) extra.append("- Depth and length: ").append(s.depth().strip()).append("\n");
            if (extra.length() > 0) p += "\n\n## From the person who asked for this walk\n" + extra;
        }
        p = p.replace("`<project path>`", "`" + s.projectRoot() + "`").replace("<project path>", s.projectRoot())
             .replace("`<codewalk path>`", "`" + s.engineDir() + "`").replace("<codewalk path>", s.engineDir())
             .replace("walks/<name>/<name>.walk.json", walkFile).replace("walks/<name>/", "walks/" + s.walkName() + "/")
             .replace("<name>", s.walkName())
             .replace("python3 codewalk.py", py)
             .replace("in `prompts/accuracy-addendum.md` (attach that text to this request)", "at the end of this prompt")
             .replace("`prompts/accuracy-addendum.md`", "the accuracy rules below")
             .replace("`prompts/review-walk.md`", "`" + engine.resolve("prompts").resolve("review-walk.md") + "`")
             .replace("`prompts/discuss-and-amend.md`", "`" + engine.resolve("prompts").resolve("discuss-and-amend.md") + "`");
        String render = s.plantumlJar() == null || s.java() == null
                ? "PlantUML is not available on this machine: write the .puml sources, leave `svg` out of `diagrams`, and say so in your report."
                : "Render diagrams with: " + call(quote(s.java()) + " " + RENDER_OPTIONS + " -jar " + quote(s.plantumlJar())
                  + " -tsvg -o svg walks/" + s.walkName() + "/assets/*.puml") + "  (run it in the project root).";
        p = p.replace("(`java -jar plantuml.jar -tsvg -o svg assets/*.puml`)", "(see \"This machine\" below)");
        StringBuilder out = new StringBuilder(p).append("\n\n---\n\n## This machine (filled in by Codewalk)\n")
                .append("- Project root (your working folder): `").append(s.projectRoot()).append("`\n")
                .append("- Codewalk engine (read-only; read `walk_schema.py` for the exact format): `").append(s.engineDir()).append("`\n")
                .append("- Write the walk to `").append(walkFile).append("` and its diagrams to `walks/").append(s.walkName()).append("/assets/`.\n");
        if (canRun) out.append("- Validate with: ").append(call(py + " validate --script " + quote(walkFile) + " --project-root " + quote(s.projectRoot()))).append("\n")
                .append("- ").append(render).append("\n")
                .append(WINDOWS ? "- Windows: use the commands above as they are (PowerShell: keep the leading `&`); there is no `python3`, `java` or WSL on the PATH.\n\n" : "\n");
        else out.append("- **This run has no shell: you cannot run any command.** Skip every step that runs one (validate, render, outline). ")
                .append("Write the walk JSON and the PlantUML sources (`walks/").append(s.walkName()).append("/assets/<diagram>.puml`); in `diagrams`, set `svg` to ")
                .append("`assets/svg/<diagram>.svg`. The IDE renders the diagrams and validates the walk after you finish, so follow `walk_schema.py` exactly.\n\n");
        out
                .append("## Unattended run\nNobody can answer questions or approve steps during this run. Do every step yourself, ")
                .append("including the independent review (re-read the walk against the code as a reviewer would) and fixing its findings. ")
                .append("Do not play or serve the walk; the user plays it in the IDE. Change nothing outside `walks/").append(s.walkName()).append("/`. ")
                .append("End with a short report: the walk file, the validation result, the number of chapters and phrases, and what you did not verify.\n");
        if (addendum != null && !addendum.isBlank()) out.append("\n---\n\n## Accuracy rules (prompts/accuracy-addendum.md)\n\n")
                .append(addendum.replace("\r\n", "\n").strip().replace("walks/<name>/", "walks/" + s.walkName() + "/").replace("<name>", s.walkName())
                        .replace("<project path>", s.projectRoot()).replace("python3 codewalk.py", py)).append("\n");
        return out.toString();
    }

    /** The CLI command line; the prompt goes in on stdin. {@code lastMessage} receives Codex's final report. */
    public static List<String> command(AnswerCli.Kind kind, String exe, String model, String effort, Path project, Path lastMessage) {
        List<String> cmd = new ArrayList<>();
        String lower = exe.toLowerCase(Locale.ROOT);
        boolean viaCmd = lower.endsWith(".cmd") || lower.endsWith(".bat");
        if (viaCmd) cmd.addAll(AnswerCli.CMD_PREFIX);
        cmd.add(exe);
        if (kind == AnswerCli.Kind.CLAUDE) {
            // review P1: no shell for Claude; acceptEdits keeps its writes inside the working folder (the project)
            cmd.addAll(List.of("-p", "--output-format", "text", "--permission-mode", "acceptEdits",
                    "--tools", "Read,Grep,Glob,Write,Edit", "--allowedTools", "Read,Grep,Glob,Write,Edit",
                    "--strict-mcp-config", "--setting-sources", "user"));      // not the repository's own hooks or MCP servers
            if (model != null && !model.isBlank()) cmd.addAll(List.of("--model", model.trim()));
        } else {
            cmd.addAll(List.of("exec", "--skip-git-repo-check", "-s", "workspace-write", "-C", project.toString()));
            if (model != null && !model.isBlank()) cmd.addAll(List.of("-m", model.trim()));
            if (effort != null && !effort.isBlank()) cmd.addAll(List.of("-c", "model_reasoning_effort=" + effort.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z]", "")));
            cmd.addAll(List.of("-o", lastMessage.toString(), "-"));
        }
        if (viaCmd) AnswerCli.checkCmdSafe(cmd);
        return cmd;
    }

    /** Starts the CLI in the project folder; output goes to {@code log}. The caller waits, cancels and reads the log. */
    public static Process start(List<String> command, Path project, String prompt, Path log) throws IOException {
        Files.createDirectories(log.getParent());
        ProcessBuilder pb = new ProcessBuilder(command).directory(project.toFile()).redirectErrorStream(true).redirectOutput(log.toFile());
        ProcessEnv.apply(pb.environment(), command.get(AnswerCli.exeIndex(command)));
        Process p = pb.start();
        try (var in = p.getOutputStream()) { in.write(prompt.getBytes(StandardCharsets.UTF_8)); }
        catch (IOException e) { p.descendants().forEach(ProcessHandle::destroyForcibly); p.destroyForcibly(); throw e; }
        return p;
    }

    /** Runs Codewalk's validator on the new walk; returns [ok, output]. Blocking (up to 60 s). */
    public static String[] validate(String python, Path engineDir, Path walkFile, Path projectRoot) {
        Path out = null;
        try {
            out = Files.createTempFile("arahet-validate-", ".txt");
            Process p = new ProcessBuilder(python, "-X", "utf8", "-E", "-s", "-B", engineDir.resolve("codewalk.py").toString(), "validate",
                    "--script", walkFile.toString(), "--project-root", projectRoot.toString())
                    .redirectErrorStream(true).redirectOutput(out.toFile()).start();       // review: a file, so the timeout works
            p.getOutputStream().close();
            if (!p.waitFor(60, java.util.concurrent.TimeUnit.SECONDS)) { p.descendants().forEach(ProcessHandle::destroyForcibly); p.destroyForcibly(); return new String[]{"false", "validation timed out"}; }
            String text = Files.readString(out, StandardCharsets.UTF_8).strip();
            return new String[]{String.valueOf(p.exitValue() == 0 && !text.contains("\"FAIL\"")), text};
        } catch (IOException e) {
            return new String[]{"false", e.getMessage()};
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new String[]{"false", "interrupted"};
        } finally {
            if (out != null) try { Files.deleteIfExists(out); } catch (IOException ignored) {}
        }
    }

    /** The outcome of {@link #render}: ok is false when PlantUML could not draw every diagram; text is a short note. */
    public record Rendered(boolean ok, String text) {}

    /**
     * Renders every PlantUML source of the walk (assets/*.puml) to assets/svg/ with IDEA's Java and a PlantUML jar, also
     * those the agent drew itself: for a broken diagram (or a refused include) PlantUML still writes an SVG, which shows
     * the error, and exits 200. Such a walk would validate, so that is not ok. Blocking (up to 3 min). -Xms64m: Java
     * would otherwise commit 1/64 of the RAM at start (512 MB on a 32 GB machine, refused where memory is capped).
     */
    public static Rendered render(String javaExe, String plantumlJar, Path walkDir) {
        Path assets = walkDir.resolve("assets");
        if (javaExe == null || plantumlJar == null) return new Rendered(true, "no PlantUML here: diagrams not rendered");
        List<String> todo = new ArrayList<>();
        try (var s = Files.list(assets)) {
            for (Path f : (Iterable<Path>) s::iterator) if (f.getFileName().toString().endsWith(".puml")) todo.add(f.toString());
        } catch (IOException e) { return new Rendered(true, "no diagram sources"); }
        if (todo.isEmpty()) return new Rendered(true, "no diagram sources");
        java.util.Collections.sort(todo);
        // SANDBOX: the agent-written diagrams may not include local files or URLs (PlantUML's own library still works)
        List<String> cmd = new ArrayList<>(List.of(javaExe, "-Xms64m", "-Xmx512m", "-Djava.awt.headless=true", "-DPLANTUML_SECURITY_PROFILE=SANDBOX",
                "-jar", plantumlJar, "-tsvg", "-o", "svg"));
        cmd.addAll(todo);
        Path out = null;
        try {
            out = Files.createTempFile("codewalk-plantuml-", ".txt");   // a file, not a pipe: PlantUML never waits on us
            Process p = new ProcessBuilder(cmd).directory(assets.toFile()).redirectErrorStream(true).redirectOutput(out.toFile()).start();
            p.getOutputStream().close();
            if (!p.waitFor(3, java.util.concurrent.TimeUnit.MINUTES)) { p.destroyForcibly(); return new Rendered(false, "rendering timed out"); }
            if (p.exitValue() == 0) return new Rendered(true, "rendered " + todo.size() + " diagram(s)");
            return new Rendered(false, plantumlErrors(new String(Files.readAllBytes(out), StandardCharsets.UTF_8), p.exitValue()));
        } catch (IOException e) {
            return new Rendered(false, "rendering failed: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Rendered(false, "rendering interrupted");
        } finally {
            if (out != null) try { Files.deleteIfExists(out); } catch (IOException ignored) { }
        }
    }

    /** PlantUML prints "Error line 3 in file: <path>" for each diagram it could not draw. */
    static String plantumlErrors(String output, int exit) {
        List<String> bad = new ArrayList<>();
        Matcher m = Pattern.compile("Error line (\\d+) in file: (.+)").matcher(output);
        while (m.find()) {
            String f = m.group(2).strip();
            bad.add(f.substring(Math.max(f.lastIndexOf('/'), f.lastIndexOf('\\')) + 1) + " (line " + m.group(1) + ")");
        }
        return bad.isEmpty() ? "PlantUML could not draw every diagram (exit " + exit + ")" : "PlantUML found errors in " + String.join(", ", bad);
    }

    private static String quote(String s) { return s.contains(" ") ? "\"" + s + "\"" : s; }

    /**
     * The Java options in the agent's own PlantUML command, quoted: Windows PowerShell (where Codex runs commands) splits
     * an unquoted -Djava.awt.headless=true at the first dot ("Could not find or load main class .awt.headless=true").
     * Quotes are fine in PowerShell, cmd.exe and sh. SANDBOX as in render(): no local includes or URLs (review F2).
     */
    static final String RENDER_OPTIONS = "\"-Djava.awt.headless=true\" \"-DPLANTUML_SECURITY_PROFILE=SANDBOX\"";

    static final boolean WINDOWS = java.io.File.separatorChar == '\\';

    /** Codex runs commands in PowerShell on Windows, where a line that starts with a quoted path is a string, not a call. */
    static String call(String commandLine) { return WINDOWS && commandLine.startsWith("\"") ? "& " + commandLine : commandLine; }
}
