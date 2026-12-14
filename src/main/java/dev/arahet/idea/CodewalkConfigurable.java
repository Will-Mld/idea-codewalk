package dev.arahet.idea;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.TextFieldWithBrowseButton;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBPasswordField;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.FormBuilder;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.Nullable;

import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.util.Objects;

/**
 * Settings › Tools › Codewalk, also opened by the ⚙ in the Codewalk panel: Python, Azure voice,
 * the quick-answer CLI (Claude or Codex) and the project's Go deeper session.
 */
public final class CodewalkConfigurable implements Configurable {
    private static final String[] PROVIDERS = {"none", "claude", "codex"};
    private final Project project;

    private final JBTextField pythonText = new JBTextField(), claudeText = new JBTextField(), codexText = new JBTextField();   // gray "auto:" hints
    private final TextFieldWithBrowseButton python = new TextFieldWithBrowseButton(pythonText);
    private final JBCheckBox azureEnabled = new JBCheckBox("Narrate with Azure Speech (off = captions only)");
    private final JBCheckBox mcpControl = new JBCheckBox("Allow control through IDEA's MCP server (agents and automated tests can start, play and ask; they never get new consents)");
    private final JBPasswordField azureKey = new JBPasswordField();
    private final JBTextField azureRegion = new JBTextField();
    private final TextFieldWithBrowseButton azureKeyFile = new TextFieldWithBrowseButton();
    private final JComboBox<String> quickProvider = new JComboBox<>(PROVIDERS);
    private final TextFieldWithBrowseButton claudeExe = new TextFieldWithBrowseButton(claudeText);
    private final TextFieldWithBrowseButton codexExe = new TextFieldWithBrowseButton(codexText);
    private final JBTextField claudeModel = new JBTextField();
    private final JBTextField codexModel = new JBTextField();
    private final JBTextField codexEffort = new JBTextField();
    private final JComboBox<String> t2Provider = new JComboBox<>(PROVIDERS);
    private final JBTextField t2Session = new JBTextField();
    private final JBTextField t2Model = new JBTextField();
    private final JBTextField t2Effort = new JBTextField();
    private final com.intellij.openapi.ui.ComboBox<String> t2Wsl = new com.intellij.openapi.ui.ComboBox<>();   // "" = not in WSL
    private volatile java.util.List<String> wslInstalled;   // null until listed, or when WSL can't be asked
    private boolean wslListing;                              // a listing is under way (EDT only)
    private final JBTextField ports = new JBTextField();
    private final JComboBox<String> genProvider = new JComboBox<>(new String[]{"codex", "claude"});
    private final JBTextField genModel = new JBTextField();
    private final JBTextField genEffort = new JBTextField();
    private final TextFieldWithBrowseButton promptsDir = new TextFieldWithBrowseButton();
    private final JBLabel keyStatus = new JBLabel(" ");
    private boolean keyEdited;

    public CodewalkConfigurable(Project project) { this.project = project; }

    {
        azureRegion.getEmptyText().setText("blank = westus2; your Speech resource's region");
        codexModel.getEmptyText().setText("blank = Codex default");
        codexEffort.getEmptyText().setText("low is quickest; blank = your Codex default");
        claudeModel.getEmptyText().setText("blank = Claude Code default");
        t2Model.getEmptyText().setText("blank = the session's");
        t2Effort.getEmptyText().setText("blank = default");
        // A list of the installed distributions, not a text field: a typo gave only "exit -1: …F" at Go deeper
        t2Wsl.setRenderer(new javax.swing.DefaultListCellRenderer() {   // plain Swing: SimpleListCellRenderer.create is deprecated in 2026.3
            @Override public java.awt.Component getListCellRendererComponent(javax.swing.JList<?> list, Object value, int index, boolean sel, boolean focus) {
                String v = value == null ? "" : value.toString();
                String text = v.isEmpty() ? "None: Claude on this computer"
                        : wslInstalled != null && dev.arahet.idea.core.Wsl.match(v, wslInstalled) == null ? v + "  (not installed here)" : v;
                return super.getListCellRendererComponent(list, text, index, sel, focus);
            }
        });
        t2Wsl.setToolTipText("Claude only: the WSL distribution the session was made in, from those installed here (wsl -l -q). "
                + "A Codex session that is open in the Codex app is reached through the app itself.");
        genModel.getEmptyText().setText("blank = CLI default");
        genEffort.getEmptyText().setText("blank = default");
    }

