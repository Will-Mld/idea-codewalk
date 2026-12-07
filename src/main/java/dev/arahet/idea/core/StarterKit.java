package dev.arahet.idea.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

/**
 * The starter kit shipped in the plugin (starter/codewalk-starter): a small project with docs and a sample walk that
 * plays at once. "Open Sample Walk…" copies it to a folder the user picks. The code the walk narrates,
 * sample-source/, is made read-only in the copy: it is a copy of codewalk's own source, not something to edit or run.
 * IDE-free.
 */
public final class StarterKit {
    public static final String NAME = "codewalk-starter";

    private StarterKit() {}

    /** The kit inside the plugin folder ({@code <plugin>/starter/codewalk-starter}), or null. */
    public static Path inPlugin(Path engineDir) {
        if (engineDir == null) return null;
        Path kit = engineDir.toAbsolutePath().getParent().resolve("starter").resolve(NAME);
        return Files.isDirectory(kit.resolve("walks")) ? kit : null;
    }

    /**
     * Copies the kit to {@code target} (must not exist); docs stay writable, sample-source/ becomes read-only.
     * The copy is made in a private staging folder next to the target and then renamed into place;
     * the rename fails if the target appeared meanwhile, and a failure only ever deletes the staging folder.
     */
    public static void copy(Path kit, Path target) throws IOException {
        if (Files.exists(target, java.nio.file.LinkOption.NOFOLLOW_LINKS)) throw new IOException(target + " already exists");
        Path parent = target.toAbsolutePath().getParent();
        Files.createDirectories(parent);
        Path staging = Files.createTempDirectory(parent, "." + NAME + "-copy-");
        try {
            List<Path> all;
            try (Stream<Path> s = Files.walk(kit)) { all = s.sorted().toList(); }
            for (Path p : all) {
                if (Files.isSymbolicLink(p)) continue;                    // the kit has no links: never follow one
                Path to = staging.resolve(kit.relativize(p).toString());
                if (Files.isDirectory(p)) Files.createDirectories(to);
                else { Files.copy(p, to); to.toFile().setWritable(true); }
            }
            Path sample = staging.resolve("sample-source");
            if (Files.isDirectory(sample))
                try (Stream<Path> s = Files.walk(sample)) { for (Path p : s.toList()) if (Files.isRegularFile(p)) p.toFile().setWritable(false); }
            Files.move(staging, target);                                   // no REPLACE_EXISTING: never over another copy
        } catch (java.nio.file.FileAlreadyExistsException e) {
            delete(staging);
            throw new IOException(target + " already exists");
        } catch (IOException | RuntimeException e) {
            delete(staging);                                               // only our own staging folder
            throw e instanceof IOException io ? io : new IOException(e);
        }
    }

    private static void delete(Path root) {
        if (!Files.exists(root)) return;
        try (Stream<Path> s = Files.walk(root)) {
            for (Path p : s.sorted(java.util.Comparator.reverseOrder()).toList()) { p.toFile().setWritable(true); Files.deleteIfExists(p); }
        } catch (IOException | RuntimeException ignored) {}
    }
}
