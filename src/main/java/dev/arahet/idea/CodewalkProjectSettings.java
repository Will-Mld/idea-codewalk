package dev.arahet.idea;

import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import com.intellij.openapi.components.StoragePathMacros;
import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.NotNull;

/**
 * Per-project Codewalk settings: the T2 session that "Go deeper" sends questions to. Kept in the
 * workspace file (not shared through VCS).
 */
@State(name = "CodewalkProject", storages = @Storage(StoragePathMacros.WORKSPACE_FILE))
public final class CodewalkProjectSettings implements PersistentStateComponent<CodewalkProjectSettings.Data> {
    public static final class Data {
        public String t2Provider = "none";      // none | claude | codex
        public String t2Session = "";           // Claude session id, or Codex session id / thread name
        public String t2Model = "";             // optional model override for the T2 turn (blank = the session's own)
        public String t2Effort = "";            // Codex reasoning effort for T2 turns (blank = Codex's own default)
        public String t2Wsl = "";               // Claude T2 made in WSL: run Claude in this distribution (blank = Windows / native)
    }

    private Data data = new Data();

    public static CodewalkProjectSettings get(Project project) { return project.getService(CodewalkProjectSettings.class); }

    private static final com.google.gson.Gson GSON = new com.google.gson.Gson();
    public com.google.gson.JsonObject toJson() { return GSON.toJsonTree(data).getAsJsonObject(); }
    public void importJson(com.google.gson.JsonObject o) { data = parse(o); }

    /** Checked project settings from JSON; wrong types → IllegalArgumentException (parse before applying). */
    public static Data parse(com.google.gson.JsonObject o) {
        Data d;
        try { d = GSON.fromJson(o, Data.class); }
        catch (RuntimeException e) { throw new IllegalArgumentException("a project setting has the wrong type: " + e.getMessage()); }
        if (d == null) d = new Data();
        CodewalkSettings.fillNulls(d, new Data());
        if (!java.util.Set.of("none", "claude", "codex").contains(d.t2Provider)) d.t2Provider = "none";
        return d;
    }
    public void resetToDefaults() { data = new Data(); }

    @Override public @NotNull Data getState() { return data; }
    @Override public void loadState(@NotNull Data state) { data = state; }
}
