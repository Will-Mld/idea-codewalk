package dev.arahet.idea.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The project overview a quick-answer session is primed with: the main files, with links to the rest. In full: the README and the documents it links to. As links
 * only: everything else the README points at, the files the walk narrates (with their line ranges) and a two-level file
 * list. Capped in size; IDE-free.
 */
public final class QuickContext {
    public record Pack(String text, String fingerprint, List<String> fullFiles, int linkedFiles) {}

    static final int README_MAX = 24_000, DOC_MAX = 10_000, DOCS_MAX = 6, TREE_MAX = 220, TOTAL_MAX = 90_000;
    private static final Pattern LINK = Pattern.compile("\\]\\(\\s*<?([^)\\s>#]+)>?(?:#[^)]*)?\\s*\\)");
    private static final Set<String> DOC_EXT = Set.of("md", "markdown", "txt", "rst", "adoc");
    private static final Set<String> SKIP_DIRS = Set.of(".git", ".idea", ".svn", ".hg", "node_modules", "__pycache__", "build", "out",
            "target", "dist", ".gradle", ".venv", "venv", ".tox", ".mypy_cache", ".pytest_cache");
    /** Legal boilerplate is linked from many READMEs but says nothing about how the code works. */
    private static final Pattern BOILERPLATE = Pattern.compile("(?i)^(licen[cs]e|copying|notice|third[-_ ]party.*|additional[-_ ]permission.*|code[-_ ]of[-_ ]conduct.*|security)(\\.[a-z]+)?$");

    private QuickContext() {}

    /** {@code walk} may be null. */
    public static Pack build(Path root, WalkIndex walk) {
        Path base = root.toAbsolutePath().normalize();
        StringBuilder t = new StringBuilder();
        List<String> full = new ArrayList<>();
        Path readme = readme(base);
        if (readme != null && !PathResolver.insideReal(base.toString(), readme.toString())) readme = null;   // M04: no links out
        String readmeText = readme == null ? null : read(readme, README_MAX);
        Set<String> linked = new LinkedHashSet<>();
        if (readmeText != null) {
            String rel = rel(base, readme);
            full.add(rel);
            t.append("=== ").append(rel).append(" (the project's README) ===\n").append(readmeText).append("\n\n");
            Matcher m = LINK.matcher(readmeText);
            while (m.find()) {
                String target = m.group(1);
                if (target.contains("://") || target.startsWith("mailto:")) continue;
                try {
                    Path p = readme.getParent().resolve(java.net.URLDecoder.decode(target, StandardCharsets.UTF_8)).normalize();
                    if (p.startsWith(base) && Files.exists(p) && !p.equals(readme) && PathResolver.insideReal(base.toString(), p.toString())) linked.add(rel(base, p));
                } catch (RuntimeException ignored) {}
            }
        }
        int docs = 0;
        List<String> linksOnly = new ArrayList<>();
        for (String rel : linked) {
            Path p = base.resolve(rel);
            String name = p.getFileName().toString();
            if (docs < DOCS_MAX && Files.isRegularFile(p) && DOC_EXT.contains(ext(name)) && !BOILERPLATE.matcher(name).matches()) {
                String text = read(p, DOC_MAX);
                if (text != null && t.length() + text.length() < TOTAL_MAX - 20_000) {
                    t.append("=== ").append(rel).append(" (linked from the README) ===\n").append(text).append("\n\n");
                    full.add(rel); docs++;
                    continue;
                }
            }
            linksOnly.add(rel + (Files.isDirectory(p) ? "/" : ""));
        }
        if (!linksOnly.isEmpty()) {
            t.append("=== Also linked from the README (not loaded; open one only if a question needs it) ===\n");
            for (String l : linksOnly) t.append("- ").append(l).append('\n');
            t.append('\n');
        }
        if (walk != null) {
            t.append("=== The walk \"").append(walk.title != null ? walk.title : walk.id).append("\" ===\n");
            Map<String, List<String>> byFile = new LinkedHashMap<>();
            for (PlayerEvent.Phrase p : walk.phrases()) {
                if (p.file == null || p.file.isBlank()) continue;
                byFile.computeIfAbsent(p.file, k -> new ArrayList<>()).add(p.start + "-" + p.end);
            }
            for (String chapter : walk.chapterTitles()) t.append("Chapter: ").append(chapter).append('\n');
            if (!byFile.isEmpty()) {
                t.append("Files it narrates (lines):\n");
                for (var e : byFile.entrySet()) {
                    List<String> r = e.getValue();
                    t.append("- ").append(e.getKey()).append(": ").append(String.join(", ", r.subList(0, Math.min(12, r.size()))))
                            .append(r.size() > 12 ? ", …" : "").append('\n');
                }
            }
            t.append('\n');
        }
        t.append("=== Files (two levels) ===\n");
        int n = 0;
        for (Path p : list(base)) {
            if (n++ >= TREE_MAX) { t.append("…\n"); break; }
            String rel = rel(base, p);
            if (Files.isDirectory(p)) {
                t.append(rel).append("/\n");
                for (Path q : list(p)) {
                    if (n++ >= TREE_MAX) break;
                    t.append("  ").append(rel(base, q)).append(Files.isDirectory(q) ? "/" : size(q)).append('\n');
                }
            } else t.append(rel).append(size(p)).append('\n');
        }
        String text = t.length() > TOTAL_MAX ? t.substring(0, TOTAL_MAX) + "\n…(cut)\n" : t.toString();
        return new Pack(text, sha256(text), full, linksOnly.size());
    }

