package dev.arahet.idea;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vfs.VirtualFile;
import dev.arahet.idea.core.SettingsBundle;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;

/**
 * Imports a Codewalk settings file: an export from another machine, or the result of the setup wizard (script or
 * agent prompt). Used by Settings › Import… and by the welcome card. Fields the file leaves out keep their current
 * values (the wizard writes only what it found and asked); every change that decides which programs run or where
 * data goes is listed and confirmed first; consents never come from a file.
 */
final class SettingsImport {
    static final String TITLE = "Import Codewalk Settings";
    private SettingsImport() {}

    static VirtualFile choose(Project project, VirtualFile toSelect) {
        var desc = com.intellij.openapi.fileChooser.FileChooserDescriptorFactory.singleFile()
                .withExtensionFilter("Codewalk settings", "json").withTitle(TITLE);
        return com.intellij.openapi.fileChooser.FileChooser.chooseFile(desc, project, toSelect);
    }

    /** Reads, checks, asks, imports and saves. {@code afterSaved} runs on the EDT once everything is stored. */
    static void run(Project project, VirtualFile vf, Runnable afterSaved) {
        SettingsBundle b;
        try { b = SettingsBundle.parse(new String(vf.contentsToByteArray(), StandardCharsets.UTF_8)); }
        catch (Exception ex) { Messages.showErrorDialog(project, "Not a Codewalk settings file:\n" + ex.getMessage(), TITLE); return; }
        JsonObject app = merged(CodewalkSettings.get().toJson(), b.app);
        JsonObject prj = merged(CodewalkProjectSettings.get(project).toJson(), b.project);
        CodewalkSettings.Data incoming;
        try {                                                             // check both parts before changing anything
            incoming = CodewalkSettings.parse(app);
            if (b.project.size() > 0) CodewalkProjectSettings.parse(prj);
        } catch (IllegalArgumentException ex) { Messages.showErrorDialog(project, "Can't import: " + ex.getMessage(), TITLE); return; }
        // An import decides which programs the plugin runs and where data goes: show every such change and ask first
        CodewalkSettings.Data now = CodewalkSettings.get().getState();
        StringBuilder changes = new StringBuilder();
        if (!Objects.equals(incoming.python, now.python)) changes.append("\nPython: ").append(incoming.python);
        if (!Objects.equals(incoming.claudeExe, now.claudeExe)) changes.append("\nClaude CLI: ").append(incoming.claudeExe);
        if (!Objects.equals(incoming.codexExe, now.codexExe)) changes.append("\nCodex CLI: ").append(incoming.codexExe);
        if (!Objects.equals(incoming.quickProvider, now.quickProvider)) changes.append("\nQuick answers with: ").append(incoming.quickProvider);
        if (!Objects.equals(incoming.claudeModel, now.claudeModel)) changes.append("\nClaude model: ").append(incoming.claudeModel.isBlank() ? "the CLI's default" : incoming.claudeModel);
        if (!Objects.equals(incoming.codexModel, now.codexModel) || !Objects.equals(incoming.codexEffort, now.codexEffort))
            changes.append("\nCodex model and effort: ").append(incoming.codexModel.isBlank() ? "the CLI's default" : incoming.codexModel).append(", ").append(incoming.codexEffort.isBlank() ? "default" : incoming.codexEffort);
        if (!Objects.equals(incoming.genProvider, now.genProvider) || !Objects.equals(incoming.genModel, now.genModel) || !Objects.equals(incoming.genEffort, now.genEffort))
            changes.append("\nNew walks with: ").append(incoming.genProvider).append(incoming.genModel.isBlank() ? "" : " " + incoming.genModel).append(incoming.genEffort.isBlank() ? "" : ", " + incoming.genEffort);
        if (incoming.portFrom != now.portFrom || incoming.portTo != now.portTo) changes.append("\nPlayer ports: ").append(incoming.portFrom).append("-").append(incoming.portTo);
        if (incoming.azureEnabled != now.azureEnabled) changes.append("\nNarration: ").append(incoming.azureEnabled ? "on (Azure Speech)" : "off (captions only)");
        if (!Objects.equals(incoming.azureRegion, now.azureRegion)) changes.append("\nAzure region: ").append(incoming.azureRegion.isBlank() ? CodewalkSettings.DEFAULT_REGION : incoming.azureRegion);
        if (!Objects.equals(incoming.azureKeyFile, now.azureKeyFile)) changes.append("\nAzure key file: ").append(incoming.azureKeyFile);
        if (!Objects.equals(incoming.promptsDir, now.promptsDir)) changes.append("\nWalk prompts folder: ").append(incoming.promptsDir);
        if (b.azureKey != null) changes.append("\nAn Azure key (replaces the stored one)");
        if (incoming.mcpControl != now.mcpControl) changes.append("\nControl through IDEA's MCP server: ").append(incoming.mcpControl ? "allowed" : "off");
        if (b.project.size() > 0) {
            CodewalkProjectSettings.Data p = CodewalkProjectSettings.parse(prj), pn = CodewalkProjectSettings.get(project).getState();
            if (!Objects.equals(p.t2Provider, pn.t2Provider) || !Objects.equals(p.t2Session, pn.t2Session) || !Objects.equals(p.t2Wsl, pn.t2Wsl))
                changes.append("\nGo deeper session for this project: ").append(p.t2Provider)
                        .append(p.t2Session.isBlank() ? "" : " " + p.t2Session).append(p.t2Wsl.isBlank() ? "" : " in WSL " + p.t2Wsl);
        }
        if (changes.length() == 0) {
            Messages.showInfoMessage(project, vf.getPresentableUrl() + "\n\nmatches the current settings: nothing to import.", TITLE);
            return;
        }
        if (Messages.showYesNoDialog(project, "This file changes:" + changes + "\n\nImport it?", TITLE, null) != Messages.YES) return;
        CodewalkSettings.get().importJson(app);
        if (b.project.size() > 0) CodewalkProjectSettings.get(project).importJson(prj);
        String key = b.azureKey;
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            if (key != null) CodewalkSettings.setAzureKey(key);
            ApplicationManager.getApplication().invokeLater(() -> {
                ApplicationManager.getApplication().saveSettings();       // saved at once: no Apply needed, survives a restart
                if (afterSaved != null) afterSaved.run();
                Messages.showInfoMessage(project, "Imported and saved from\n" + vf.getPresentableUrl()
                        + (key != null ? "\n\nThe Azure key was stored in IDEA's password store." : "\n\nThe file has no Azure key; the stored key (if any) is unchanged.")
                        + (b.project.size() > 0 ? "\nThe Go deeper session was set for this project." : ""), TITLE);
            }, ModalityState.any());
        });
    }

    /** The current settings with the file's fields laid over them: what the file leaves out stays as it is. */
    static JsonObject merged(JsonObject current, JsonObject fromFile) {
        JsonObject m = current == null ? new JsonObject() : current.deepCopy();
        for (Map.Entry<String, JsonElement> e : fromFile.entrySet()) m.add(e.getKey(), e.getValue());
        return m;
    }
}
