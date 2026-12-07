package dev.arahet.idea.core;

import java.util.Map;

/**
 * The environment for processes the plugin starts. On macOS an IDE launched from the Dock does not inherit the
 * shell's PATH, so CLIs installed with Homebrew or npm (Codex, Claude Code, and the {@code node} they run on) would
 * not be found. The plugin sets {@link #path} once from the IDE's view of the login shell; IDE-free code (and the
 * tests) leave it null, which keeps the inherited environment.
 */
public final class ProcessEnv {
    public static volatile String path;

    private ProcessEnv() {}

    /** Puts the shell PATH into a child's environment (keeps the variable's original name, e.g. "Path" on Windows). */
    public static void apply(Map<String, String> env) { apply(env, null); }

    /**
     * Same, and puts the program's own folder first: a CLI found under ~/.nvm/…/bin or ~/.volta/bin runs on the
     * {@code node} that sits next to it.
     */
    public static void apply(Map<String, String> env, String program) {
        String key = env.keySet().stream().filter(k -> k.equalsIgnoreCase("PATH")).findFirst().orElse("PATH");
        String p = path != null && !path.isBlank() ? path : env.getOrDefault(key, "");
        if (program != null && !program.isBlank()) {
            java.nio.file.Path dir = java.nio.file.Path.of(program).toAbsolutePath().getParent();
            if (dir != null) p = dir + java.io.File.pathSeparator + p;
        }
        env.put(key, p);
    }
}
