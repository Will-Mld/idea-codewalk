package dev.arahet.idea.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Walks as files, to exchange them between who makes a walk and who listens: the engine's {@code pack} (walk, diagrams,
 * voice recordings and, if the author wants, the code files) and {@code import} (checks a file and adds it to a project).
 * The engine decides and checks; this class runs it and reads its answer. IDE-free; blocking: call off the EDT.
 */
public final class WalkShare {
    private WalkShare() {}

    /** {@code key}, {@code region}: only for recording what is missing, after the user allowed narration; else null. */
    public record Tools(String python, Path engineDir, Path stateDir, String key, String region) {}

    /** What a file would hold, for the export dialog. */
    public record Plan(String title, int version, int phrases, int recorded, int missingChars, int chars, String voice, int codeFiles, long codeBytes,
                       List<String> licenses, String repository, int estimateMissingSec, int estimateAllSec, String error) { public boolean ok() { return error == null; } }

    /** How far a recording export is: {@code done} phrases are recorded of {@code total}; {@code leftSec} is the engine's estimate. */
    public record Progress(int done, int total, int leftSec) {}

    /** A walk of the same name that is in the project already: its folder, its version, every version of it there, and the engine's token for a replace. */
    public record Existing(String folder, int version, List<Integer> versions, String token) {}

    public record Packed(Path file, long bytes, int audio, int phrases, boolean code, int codeFiles, String error) { public boolean ok() { return error == null; } }

    /** {@code code}: "project" (this project's files), "file" (they come with the walk), "none"; {@code active}: files that tools may act on. */
    public record Imported(Path walk, String folder, String title, int version, int phrases, int audio, String code, int codeFiles,
                           List<String> different, List<String> active, boolean already, String sha256, Existing existing, String replacedTo, String error) { public boolean ok() { return error == null; } }

    /** The walk file itself, "name.v5.walk.json" -> "name-v5.codewalk.zip". */
    public static String fileName(Path walkFile) {
        String n = walkFile.getFileName().toString().replaceFirst("\\.walk\\.json$", "").replaceFirst("\\.v(\\d+)$", "-v$1");
        return n + ".codewalk.zip";
    }

    /** The walk came with voice recordings: it speaks without an Azure key. */
    public static boolean recorded(Path walkFile) { return walkFile != null && Files.isRegularFile(walkFile.resolveSibling("audio").resolve("clips.json")); }

    public static Plan plan(Tools t, Path walkFile, Path codeRoot, String voice, BooleanSupplier canceled) {
        List<String> args = packArgs(walkFile, codeRoot, voice);
        args.add("--check");
        JsonObject o = run(t, args, 60, canceled, null);
        return new Plan(str(o, "title"), num(o, "version"), num(o, "phrases"), num(o, "recorded"), num(o, "missingChars"), num(o, "chars"), str(o, "voice"),
                num(o, "codeFiles"), num(o, "codeBytes"), strings(o, "licenses"), PlayerEvent.str(o, "repository"),
                num(o, "estimateMissingSec"), num(o, "estimateAllSec"), error(o));
    }

    /** What to record with Azure Speech for an export: nothing, the phrases without a recording, or every phrase again. */
    public enum Record { NONE, MISSING, ALL }

    /** The file is replaced if it exists (the save dialog asked). */
    public static Packed pack(Tools t, Path walkFile, Path codeRoot, String voice, Path out, boolean audio, Record record, boolean code, BooleanSupplier canceled) {
        return pack(t, walkFile, codeRoot, voice, out, audio, record, code, canceled, null);
    }

    /** {@code progress}: called, off the EDT, as each phrase starts to be recorded. */
    public static Packed pack(Tools t, Path walkFile, Path codeRoot, String voice, Path out, boolean audio, Record record, boolean code, BooleanSupplier canceled,
                              Consumer<Progress> progress) {
        List<String> args = packArgs(walkFile, codeRoot, voice);
        args.addAll(List.of("--out", out.toString(), "--force"));
        if (audio) args.add("--audio");
        if (audio && record != Record.NONE) args.add(record == Record.ALL ? "--new-audio" : "--make-audio");
        if (code) args.add("--with-code");
        JsonObject o = run(t, args, record != Record.NONE ? 3600 : 180, canceled, record != Record.NONE ? progress : null);
        return new Packed(out, num(o, "bytes"), num(o, "audio"), num(o, "phrases"), o.has("code") && o.get("code").getAsBoolean(), num(o, "codeFiles"), error(o));
    }

