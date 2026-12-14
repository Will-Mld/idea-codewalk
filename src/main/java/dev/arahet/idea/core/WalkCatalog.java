package dev.arahet.idea.core;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The walks that belong to a project ("project-owned walks"): {@code *.walk.json} in the project
 * root, in {@code walks/} and one level below. A walk belongs to the project when its {@code project.root}, resolved
 * against the walk file's folder, is the project folder or inside it. IDE-free (Gson + java.nio).
 */
public final class WalkCatalog {
    private WalkCatalog() {}

    public record Entry(Path file, String id, String title, int version, Path walkRoot, boolean owned, int codeCount, boolean sourceExists) {
        /** Playable here: belongs to this project, its source folder exists. */
        public boolean playable() { return owned && sourceExists; }
        private String mark() { return !owned ? "  (other project)" : !sourceExists ? "  (source missing)" : codeCount == 0 ? "  (no code)" : ""; }
        private String name() { return title != null ? title : id; }
        @Override public String toString() {
            return UiText.plain(name() + (version > 1 ? "  (version " + version + ")" : "") + mark());   // versions share a title
        }
        /** The whole name with its version, for a tooltip on the walk list (its rows are cut to fit). The name comes from a file: escaped, never HTML. */
        public String tooltip() {
            String full = UiText.escape(name()) + " (version " + version + ")" + UiText.escape(mark().strip().isEmpty() ? "" : " " + mark().strip());
            return "<html><body" + (name().length() > 50 ? " style='width:340px'" : "") + ">" + full + "</body></html>";
        }
    }

    /** A higher version of the open walk is in its folder: a change to the open one would not contain what the newer one changed. */
    public record Newer(int open, int newest, Path file) {
        public String message() {
            return "You are on version " + open + ", but version " + newest + " is newer. A change to version " + open + " won't contain what version " + newest + " changed.";
        }
    }

    /** The newest version of the same walk (same id) in the open walk's own folder, if it is higher than the open one; else null (also if the file can't be read). */
    public static Newer newer(Path walkFile) {
        try {
            if (walkFile == null) return null;
            Path dir = walkFile.toAbsolutePath().normalize().getParent();
            Entry open = read(walkFile.toAbsolutePath().normalize(), dir);
            if (open == null || open.id() == null) return null;
            Newer best = null;
            List<Path> files = new ArrayList<>();
            collect(dir, files);
            int seen = 0;
            for (Path f : files) {
                if (seen++ >= MAX_FILES) break;
                Entry e = read(f, dir);
                if (e != null && open.id().equals(e.id()) && e.version() > open.version() && (best == null || e.version() > best.newest())) best = new Newer(open.version(), e.version(), f);
            }
            return best;
        } catch (RuntimeException e) {
            return null;
        }
    }

    static final int MAX_FILES = 80;
    static final long MAX_BYTES = 8L * 1024 * 1024;

    public static List<Entry> list(Path projectRoot) {
        List<Entry> out = new ArrayList<>();
        if (projectRoot == null || !Files.isDirectory(projectRoot)) return out;
        Path root = projectRoot.toAbsolutePath().normalize();
        List<Path> files = new ArrayList<>();
        collect(root, files);
        Path walks = root.resolve("walks");
        if (Files.isDirectory(walks)) {
            collect(walks, files);
            try (DirectoryStream<Path> s = Files.newDirectoryStream(walks, Files::isDirectory)) {
                for (Path sub : s) if (!sub.getFileName().toString().startsWith(".")) collect(sub, files);   // .codewalk-import-…: not finished
            } catch (IOException | RuntimeException ignored) {}
        }
        for (Path f : files) {
            if (out.size() >= MAX_FILES) break;
            Entry e = read(f, root);
            if (e != null) out.add(e);
        }
        out.sort((a, b) -> {                     // playable with code first, then playable, then the rest
            int ra = rank(a), rb = rank(b);
            int t = ra != rb ? Integer.compare(ra, rb) : String.valueOf(a.title()).compareToIgnoreCase(String.valueOf(b.title()));
            return t != 0 ? t : Integer.compare(b.version(), a.version());        // the newest version of a walk first
        });
        return out;
    }

    private static int rank(Entry e) { return e.playable() ? (e.codeCount() > 0 ? 0 : 1) : 2; }

    static Entry read(Path file, Path projectRoot) {
        try {
            if (Files.size(file) > MAX_BYTES) return null;
            JsonElement el = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
            if (!el.isJsonObject() || !el.getAsJsonObject().has("chapters")) return null;
            JsonObject w = el.getAsJsonObject();
            String id = PlayerEvent.str(w, "id");
            String title = PlayerEvent.str(w, "title");
            String rel = PlayerEvent.str(PlayerEvent.obj(w, "project"), "root");
            Path walkRoot = rel == null ? null : file.getParent().resolve(rel).toAbsolutePath().normalize();
            boolean owned = walkRoot != null && walkRoot.startsWith(projectRoot)
                    && (!Files.exists(walkRoot) || PathResolver.insideReal(projectRoot.toString(), walkRoot.toString()));   // M04: no links out
            int code = 0;
            for (JsonElement ch : w.getAsJsonArray("chapters")) for (JsonElement it : items(ch, "items")) for (JsonElement ph : items(it, "phrases"))
                if (ph.isJsonObject() && ph.getAsJsonObject().has("code")) code++;
            // only inside the project is the folder looked at: "//host/share" would make Windows contact that host
            return new Entry(file, id, title == null ? id : title, Math.max(1, PlayerEvent.num(w, "version", 1)), walkRoot, owned, code, owned && Files.isDirectory(walkRoot));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static Iterable<JsonElement> items(JsonElement parent, String key) {
        if (parent == null || !parent.isJsonObject()) return List.of();
        JsonElement a = parent.getAsJsonObject().get(key);
        return a != null && a.isJsonArray() ? a.getAsJsonArray() : List.of();
    }

    private static void collect(Path dir, List<Path> out) {
        try (DirectoryStream<Path> s = Files.newDirectoryStream(dir, "*.walk.json")) {
            for (Path p : s) if (Files.isRegularFile(p)) out.add(p);
        } catch (IOException | RuntimeException ignored) {}
    }
}
