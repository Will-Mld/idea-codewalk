package dev.arahet.idea.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Phrase id → code range, read from the walk script itself (codewalk-script-v1: chapters → items → phrases).
 * Needed because the player sends a phrase's code only in {@code phrase} events; after a resume, a fresh connect or
 * a pause/play the plugin knows only {@code state.phraseId}. IDE-free (Gson + java.nio), so it can be unit-checked.
 */
public final class WalkIndex {
    public final String id;
    public final String title;                              // may be null
    /** The walked project's folder: the walk's {@code project.root} resolved against the walk file's folder; null if unknown. */
    public final Path root;
    private final Map<String, PlayerEvent.Phrase> phrases;
    private final List<String> chapterTitles;

    private WalkIndex(String id, String title, Map<String, PlayerEvent.Phrase> phrases, List<String> chapterTitles, Path root) {
        this.id = id; this.title = title; this.phrases = phrases; this.chapterTitles = chapterTitles; this.root = root;
    }

    /** Reads a walk file; its root is resolved against the file's folder (a walk's own root was ignored). */
    public static WalkIndex load(Path file) throws IOException {
        if (Files.size(file) > MAX_BYTES) return null;
        String json = Files.readString(file, StandardCharsets.UTF_8);
        WalkIndex w = parse(json);
        if (w == null) return null;
        Path r = null;
        try {
            JsonObject o = JsonParser.parseString(json).getAsJsonObject();
            if (o.get("project") instanceof JsonObject pj && pj.get("root") instanceof JsonElement re && re.isJsonPrimitive())
                r = file.toAbsolutePath().getParent().resolve(re.getAsString()).normalize();
        } catch (RuntimeException ignored) {}
        return new WalkIndex(w.id, w.title, w.phrases, w.chapterTitles, r);
    }

    /** All phrases in walk order. */
    public java.util.Collection<PlayerEvent.Phrase> phrases() { return phrases.values(); }
    public List<String> chapterTitles() { return chapterTitles; }

    public PlayerEvent.Phrase phrase(String phraseId) { return phraseId == null ? null : phrases.get(phraseId); }
    public int size() { return phrases.size(); }

    /** Parses a walk script; null if it isn't one. */
    public static WalkIndex parse(String json) {
        JsonObject root;
        try {
            JsonElement el = JsonParser.parseString(json);
            if (!el.isJsonObject()) return null;
            root = el.getAsJsonObject();
        } catch (RuntimeException e) {
            return null;
        }
        JsonElement chapters = root.get("chapters");
        if (chapters == null || !chapters.isJsonArray()) return null;
        Map<String, PlayerEvent.Phrase> map = new java.util.LinkedHashMap<>();   // walk order (codeFor)
        List<String> titles = new java.util.ArrayList<>();
        for (JsonElement ch : chapters.getAsJsonArray()) {
            if (ch.isJsonObject() && ch.getAsJsonObject().get("title") instanceof JsonElement t && t.isJsonPrimitive()) titles.add(t.getAsString());
            for (JsonElement it : array(ch, "items")) {
                for (JsonElement ph : array(it, "phrases")) {
                    if (!ph.isJsonObject()) continue;
                    PlayerEvent.Phrase p = PlayerEvent.phraseOf(ph.getAsJsonObject());
                    if (p.id != null) map.put(p.id, p);
                }
            }
        }
        JsonElement id = root.get("id"), title = root.get("title");
        return new WalkIndex(id != null && id.isJsonPrimitive() ? id.getAsString() : null, title != null && title.isJsonPrimitive() ? title.getAsString() : null,
                Collections.unmodifiableMap(map), List.copyOf(titles), null);
    }