    @Override public @Nls String getDisplayName() { return "Codewalk"; }

    @Override public @Nullable JComponent createComponent() {
        python.addBrowseFolderListener(project, com.intellij.openapi.fileChooser.FileChooserDescriptorFactory.singleFile());
        azureKeyFile.addBrowseFolderListener(project, com.intellij.openapi.fileChooser.FileChooserDescriptorFactory.singleFile());
        claudeExe.addBrowseFolderListener(project, com.intellij.openapi.fileChooser.FileChooserDescriptorFactory.singleFile());
        codexExe.addBrowseFolderListener(project, com.intellij.openapi.fileChooser.FileChooserDescriptorFactory.singleFile());
        azureKey.getDocument().addDocumentListener(new com.intellij.ui.DocumentAdapter() {
            @Override protected void textChanged(javax.swing.event.DocumentEvent e) { keyEdited = true; }
        });
        promptsDir.addBrowseFolderListener(project, com.intellij.openapi.fileChooser.FileChooserDescriptorFactory.singleDir());
        JButton importBtn = new JButton("Import…"), exportBtn = new JButton("Export…"), resetBtn = new JButton("Reset to defaults");
        importBtn.setToolTipText("Load settings from a file; they are applied and saved at once");
        exportBtn.setToolTipText("Save these settings to a file (you choose whether the Azure key goes in)");
        resetBtn.setToolTipText("All Codewalk settings back to their defaults; removes the stored Azure key and asks consent again");
        importBtn.addActionListener(e -> importSettings());
        exportBtn.addActionListener(e -> exportSettings());
        resetBtn.addActionListener(e -> resetSettings());
        JPanel fileRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        fileRow.add(importBtn); fileRow.add(exportBtn); fileRow.add(resetBtn);
        JButton detect = new JButton("Detect Python, Claude and Codex");
        detect.addActionListener(e -> ApplicationManager.getApplication().executeOnPooledThread(() -> {   // file checks: off the EDT
            String py = CodewalkSettings.detectPython(), cl = CodewalkSettings.detectClaude(), cx = CodewalkSettings.detectCodex();
            ApplicationManager.getApplication().invokeLater(() -> {
                if (python.getText().isBlank()) python.setText(py);
                if (claudeExe.getText().isBlank()) claudeExe.setText(cl);
                if (codexExe.getText().isBlank()) codexExe.setText(cx);
            }, com.intellij.openapi.application.ModalityState.any());
        }));
        JPanel detectRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        detectRow.add(detect);
        JPanel form = FormBuilder.createFormBuilder()
                .addComponent(fileRow)
                .addSeparator()
                .addComponent(new JBLabel("<html><b>Runtime</b> — the bundled walk player runs with this Python (3.10 or newer).</html>"))
                .addLabeledComponent("Python:", python)
                .addComponent(detectRow)
                .addLabeledComponent("Player ports (from-to):", ports)
                .addSeparator()
                .addComponent(new JBLabel("<html><b>Voice</b> — the key is kept in IDEA's password store.</html>"))
                .addComponent(azureEnabled)
                .addLabeledComponent("Azure Speech key:", azureKey)
                .addComponentToRightColumn(keyStatus)
                .addLabeledComponent("Region:", azureRegion)
                .addLabeledComponent("…or a key file (SPEECH_KEY=, SPEECH_REGION=):", azureKeyFile)
                .addSeparator()
                .addComponent(new JBLabel("<html><b>Quick answers</b> — one read-only turn per question.</html>"))
                .addLabeledComponent("Answer with:", quickProvider)
                .addLabeledComponent("Claude CLI (claude.cmd / claude.exe):", claudeExe)
                .addLabeledComponent("Claude model:", claudeModel)
                .addLabeledComponent("Codex CLI (codex.exe):", codexExe)
                .addLabeledComponent("Codex model / effort:", pair(codexModel, codexEffort))
                .addSeparator()
                .addComponent(new JBLabel("<html><b>Go deeper session for this project</b></html>"))
                .addComponent(note("\"Go deeper\" asks this longer-running session about a question. A Codex session open in the Codex app "
                        + "gets the question as a turn, through the app; a Claude session answers in a forked copy, so the session itself is never changed."))
                .addLabeledComponent("Session via:", t2Provider)
                .addLabeledComponent("Session id (Claude) or id / thread name (Codex):", t2Session)
                .addLabeledComponent("Model / effort (Codex, direct only; blank = the session's):", pair(t2Model, t2Effort))
                .addLabeledComponent("Claude session in WSL distro:", t2Wsl)
                .addSeparator()
                .addComponent(new JBLabel("<html><b>Walk generation</b></html>"))
                .addComponent(note("\"＋\" (New walk) in the panel writes a walk for this project from a prompt. The same agent makes the changes you ask for in ✋ Discuss, Ask or Go deeper."))
                .addLabeledComponent("Generate with:", genProvider)
                .addLabeledComponent("Model / effort:", pair(genModel, genEffort))
                .addLabeledComponent("Your prompts folder (*.md; blank = <project>/.codewalk/prompts):", promptsDir)
                .addSeparator()
                .addComponent(mcpControl)
                .addComponentFillVertically(new JPanel(), 0)
                .getPanel();
        reset();
        return form;
    }

