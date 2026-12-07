package dev.arahet.idea;

import com.intellij.credentialStore.CredentialAttributes;
import com.intellij.credentialStore.CredentialAttributesKt;
import com.intellij.ide.passwordSafe.PasswordSafe;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import org.jetbrains.annotations.NotNull;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Application-wide settings: Python, voice (Azure region; the key is in IDEA's password store, never in this file),
 * the quick-answer CLI and its model, walk generation, the port range, and the user's consent per external service.
 * Stored in {@code codewalk.xml} (release 0.1.0: a fresh file, so no spike-era defaults carry over).
 */
@State(name = "CodewalkPluginSettings", storages = @Storage(value = "codewalk.xml", roamingType = com.intellij.openapi.components.RoamingType.DISABLED))   // paths and consent are per machine
public final class CodewalkSettings implements PersistentStateComponent<CodewalkSettings.Data> {
    public static final class Data {
        public String python = "";
        public boolean azureEnabled = true;
        public boolean mcpControl = false;      // codewalk_* control tools in IDEA's MCP server (status and walk list always work)
        public String azureRegion = "";                // blank = westus2; must match the user's Azure Speech resource
        public String azureKeyFile = "";            // optional: a SPEECH_KEY=/SPEECH_REGION= file instead of the stored key
        public String quickProvider = "none";       // none | claude | codex
        public String claudeExe = "";
        public String codexExe = "";
        public String claudeModel = "";              // blank = the CLI's own default (release: nothing machine-specific)
        public String codexModel = "";
        public String codexEffort = "low";      // blank meant the user's Codex default (xhigh)
        public int portFrom = 60870;
        public int portTo = 60889;
        public String genProvider = "codex";        // walk generation: codex | claude
        public String genModel = "";
        public String genEffort = "";
        public String promptsDir = "";              // blank = <project>/.codewalk/prompts
        // Consent per external service and provider, e.g. "azure,quick:codex,generate:claude" (Marketplace guideline
        // 2.2 d). Given only in the IDE (Consent.ask), never exported or imported.
        public String consents = "";
    }

    /** Fields that an export leaves out and an import never sets. */
    static final java.util.Set<String> CONSENT_FIELDS = java.util.Set.of("consents");

    public boolean hasConsent(String what) { return java.util.Arrays.asList(data.consents.split(",")).contains(what); }
    public void grantConsent(String what) { if (!hasConsent(what)) data.consents = data.consents.isBlank() ? what : data.consents + "," + what; }

    private static final com.google.gson.Gson GSON = new com.google.gson.Gson();

    /** Settings as JSON (export). */
    public com.google.gson.JsonObject toJson() {
        com.google.gson.JsonObject o = GSON.toJsonTree(data).getAsJsonObject();
        CONSENT_FIELDS.forEach(o::remove);
        return o;
    }

    /** Replaces the settings with the given JSON (import); missing fields get their defaults, unknown ones are ignored.
     *  Consent stays as given in this IDE: a file can't grant it. */
    public void importJson(com.google.gson.JsonObject o) {
        Data d = parse(o);
        clearMissingPaths(d);
        d.consents = data.consents;
        data = d;
    }

    /** Reads settings JSON into a checked Data: wrong types → IllegalArgumentException; nulls → defaults; bad values fixed. */
    public static Data parse(com.google.gson.JsonObject o) {
        Data d;
        com.google.gson.JsonObject clean = o.deepCopy();
        CONSENT_FIELDS.forEach(clean::remove);
        try { d = GSON.fromJson(clean, Data.class); }
        catch (RuntimeException e) { throw new IllegalArgumentException("a setting has the wrong type: " + e.getMessage()); }
        if (d == null) d = new Data();
        fillNulls(d, new Data());
        if (d.portFrom < 1024 || d.portTo < d.portFrom || d.portTo > 65535) { d.portFrom = 60870; d.portTo = 60889; }
        if (!java.util.Set.of("none", "claude", "codex").contains(d.quickProvider)) d.quickProvider = "none";
        if (!java.util.Set.of("claude", "codex").contains(d.genProvider)) d.genProvider = "codex";
        if (!d.azureRegion.isBlank() && !validRegion(d.azureRegion)) d.azureRegion = "";     // the region becomes part of a host name
        return d;
    }

    /** A plain Azure region name (it becomes part of the Azure host name, so nothing else may pass). */
    public static boolean validRegion(String r) { return r != null && r.trim().matches("[a-z0-9]{2,30}"); }

    /** Paths in an imported file that don't exist here are cleared, so detection runs instead. */
    static void clearMissingPaths(Data d) {
        java.util.function.Predicate<String> missing = v -> {
            if (v == null || v.isBlank()) return false;
            try { return !Files.exists(Path.of(v.trim())); } catch (Exception e) { return true; }
        };
        if (missing.test(d.python)) d.python = "";
        if (missing.test(d.claudeExe)) d.claudeExe = "";
        if (missing.test(d.codexExe)) d.codexExe = "";
        if (missing.test(d.azureKeyFile)) d.azureKeyFile = "";
        if (missing.test(d.promptsDir)) d.promptsDir = "";
    }

    /** Any String field that is null takes the default's value (JSON nulls must not reach the UI or the launcher). */
    static <T> void fillNulls(T target, T defaults) {
        for (java.lang.reflect.Field f : target.getClass().getFields()) {
            try { if (f.getType() == String.class && f.get(target) == null) f.set(target, f.get(defaults)); }
            catch (IllegalAccessException ignored) {}
        }
    }

    /** Back to the defaults (with Python, Claude and Codex detected again; consent asked again). Blocking (detection). */
    public void resetToDefaults() { data = new Data(); }      // blank program paths = detected when used

    /** True when the password store holds a key. Blocking: call off the EDT. */
    public static boolean hasStoredKey() { String k = azureKey(); return k != null && !k.isBlank(); }

    /** IDEA's own Java (for PlantUML). */
    public static String ideJava() {
        Path bin = Path.of(System.getProperty("java.home"), "bin");
        Path exe = bin.resolve(com.intellij.openapi.util.SystemInfo.isWindows ? "java.exe" : "java");
        return Files.isRegularFile(exe) ? exe.toString() : null;
    }

    /**
     * The PlantUML jar for ＋ New walk: the one the plugin ships in its plantuml/ folder (the MIT
     * edition 1.2026.9; older jars drop sequence participants' names, so a walk cannot point at them). Only if that is
     * missing: a plantuml*.jar of another installed plugin (PlantUML Integration ships one). Else null.
     */
    public static String detectPlantUml() {
        Path bundled = bundledPlantUml();
        if (bundled != null) return bundled.toString();
        try (var dirs = Files.list(com.intellij.openapi.application.PathManager.getPluginsDir())) {
            for (Path plugin : (Iterable<Path>) dirs::iterator) {
                Path lib = plugin.resolve("lib");
                if (!Files.isDirectory(lib)) continue;
                try (var jars = Files.list(lib)) {
                    var hit = jars.filter(j -> { String n = j.getFileName().toString(); return n.startsWith("plantuml") && n.endsWith(".jar") && !n.endsWith("-sources.jar") && !n.contains("4idea") && !n.contains("searchable"); }).findFirst();
                    if (hit.isPresent()) return hit.get().toString();
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    /** A plantuml*.jar in the plugin's own plantuml/ folder (first by name), or null. */
    static Path bundledPlantUml() {
        Path home = pluginHome();
        if (home == null || !Files.isDirectory(home.resolve("plantuml"))) return null;
        try (var jars = Files.list(home.resolve("plantuml"))) {
            return jars.filter(j -> { String n = j.getFileName().toString(); return n.startsWith("plantuml") && n.endsWith(".jar") && !n.endsWith("-sources.jar") && Files.isRegularFile(j); })
                    .sorted().findFirst().orElse(null);
        } catch (Exception e) {
            return null;
        }
    }

    /** The plugin's own folder (the ZIP's top folder "codewalk"), or null. Public API only, as CodewalkPanel.engineDir. */
    static Path pluginHome() {
        try {                                                   // <plugin folder>/lib/codewalk.jar holds this class
            Path jar = Path.of(CodewalkSettings.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            Path home = jar.getParent().getParent();
            if (Files.isDirectory(home.resolve("lib"))) return home;
        } catch (Exception ignored) {}
        Path home = Path.of(com.intellij.openapi.application.PathManager.getPluginsPath(), "codewalk");
        return Files.isDirectory(home) ? home : null;
    }

    private Data data = new Data();

    public static CodewalkSettings get() { return ApplicationManager.getApplication().getService(CodewalkSettings.class); }

    @Override public @NotNull Data getState() { return data; }
    @Override public void loadState(@NotNull Data state) { data = state; }

    // ---- the Azure key, in IDEA's password store
    private static CredentialAttributes azureAttrs() {
        return new CredentialAttributes(CredentialAttributesKt.generateServiceName("arahet-codewalk", "azure-speech-key"));
    }
    public static String azureKey() { return PasswordSafe.getInstance().getPassword(azureAttrs()); }
    public static void setAzureKey(String key) { PasswordSafe.getInstance().setPassword(azureAttrs(), key == null || key.isBlank() ? null : key.trim()); }

    /** The key to use: the stored key, else SPEECH_KEY from the key file; null = captions only. Blocking (file read). */
    public String effectiveAzureKey() {
        if (!data.azureEnabled) return null;
        String k = azureKey();
        if (k != null && !k.isBlank()) return k;
        return fromKeyFile("SPEECH_KEY");
    }
    /** The stored key goes with the Region field; a key taken from the key file goes with that file's region. */
    public String effectiveAzureRegion() {
        String field = validRegion(data.azureRegion) ? data.azureRegion.trim() : DEFAULT_REGION;
        String stored = azureKey();
        if (stored != null && !stored.isBlank()) return field;
        String r = fromKeyFile("SPEECH_REGION");
        return validRegion(r) ? r.trim() : field;
    }
    private String fromKeyFile(String name) {
        if (data.azureKeyFile == null || data.azureKeyFile.isBlank()) return null;
        try {
            for (String line : Files.readAllLines(Path.of(data.azureKeyFile.trim()))) {
                String l = line.strip();
                if (l.startsWith(name + "=")) return l.substring(name.length() + 1).strip().replaceAll("^[\"']|[\"']$", "");
            }
        } catch (Exception ignored) {}
        return null;
    }

    public static final String DEFAULT_REGION = "westus2";

    // ---- detection of local tools: the IDE's shell PATH first (macOS GUI apps don't inherit it otherwise), then the
    // usual install folders on Windows, macOS and Linux. Blocking (file checks): call off the EDT where possible.
    public static String detectPython() {
        boolean win = com.intellij.openapi.util.SystemInfo.isWindows;
        java.util.List<String> c = new java.util.ArrayList<>(onPath(win ? new String[]{"python.exe", "python3.exe"} : new String[]{"python3"}));
        if (win) {
            for (String base : new String[]{env("LOCALAPPDATA", "Programs\\Python"), env("ProgramFiles", ""), "C:\\"}) c.addAll(newestPythons(base));
        } else c.addAll(java.util.List.of("/opt/homebrew/bin/python3", "/usr/local/bin/python3", "/usr/bin/python3"));   // /usr/bin last: the macOS stub
        return first(c.toArray(new String[0]));
    }
    public static String detectClaude() {
        java.util.List<String> c = new java.util.ArrayList<>(cli("claude"));
        c.addAll(java.util.List.of(home(".local/bin/claude"), home(".local/bin/claude.exe"), home(".claude/local/claude")));
        if (com.intellij.openapi.util.SystemInfo.isWindows) c.add(nz(env("APPDATA", "npm\\claude.cmd")));
        return first(c.stream().filter(CodewalkSettings::runnable).toArray(String[]::new));
    }
    public static String detectCodex() {
        java.util.List<String> c = new java.util.ArrayList<>(cli("codex"));
        if (com.intellij.openapi.util.SystemInfo.isWindows) c.addAll(java.util.List.of(nz(env("LOCALAPPDATA", "Programs\\OpenAI\\Codex\\bin\\codex.exe")), nz(env("APPDATA", "npm\\codex.cmd"))));
        return first(c.stream().filter(CodewalkSettings::runnable).toArray(String[]::new));
    }

    /** A CLI on the PATH and in the usual Node/package-manager folders. */
    private static java.util.List<String> cli(String name) {
        boolean win = com.intellij.openapi.util.SystemInfo.isWindows;
        java.util.List<String> c = new java.util.ArrayList<>(win ? onPath(name + ".exe", name + ".cmd") : onPath(name));
        if (!win) {
            for (String dir : new String[]{".npm-global/bin", ".volta/bin", ".bun/bin", ".local/bin"}) c.add(home(dir + "/" + name));
            c.addAll(newestNvm(name));
            c.addAll(java.util.List.of("/opt/homebrew/bin/" + name, "/usr/local/bin/" + name, "/snap/bin/" + name));
        }
        return c;
    }
    /** On Windows only .exe/.cmd/.bat can be started; npm's extensionless shims can't. */
    private static boolean runnable(String path) {
        if (!com.intellij.openapi.util.SystemInfo.isWindows || path == null || path.isBlank()) return true;
        String l = path.toLowerCase(java.util.Locale.ROOT);
        return l.endsWith(".exe") || l.endsWith(".cmd") || l.endsWith(".bat");
    }
    private static java.util.List<String> newestNvm(String name) {
        try (var s = Files.list(Path.of(System.getProperty("user.home"), ".nvm", "versions", "node"))) {
            return s.sorted(java.util.Comparator.comparing((Path d) -> d.getFileName().toString()).reversed())
                    .map(d -> d.resolve("bin").resolve(name).toString()).toList();
        } catch (Exception e) { return java.util.List.of(); }
    }

    /** The PATH the user's shell would give (IDEA reads it from a login shell on macOS/Linux). May wait: not on the EDT. */
    public static String shellPath() {
        String p = null;
        try { p = com.intellij.util.EnvironmentUtil.getValue("PATH"); } catch (Throwable ignored) {}
        return p != null ? p : System.getenv("PATH");
    }

    private static java.util.List<String> onPath(String... names) {
        java.util.List<String> out = new java.util.ArrayList<>();
        String cached = dev.arahet.idea.core.ProcessEnv.path;           // never wait for the shell here (EDT callers)
        String path = cached != null ? cached : System.getenv("PATH");
        if (path == null) return out;
        for (String dir : path.split(java.io.File.pathSeparator)) {
            if (dir.isBlank() || dir.contains("WindowsApps")) continue;        // the Store's python.exe opens the Store
            String d = dir.trim();
            if (d.length() > 1 && d.startsWith("\"") && d.endsWith("\"")) d = d.substring(1, d.length() - 1).trim();   // "C:\Program Files\x" in PATH
            for (String n : names) {
                try { out.add(Path.of(d, n).toString()); } catch (java.nio.file.InvalidPathException ignored) { }   // an entry no program could be found in
            }
        }
        return out;
    }
    /** python.exe in Python3NN folders under base, newest first. */
    private static java.util.List<String> newestPythons(String base) {
        if (base == null || base.isBlank()) return java.util.List.of();
        try (var s = Files.list(Path.of(base))) {
            return s.filter(d -> d.getFileName().toString().matches("(?i)python3\\d+"))
                    .sorted(java.util.Comparator.comparingInt((Path d) -> Integer.parseInt(d.getFileName().toString().replaceAll("\\D", ""))).reversed())
                    .map(d -> d.resolve("python.exe").toString()).toList();
        } catch (Exception e) { return java.util.List.of(); }
    }
    private static String home(String rel) { return Path.of(System.getProperty("user.home"), rel).toString(); }
    private static String nz(String s) { return s == null ? "" : s; }

    private static String env(String var, String rest) {
        String base = System.getenv(var);
        return base == null ? null : Path.of(base, rest).toString();
    }
    private static String first(String... candidates) {
        for (String c : candidates) try { if (c != null && !c.isBlank() && Files.isRegularFile(Path.of(c))) return c; } catch (Exception ignored) {}
        return "";
    }
}