    /** {@code voice} null: the voice whose recordings came with the walk. */
    private static List<String> packArgs(Path walkFile, Path codeRoot, String voice) {
        List<String> args = new ArrayList<>(List.of("pack", "--script", walkFile.toString(), "--project-root", codeRoot.toString()));
        if (voice != null) args.addAll(List.of("--voice", voice));
        return args;
    }

    /**
     * {@code check}: says what an import would do and changes nothing. {@code agreed}: the {@link Imported#sha256} of that
     * check; if the file has changed since the user agreed to it, the import is refused.
     */
    public static Imported add(Tools t, Path file, Path project, boolean check, String agreed, BooleanSupplier canceled) {
        return add(t, file, project, check, agreed, null, canceled);
    }

    /**
     * {@code replace}: the {@link Existing#token()} of the check: the walk of that name is moved whole to {@code walks/.replaced/}
     * and this one takes its place; refused if that walk has changed since the check. Null: it is added beside it, as before.
     */
    public static Imported add(Tools t, Path file, Path project, boolean check, String agreed, String replace, BooleanSupplier canceled) {
        List<String> args = new ArrayList<>(List.of("import", "--file", file.toString(), "--project", project.toString()));
        if (check) args.add("--check");
        if (agreed != null) args.addAll(List.of("--expect", agreed));
        if (replace != null && !check) args.addAll(List.of("--replace", replace));
        JsonObject o = run(t, args, 180, canceled, null);
        String walk = PlayerEvent.str(o, "walk");
        return new Imported(walk == null ? null : Path.of(walk), str(o, "folder"), str(o, "title"), num(o, "version"), num(o, "phrases"), num(o, "audio"), str(o, "code"),
                num(o, "codeFiles"), strings(o, "different"), strings(o, "active"), o.has("already") && o.get("already").getAsBoolean(), PlayerEvent.str(o, "sha256"), existing(o), PlayerEvent.str(o, "replacedTo"), error(o));
    }

    private static Existing existing(JsonObject o) {
        if (!o.has("existing") || !o.get("existing").isJsonObject()) return null;
        JsonObject e = o.getAsJsonObject("existing");
        List<Integer> versions = new ArrayList<>();
        if (e.has("versions") && e.get("versions").isJsonArray()) for (JsonElement v : e.getAsJsonArray("versions")) if (v.isJsonPrimitive() && v.getAsJsonPrimitive().isNumber()) versions.add(v.getAsInt());
        String token = PlayerEvent.str(e, "token");
        return token == null ? null : new Existing(str(e, "folder"), num(e, "version"), versions, token);
    }

    // ---- words for the dialogs, from the engine's numbers (one place)

    /** A time in words: "less than a minute", "about 4 minutes", "about 2 hours". */
    public static String duration(int seconds) {
        if (seconds < 45) return "less than a minute";
        long minutes = Math.max(1, Math.round(seconds / 60.0));
        if (minutes < 60) return "about " + minutes + (minutes == 1 ? " minute" : " minutes");
        long hours = Math.round(minutes / 60.0);
        return "about " + hours + (hours == 1 ? " hour" : " hours");
    }

    /** What the progress bar says while recording: the phrase being recorded now and what is left. */
    public static String progressText(Progress p) {
        return "Recording phrase " + Math.min(p.done() + 1, p.total()) + " of " + p.total() + ", " + duration(p.leftSec()) + " left";
    }

    /** "version 5", "versions 6 and 5", "versions 7, 6 and 5", and "versions 1 to 8" for more than three in a row; newest first. */
    public static String versionsText(List<Integer> v) {
        if (v.isEmpty()) return "no version";
        if (v.size() == 1) return "version " + v.get(0);
        int newest = v.get(0), oldest = v.get(v.size() - 1);
        if (v.size() > 3 && newest - oldest == v.size() - 1) return "versions " + oldest + " to " + newest;
        return "versions " + String.join(", ", v.subList(0, v.size() - 1).stream().map(String::valueOf).toList()) + " and " + v.get(v.size() - 1);
    }