    /** A section's explanation that wraps with the page's width (review F3: a long one-line label made the page scroll sideways). */
    private static WrapText note(String t) { return new WrapText(t, 420); }

    private static JComponent pair(JComponent a, JComponent b) {
        JPanel p = new JPanel(new BorderLayout(6, 0));
        p.add(a, BorderLayout.CENTER); p.add(b, BorderLayout.EAST);
        b.setPreferredSize(new java.awt.Dimension(90, b.getPreferredSize().height));
        return p;
    }

    @Override public boolean isModified() {
        CodewalkSettings.Data d = CodewalkSettings.get().getState();
        CodewalkProjectSettings.Data pd = CodewalkProjectSettings.get(project).getState();
        return keyEdited || !Objects.equals(python.getText(), d.python) || azureEnabled.isSelected() != d.azureEnabled || mcpControl.isSelected() != d.mcpControl
                || !Objects.equals(azureRegion.getText(), d.azureRegion) || !Objects.equals(azureKeyFile.getText(), d.azureKeyFile)
                || !Objects.equals(quickProvider.getSelectedItem(), d.quickProvider) || !Objects.equals(claudeExe.getText(), d.claudeExe)
                || !Objects.equals(codexExe.getText(), d.codexExe) || !Objects.equals(claudeModel.getText(), d.claudeModel)
                || !Objects.equals(codexModel.getText(), d.codexModel) || !Objects.equals(codexEffort.getText(), d.codexEffort)
                || !Objects.equals(ports.getText(), d.portFrom + "-" + d.portTo)
                || !Objects.equals(t2Provider.getSelectedItem(), pd.t2Provider) || !Objects.equals(t2Session.getText(), pd.t2Session)
                || !Objects.equals(t2Model.getText(), pd.t2Model) || !Objects.equals(t2Effort.getText(), pd.t2Effort)
                || !selectedWsl().equalsIgnoreCase(pd.t2Wsl)
                || !Objects.equals(genProvider.getSelectedItem(), d.genProvider) || !Objects.equals(genModel.getText(), d.genModel)
                || !Objects.equals(genEffort.getText(), d.genEffort) || !Objects.equals(promptsDir.getText(), d.promptsDir);
    }