    /**
     * The phrase whose code a diagram part leads to (click on a box in the diagram window), or null:
     * 1. a phrase on this diagram that names the part and points at code;
     * 2. else any phrase that names the part and points at code;
     * 3. else the first phrase with code right after the narration of the part on this diagram (walks place a
     *    schema's part-by-part narration just before the code that implements it; looks at most 6 phrases ahead).
     * A part matches by its full PlantUML name ("server.api") or its last segment ("api").
     */
    public PlayerEvent.Phrase codeFor(String diagramId, String part) {
        if (part == null || part.isBlank()) return null;
        List<PlayerEvent.Phrase> list = List.copyOf(phrases.values());
        for (boolean exact : new boolean[]{true, false}) {                // review: an exact name beats a suffix match
            for (PlayerEvent.Phrase p : list) if (onDiagram(p, diagramId) && names(p, part, exact) && p.hasCode()) return p;
            for (PlayerEvent.Phrase p : list) if (names(p, part, exact) && p.hasCode()) return p;
            for (int i = 0; i < list.size(); i++) {
                if (!onDiagram(list.get(i), diagramId) || !names(list.get(i), part, exact)) continue;
                for (int j = i + 1; j < list.size() && j <= i + 6; j++) if (list.get(j).hasCode()) return list.get(j);
            }
        }
        return null;
    }

    private static boolean onDiagram(PlayerEvent.Phrase p, String diagramId) {
        return p.diagram != null && diagramId != null && diagramId.equals(p.diagram.id);
    }

    static boolean names(PlayerEvent.Phrase p, String part, boolean exact) {
        if (p.diagram == null || p.diagram.components == null) return false;
        for (String c : p.diagram.components) {
            if (c == null) continue;
            if (exact ? c.equals(part) : (part.endsWith("." + c) || c.endsWith("." + part))) return true;
        }
        return false;
    }

    private static Iterable<JsonElement> array(JsonElement parent, String key) {
        if (parent == null || !parent.isJsonObject()) return List.of();
        JsonElement a = parent.getAsJsonObject().get(key);
        return a != null && a.isJsonArray() ? a.getAsJsonArray() : new JsonArray();
    }

    /**
     * Finds the walk whose {@code id} equals {@code scriptId} near {@code root}: {@code *.walk.json} in the root, in
     * its {@code walks/} folder and one level below each (Codewalk's layout {@code walks/<name>/<name>.walk.json}),
     * and one folder down from the root. Bounded: at most {@code MAX_FILES} candidates are read, each at most
     * {@code MAX_BYTES}. Returns null when nothing matches.
     */
    public static WalkIndex find(Path root, String scriptId) {
        if (root == null || scriptId == null || !Files.isDirectory(root)) return null;
        List<Path> candidates = new ArrayList<>();
        collect(root, candidates);
        Path walks = root.resolve("walks");
        if (Files.isDirectory(walks)) {
            collect(walks, candidates);
            for (Path sub : dirs(walks)) collect(sub, candidates);
        }
        for (Path sub : dirs(root)) if (!sub.equals(walks)) collect(sub, candidates);
        int read = 0;
        for (Path p : candidates) {
            if (read++ >= MAX_FILES) break;
            try {
                WalkIndex w = load(p);
                if (w != null && scriptId.equals(w.id)) return w;
            } catch (IOException | RuntimeException ignored) {}
        }
        return null;
    }

    static final int MAX_FILES = 60, MAX_DIRS = 200;
    static final long MAX_BYTES = 8L * 1024 * 1024;

    private static void collect(Path dir, List<Path> out) {
        try (DirectoryStream<Path> s = Files.newDirectoryStream(dir, "*.walk.json")) {
            for (Path p : s) if (Files.isRegularFile(p)) out.add(p);
        } catch (IOException | RuntimeException ignored) {}
    }

    private static List<Path> dirs(Path dir) {
        List<Path> out = new ArrayList<>();
        try (DirectoryStream<Path> s = Files.newDirectoryStream(dir, Files::isDirectory)) {
            for (Path p : s) { if (out.size() >= MAX_DIRS) break; if (!p.getFileName().toString().startsWith(".")) out.add(p); }
        } catch (IOException | RuntimeException ignored) {}
        return out;
    }
}
