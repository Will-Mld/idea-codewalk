package dev.arahet.idea.core;

import java.util.Locale;

/**
 * Maps a walk phrase's {@code code.file} to a path IDEA can open.
 * The file is relative to the walk's project root; that root is the IDEA project's base path unless the
 * user overrides it. WSL paths ({@code /mnt/d/x}) become Windows paths ({@code D:/x}) when IDEA runs on Windows.
 * IDE-free, so it can be unit-checked.
 */
public final class PathResolver {
    private PathResolver() {}

    public static String resolve(String rootOverride, String projectBase, String codeFile, boolean windows) {
        if (codeFile == null || codeFile.isBlank()) return null;
        String file = slashes(codeFile.trim());
        if (isAbsolute(file)) return windows ? wslToWindows(file) : file;
        String root = rootOverride != null && !rootOverride.isBlank() ? rootOverride.trim() : projectBase;
        if (root == null || root.isBlank()) return null;
        root = slashes(root);
        if (windows) root = wslToWindows(root);
        while (root.endsWith("/") && root.length() > 1) root = root.substring(0, root.length() - 1);
        while (file.startsWith("./")) file = file.substring(2);
        return root + "/" + file;
    }

    /** The walk project root (override, else the IDEA project's base), normalized; null if neither is set. */
    public static String root(String rootOverride, String projectBase, boolean windows) {
        String root = rootOverride != null && !rootOverride.isBlank() ? rootOverride.trim() : projectBase;
        if (root == null || root.isBlank()) return null;
        root = slashes(root);
        if (windows) root = wslToWindows(root);
        while (root.endsWith("/") && root.length() > 1) root = root.substring(0, root.length() - 1);
        return root;
    }

    /** True when {@code path} lies inside {@code root} after resolving "..": a walk may only open project files. */
    public static boolean inside(String root, String path) {
        if (root == null || path == null) return false;
        try {
            java.nio.file.Path r = java.nio.file.Path.of(root).toAbsolutePath().normalize(), p = java.nio.file.Path.of(path).toAbsolutePath().normalize();
            return p.startsWith(r);
        } catch (RuntimeException e) { return false; }
    }

    /**
     * {@link #inside} after resolving links: the real file must lie in the real root, so a symlink or junction in the
     * project cannot lead a walk out of it. False when either does not exist. Blocking IO: off the EDT.
     */
    public static boolean insideReal(String root, String path) {
        if (!inside(root, path)) return false;
        try {
            return java.nio.file.Path.of(path).toRealPath().startsWith(java.nio.file.Path.of(root).toRealPath());
        } catch (java.io.IOException | RuntimeException e) { return false; }
    }

    static String slashes(String p) { return p.replace('\\', '/'); }

    static boolean isAbsolute(String p) {
        return p.startsWith("/") || (p.length() > 2 && Character.isLetter(p.charAt(0)) && p.charAt(1) == ':' && p.charAt(2) == '/');
    }

    /** {@code /mnt/d/x/y} → {@code D:/x/y}; other paths unchanged. */
    static String wslToWindows(String p) {
        if (p.length() >= 6 && p.startsWith("/mnt/") && Character.isLetter(p.charAt(5)) && (p.length() == 6 || p.charAt(6) == '/')) {
            String drive = String.valueOf(p.charAt(5)).toUpperCase(Locale.ROOT);
            return drive + ":" + (p.length() == 6 ? "/" : p.substring(6));
        }
        return p;
    }
}