    @Override public void apply() throws com.intellij.openapi.options.ConfigurationException {
        String[] pr = ports.getText().trim().split("\\s*-\\s*");
        boolean portsOk = false;
        try { portsOk = pr.length == 2 && Integer.parseInt(pr[0]) > 1023 && Integer.parseInt(pr[1]) >= Integer.parseInt(pr[0]) && Integer.parseInt(pr[1]) < 65536; }
        catch (NumberFormatException ignored) {}
        if (!portsOk) throw new com.intellij.openapi.options.ConfigurationException("Player ports: two numbers like 60870-60889 (1024–65535)");
        if (!azureRegion.getText().isBlank() && !CodewalkSettings.validRegion(azureRegion.getText()))
            throw new com.intellij.openapi.options.ConfigurationException("Azure region: a plain region name such as westus2 or northeurope");
        CodewalkSettings.Data d = CodewalkSettings.get().getState();
        d.python = python.getText().trim();
        d.azureEnabled = azureEnabled.isSelected();
        d.mcpControl = mcpControl.isSelected();
        d.azureRegion = azureRegion.getText().trim();
        d.azureKeyFile = azureKeyFile.getText().trim();
        d.quickProvider = String.valueOf(quickProvider.getSelectedItem());
        d.claudeExe = claudeExe.getText().trim();
        d.codexExe = codexExe.getText().trim();
        d.claudeModel = claudeModel.getText().trim();
        d.codexModel = codexModel.getText().trim();
        d.codexEffort = codexEffort.getText().trim();
        String[] p = ports.getText().trim().split("\\s*-\\s*");
        try { if (p.length == 2) { int a = Integer.parseInt(p[0]), b = Integer.parseInt(p[1]); if (a > 1023 && b >= a && b < 65536) { d.portFrom = a; d.portTo = b; } } }
        catch (NumberFormatException ignored) {}
        CodewalkProjectSettings.Data pd = CodewalkProjectSettings.get(project).getState();
        pd.t2Provider = String.valueOf(t2Provider.getSelectedItem());
        pd.t2Session = t2Session.getText().trim();
        pd.t2Model = t2Model.getText().trim();
        pd.t2Effort = t2Effort.getText().trim();
        pd.t2Wsl = selectedWsl();
        dev.arahet.idea.core.ProcessEnv.path = null;                     // pick up a changed shell PATH
        ApplicationManager.getApplication().executeOnPooledThread(() -> dev.arahet.idea.core.ProcessEnv.path = CodewalkSettings.shellPath());
        d.genProvider = String.valueOf(genProvider.getSelectedItem());
        d.genModel = genModel.getText().trim();
        d.genEffort = genEffort.getText().trim();
        d.promptsDir = promptsDir.getText().trim();
        if (keyEdited) {
            String key = new String(azureKey.getPassword());
            ApplicationManager.getApplication().executeOnPooledThread(() -> { CodewalkSettings.setAzureKey(key); showKeyStatus(); });   // password store: off the EDT
            keyEdited = false;
        }
    }