    /** Runs the engine and returns its JSON answer; a failure of any kind is an answer with "error". */
    private static JsonObject run(Tools t, List<String> args, int timeoutSec, BooleanSupplier canceled, Consumer<Progress> progress) {
        Path tmp = null;
        Process p = null;
        try {
            tmp = Files.createTempDirectory("codewalk-share-");
            boolean azure = t.key() != null && !t.key().isBlank();
            Path consent = tmp.resolve("consent.json"), out = tmp.resolve("out.txt"), err = tmp.resolve("err.txt");
            Files.writeString(consent, "{\"azure\": " + azure + ", \"claude\": false}\n", StandardCharsets.UTF_8);
            Path progressFile = tmp.resolve("progress.json");
            List<String> cmd = new ArrayList<>(List.of(t.python(), "-X", "utf8", "-E", "-s", "-B", t.engineDir().toAbsolutePath().resolve("codewalk.py").toString()));
            cmd.addAll(args);
            if (progress != null) cmd.addAll(List.of("--progress-file", progressFile.toString()));
            ProcessBuilder pb = new ProcessBuilder(cmd).directory(tmp.toFile()).redirectOutput(out.toFile()).redirectError(err.toFile());
            Map<String, String> env = pb.environment();
            ProcessEnv.apply(env);
            for (String k : List.copyOf(env.keySet())) if (k.startsWith("CODEWALK_") || k.startsWith("SPEECH_")) env.remove(k);
            env.put("CODEWALK_KEY_FILE", tmp.resolve("no-key.env").toString());       // never the engine's default ~/.config file
            env.put("CODEWALK_CONSENT_FILE", consent.toString());
            env.put("CODEWALK_CACHE_DIR", NativePlayer.audioCache(t.stateDir()).toString());
            if (azure) {
                env.put("CODEWALK_SPEECH_KEY", t.key().trim());
                env.put("CODEWALK_SPEECH_REGION", t.region() == null || t.region().isBlank() ? "westus2" : t.region().trim());
            }
            p = pb.start();
            p.getOutputStream().close();
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSec);
            Progress last = null;
            while (!p.waitFor(200, TimeUnit.MILLISECONDS)) {
                if (progress != null) { Progress now = readProgress(progressFile); if (now != null && !now.equals(last)) progress.accept(last = now); }
                if (canceled != null && canceled.getAsBoolean()) return failed("canceled");
                if (System.nanoTime() > end) return failed("it took longer than " + timeoutSec / 60 + " min");
            }
            String text = Files.readString(out, StandardCharsets.UTF_8);
            try {
                JsonObject o = JsonParser.parseString(text.substring(Math.max(0, text.indexOf('{')))).getAsJsonObject();
                if (p.exitValue() == 0 && "PASS".equals(PlayerEvent.str(o, "status"))) return o;
                return failed(PlayerEvent.str(o, "error"));
            } catch (RuntimeException e) {
                List<String> lines = Files.readString(err, StandardCharsets.UTF_8).strip().lines().toList();
                return failed(lines.isEmpty() ? "the engine gave no answer (exit " + p.exitValue() + ")" : lines.get(lines.size() - 1));
            }
        } catch (IOException e) {
            return failed(String.valueOf(e.getMessage()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return failed("canceled");
        } finally {
            if (p != null && p.isAlive()) {
                p.descendants().forEach(ProcessHandle::destroyForcibly);
                p.destroyForcibly();
                try { p.waitFor(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
            if (tmp != null) try (Stream<Path> s = Files.walk(tmp)) {
                for (Path f : s.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(f);
            } catch (IOException | RuntimeException ignored) {}
        }
    }

    /** The engine's progress file, or null if it isn't there yet (or is being replaced just now). */
    private static Progress readProgress(Path file) {
        try {
            JsonObject o = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
            int total = num(o, "total");
            return total > 0 ? new Progress(Math.max(0, Math.min(num(o, "done"), total)), total, Math.max(0, num(o, "leftSec"))) : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static JsonObject failed(String why) { JsonObject o = new JsonObject(); o.addProperty("error", why == null || why.isBlank() ? "it failed" : why); return o; }
    private static String error(JsonObject o) { return PlayerEvent.str(o, "error"); }
    private static String str(JsonObject o, String k) { String s = PlayerEvent.str(o, k); return s == null ? "" : s; }
    private static int num(JsonObject o, String k) { return PlayerEvent.num(o, k, 0); }
    private static List<String> strings(JsonObject o, String k) {
        List<String> l = new ArrayList<>();
        if (o.has(k) && o.get(k).isJsonArray()) for (JsonElement e : (JsonArray) o.get(k)) if (e.isJsonPrimitive()) l.add(e.getAsString());
        return l;
    }
}