    /** The first turn of a quick-answer session. */
    public static String primePrompt(Pack pack) {
        return "You will answer quick questions from someone listening to a narrated code walkthrough (Codewalk) of this project.\n"
                + "Below is the project's README, the documents it links to, the walk's outline and the list of files. Keep it in mind: "
                + "later questions refer to it. Do not run commands, open files or change anything now. Reply with the single word READY.\n\n"
                + pack.text();
    }

    static Path readme(Path base) {
        for (String n : List.of("README.md", "README.markdown", "README.rst", "README.txt", "README", "readme.md", "Readme.md"))
            if (Files.isRegularFile(base.resolve(n))) return base.resolve(n);
        try (Stream<Path> s = Files.list(base)) {
            return s.filter(Files::isRegularFile).filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).startsWith("readme"))
                    .sorted().findFirst().orElse(null);
        } catch (IOException e) { return null; }
    }

    private static List<Path> list(Path dir) {
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(p -> !SKIP_DIRS.contains(p.getFileName().toString()) && !p.getFileName().toString().startsWith("."))
                    .sorted((a, b) -> Boolean.compare(Files.isDirectory(a), Files.isDirectory(b)) != 0
                            ? Boolean.compare(Files.isDirectory(a), Files.isDirectory(b)) : a.getFileName().toString().compareToIgnoreCase(b.getFileName().toString()))
                    .limit(TREE_MAX).toList();
        } catch (IOException e) { return List.of(); }
    }

    private static String read(Path p, int max) {
        try {
            if (Files.size(p) > 4L * 1024 * 1024) return null;
            String s = Files.readString(p, StandardCharsets.UTF_8);
            if (s.indexOf('\0') >= 0) return null;                    // binary
            return s.length() <= max ? s : s.substring(0, max) + "\n…(cut at " + max + " characters)";
        } catch (IOException | RuntimeException e) { return null; }
    }

    private static String size(Path p) {
        try { long b = Files.size(p); return b >= 10_240 ? "  (" + (b / 1024) + " KB)" : ""; } catch (IOException e) { return ""; }
    }

    private static String rel(Path base, Path p) { return base.relativize(p.toAbsolutePath().normalize()).toString().replace('\\', '/'); }
    private static String ext(String name) { int i = name.lastIndexOf('.'); return i < 0 ? "" : name.substring(i + 1).toLowerCase(Locale.ROOT); }

    static String sha256(String s) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception e) { return Integer.toHexString(s.hashCode()); }
    }
}