    /** "A key is stored" / "No key stored", read off the EDT. */
    private void showKeyStatus() {
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            boolean stored = CodewalkSettings.hasStoredKey();
            ApplicationManager.getApplication().invokeLater(() -> keyStatus.setText(stored
                    ? "✔ A key is stored in IDEA's password store."
                    : "No key stored: narration is captions only unless a key file is set."), com.intellij.openapi.application.ModalityState.any());
        });
    }

    // ---- import / export / reset
    private void importSettings() {
        com.intellij.openapi.vfs.VirtualFile vf = SettingsImport.choose(project, null);
        if (vf == null) return;
        SettingsImport.run(project, vf, () -> { reset(); showKeyStatus(); });   // the form shows what was imported
    }

    private void exportSettings() {
        if (isModified()) {                                               // review: never save the form as a side effect
            com.intellij.openapi.ui.Messages.showInfoMessage(project, "This page has unsaved changes. Press Apply first, then Export.", "Export Codewalk Settings");
            return;
        }
        int withKey = com.intellij.openapi.ui.Messages.showYesNoCancelDialog(project,
                "Put the Azure key into the file too?\nA file with the key must be kept private.", "Export Codewalk Settings",
                "Without key", "With key", "Cancel", null);
        if (withKey == com.intellij.openapi.ui.Messages.CANCEL) return;
        boolean includeKey = withKey == com.intellij.openapi.ui.Messages.NO;   // the second button
        var saver = com.intellij.openapi.fileChooser.FileChooserFactory.getInstance().createSaveFileDialog(
                new com.intellij.openapi.fileChooser.FileSaverDescriptor("Export Codewalk Settings", "", "json"), project);
        // default folder: your own config folder, not the project (a key file must not land in a repository)
        com.intellij.openapi.vfs.VirtualFile home = com.intellij.openapi.vfs.LocalFileSystem.getInstance()
                .findFileByPath(System.getProperty("user.home").replace('\\', '/') + "/.config/codewalk");
        if (home == null) home = com.intellij.openapi.vfs.LocalFileSystem.getInstance().findFileByPath(System.getProperty("user.home").replace('\\', '/'));
        var target = saver.save(home, includeKey ? "codewalk-settings-with-key.json" : "codewalk-settings.json");
        if (target == null) return;
        java.nio.file.Path out = target.getFile().toPath();
        com.google.gson.JsonObject app = CodewalkSettings.get().toJson(), prj = CodewalkProjectSettings.get(project).toJson();
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            String msg;
            try {
                String key = includeKey ? CodewalkSettings.azureKey() : null;
                if (key != null && out.getFileSystem().supportedFileAttributeViews().contains("posix")) {   // owner only
                    java.nio.file.Files.deleteIfExists(out);
                    java.nio.file.Files.createFile(out, java.nio.file.attribute.PosixFilePermissions.asFileAttribute(java.nio.file.attribute.PosixFilePermissions.fromString("rw-------")));
                }
                java.nio.file.Files.writeString(out, dev.arahet.idea.core.SettingsBundle.toJson(app, prj, key), java.nio.charset.StandardCharsets.UTF_8);
                msg = "Saved to\n" + out + (includeKey ? (key == null ? "\n\n(No key was stored, so the file has none.)" : "\n\nThe file contains the Azure key: keep it private.") : "");
            } catch (Exception ex) { msg = "Could not write " + out + ":\n" + ex.getMessage(); }
            String m = msg;
            ApplicationManager.getApplication().invokeLater(() -> com.intellij.openapi.ui.Messages.showInfoMessage(project, m, "Export Codewalk Settings"),
                    com.intellij.openapi.application.ModalityState.any());
        });
    }

    private void resetSettings() {
        if (com.intellij.openapi.ui.Messages.showYesNoDialog(project,
                "Reset all Codewalk settings to their defaults?\nThis also removes the stored Azure key and this project's Go deeper session.",
                "Reset Codewalk Settings", null) != com.intellij.openapi.ui.Messages.YES) return;
        CodewalkSettings.get().resetToDefaults();
        CodewalkProjectSettings.get(project).resetToDefaults();
        reset();
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            CodewalkSettings.setAzureKey(null);
            ApplicationManager.getApplication().invokeLater(() -> { ApplicationManager.getApplication().saveSettings(); showKeyStatus(); },
                    com.intellij.openapi.application.ModalityState.any());
        });
    }

    private String selectedWsl() { Object v = t2Wsl.getSelectedItem(); return v == null ? "" : v.toString().strip(); }

    /**
     * Shows the installed WSL distributions with {@code current} selected (and listed, marked, if not installed). They
     * are listed once per open settings page, off the EDT: createComponent and the caller both reset the form. EDT.
     */
    private void fillWsl(String current) {
        String cur = current == null ? "" : current.strip();
        java.util.List<String> known = wslInstalled;
        setWslItems(known == null ? java.util.List.of() : known, cur);
        if (!com.intellij.openapi.util.SystemInfo.isWindows) { t2Wsl.setEnabled(!cur.isEmpty()); return; }
        if (known != null || wslListing) return;
        wslListing = true;
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            java.util.List<String> names = dev.arahet.idea.core.Wsl.installed(15);
            ApplicationManager.getApplication().invokeLater(() -> {
                wslListing = false;
                wslInstalled = names;                          // null: WSL could not be asked; the next reset tries again
                setWslItems(names == null ? java.util.List.of() : names, selectedWsl());
            }, com.intellij.openapi.application.ModalityState.any());
        });
    }

    private void setWslItems(java.util.List<String> names, String select) {
        javax.swing.DefaultComboBoxModel<String> m = new javax.swing.DefaultComboBoxModel<>();
        m.addElement("");
        for (String n : names) m.addElement(n);
        String match = dev.arahet.idea.core.Wsl.match(select, names);
        if (!select.isEmpty() && match == null) m.addElement(select);   // a saved name that is not installed: shown as such
        t2Wsl.setModel(m);
        t2Wsl.setSelectedItem(select.isEmpty() ? "" : match != null ? match : select);
    }

    /** Gray hints in the blank program fields: what detection finds (off the EDT, not written in). */
    private void showDetectedHints() {
        for (var f : new JBTextField[]{pythonText, claudeText, codexText}) f.getEmptyText().setText("auto: looking…");
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            String py = CodewalkSettings.detectPython(), cl = CodewalkSettings.detectClaude(), cx = CodewalkSettings.detectCodex();
            ApplicationManager.getApplication().invokeLater(() -> {
                pythonText.getEmptyText().setText(py.isBlank() ? "not found: install Python 3.10+" : "auto: " + py);
                claudeText.getEmptyText().setText(cl.isBlank() ? "not found" : "auto: " + cl);
                codexText.getEmptyText().setText(cx.isBlank() ? "not found" : "auto: " + cx);
                python.repaint(); claudeExe.repaint(); codexExe.repaint();
            }, com.intellij.openapi.application.ModalityState.any());
        });
    }

    @Override public void reset() {
        CodewalkSettings.Data d = CodewalkSettings.get().getState();
        CodewalkProjectSettings.Data pd = CodewalkProjectSettings.get(project).getState();
        python.setText(d.python);                                         // blank = detected when used; the hint shows what
        azureEnabled.setSelected(d.azureEnabled);
        mcpControl.setSelected(d.mcpControl);
        azureRegion.setText(d.azureRegion);
        azureKeyFile.setText(d.azureKeyFile);
        quickProvider.setSelectedItem(d.quickProvider);
        claudeExe.setText(d.claudeExe);
        codexExe.setText(d.codexExe);
        showDetectedHints();
        claudeModel.setText(d.claudeModel);
        codexModel.setText(d.codexModel);
        codexEffort.setText(d.codexEffort);
        ports.setText(d.portFrom + "-" + d.portTo);
        t2Provider.setSelectedItem(pd.t2Provider);
        t2Session.setText(pd.t2Session);
        t2Model.setText(pd.t2Model);
        t2Effort.setText(pd.t2Effort);
        fillWsl(pd.t2Wsl);
        genProvider.setSelectedItem(d.genProvider);
        genModel.setText(d.genModel);
        genEffort.setText(d.genEffort);
        promptsDir.setText(d.promptsDir);
        showKeyStatus();
        azureKey.setText("");
        azureKey.getEmptyText().setText("stored in IDEA's password store — type to replace");
        keyEdited = false;
    }
}
