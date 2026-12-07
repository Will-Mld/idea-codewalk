package dev.arahet.idea;

import com.intellij.openapi.ide.CopyPasteManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.components.JBScrollPane;
import org.jetbrains.annotations.Nullable;

import javax.swing.Action;
import javax.swing.JComponent;
import javax.swing.JTextArea;
import java.awt.Dimension;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ActionEvent;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The setup wizard in two forms: a PowerShell script for Windows and a prompt for Codex or Claude Code
 * (any system). Both find Python and the CLIs, ask a few questions, never install anything, never touch keys, and
 * write one settings file, {@link #result()}, that "Import the Result…" brings in through {@link SettingsImport}.
 */
final class SetupWizard {
    static final String SCRIPT = "setup-codewalk.ps1", PROMPT = "setup-prompt.md", RESULT = "codewalk-setup.json";
    private static final String TITLE = "Codewalk Setup";
    private SetupWizard() {}

    /** ~/.config/codewalk: the user's own folder, never a project (the export default too). */
    static Path dir() { return Path.of(System.getProperty("user.home"), ".config", "codewalk"); }
    static Path result() { return dir().resolve(RESULT); }

    static String resource(String name) throws IOException {
        try (InputStream in = SetupWizard.class.getResourceAsStream("/setup/" + name)) {
            if (in == null) throw new IOException(name + " is missing from the plugin");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    static String prompt() throws IOException { return resource(PROMPT).replace("{{SETTINGS_FILE}}", result().toString()); }

    /** Windows: saves the script next to the result, opens it in the editor to be read, and says how to run it. */
    static void saveScript(Project project) {
        if (!SystemInfo.isWindows) {
            Messages.showInfoMessage(project, "The setup script is for Windows. Use the setup prompt with Codex or Claude Code instead.", TITLE);
            return;
        }
        Path out = dir().resolve(SCRIPT);
        try {
            Files.createDirectories(dir());
            Files.writeString(out, resource(SCRIPT), StandardCharsets.UTF_8);
        } catch (IOException e) {
            Messages.showErrorDialog(project, "Could not save the setup script:\n" + e.getMessage(), TITLE);
            return;
        }
        VirtualFile vf = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(out);
        if (vf != null) new com.intellij.openapi.fileEditor.OpenFileDescriptor(project, vf).navigate(true);
        String cmd = "powershell -NoProfile -ExecutionPolicy Bypass -File \"" + out + "\"";
        int r = Messages.showDialog(project,
                "Saved and opened in the editor:\n" + out + "\n\nRead it, then run it in a terminal (View › Tool Windows › Terminal):\n" + cmd
                        + "\n\nIt finds Python, Codex and Claude Code, asks a few questions and writes\n" + result()
                        + "\nIt installs nothing and never asks for keys. Then press Import the Result… in the Codewalk panel.",
                TITLE, new String[]{"Copy Command", "Close"}, 0, Messages.getInformationIcon());
        if (r == 0) CopyPasteManager.getInstance().setContents(new StringSelection(cmd));
    }

    /** Copies the prompt and shows it, so the user sees what the agent is asked to do. */
    static void copyPrompt(Project project) {
        String text;
        try { text = prompt(); }
        catch (IOException e) { Messages.showErrorDialog(project, e.getMessage(), TITLE); return; }
        CopyPasteManager.getInstance().setContents(new StringSelection(text));
        new PromptDialog(project, text).show();
    }

    /** Imports {@link #result()} if the wizard wrote one; otherwise offers a file chooser. */
    static void importResult(Project project, Runnable afterSaved) {
        VirtualFile vf = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(result());
        if (vf == null) {
            int r = Messages.showDialog(project, "No setup result yet:\n" + result()
                            + "\n\nRun the setup script or the setup prompt first, or pick a settings file exported on another machine.",
                    SettingsImport.TITLE, new String[]{"Choose File…", "Cancel"}, 1, Messages.getInformationIcon());
            if (r != 0) return;
            vf = SettingsImport.choose(project, LocalFileSystem.getInstance().refreshAndFindFileByNioFile(dir()));
            if (vf == null) return;
        }
        SettingsImport.run(project, vf, afterSaved);
    }

    private static final class PromptDialog extends DialogWrapper {
        private final String text;

        PromptDialog(Project project, String text) {
            super(project, false);
            this.text = text;
            setTitle("Setup Prompt for Codex or Claude Code (Copied)");
            setOKButtonText("Close");
            init();
        }

        @Override protected Action[] createActions() {
            return new Action[]{new DialogWrapperAction("Copy Again") {
                @Override protected void doAction(ActionEvent e) { CopyPasteManager.getInstance().setContents(new StringSelection(text)); }
            }, getOKAction()};
        }

        @Override protected @Nullable JComponent createNorthPanel() {
            WrapText t = new WrapText("The prompt below is on the clipboard. Paste it into a Codex or Claude Code session on this "
                    + "computer. It asks before writing anything and installs nothing. Then press Import the Result… in the Codewalk panel.", 680);
            t.setBorder(com.intellij.util.ui.JBUI.Borders.emptyBottom(8));
            return t;
        }

        @Override protected @Nullable JComponent createCenterPanel() {
            JTextArea area = new JTextArea(text);
            area.setEditable(false);
            area.setLineWrap(true);
            area.setWrapStyleWord(true);
            area.setCaretPosition(0);
            JBScrollPane scroll = new JBScrollPane(area);
            scroll.setPreferredSize(new Dimension(680, 460));
            return scroll;
        }
    }
}
