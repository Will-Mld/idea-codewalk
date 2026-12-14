package dev.arahet.idea;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.ui.components.JBLabel;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.WrapLayout;

import javax.swing.BoxLayout;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.Scrollable;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Rectangle;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The first thing a new user sees in the Codewalk panel: what is set up and what is not, the setup
 * guide and settings, the setup wizard (PowerShell script or agent prompt) with Import, and the sample walk. Shown
 * until a walk has played or the user hides it; the "?" in the title bar brings it back.
 */
final class WelcomeCard extends JPanel implements Scrollable {
    static final String KEY_HIDDEN = "codewalk.welcome.hidden";     // application level
    static final String ISSUES = "https://github.com/Will-Mld/idea-codewalk/issues";

    private record Status(Icon icon, String text) {}

    private final Project project;
    private final JBLabel[] icons = new JBLabel[4];         // Python, Voice, Quick answers, Go deeper
    private final WrapText[] lines = new WrapText[4];

    WelcomeCard(Project project, Runnable onHide, Runnable onImport) {
        this.project = project;
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        setBorder(JBUI.Borders.empty(8, 10));
        JBLabel title = new JBLabel("Welcome to Codewalk");
        title.setFont(title.getFont().deriveFont(Font.BOLD, title.getFont().getSize2D() + 3f));
        add(title);
        add(text("Narrated walks through code, inside the IDE. Set it up, then try the sample walk."));
        add(gap());
        add(heading("1  Set up"));
        for (int i = 0; i < 4; i++) {
            icons[i] = new JBLabel();
            icons[i].setVerticalAlignment(javax.swing.SwingConstants.TOP);
            lines[i] = new WrapText("");
            JPanel row = new FitRow();
            row.add(icons[i], java.awt.BorderLayout.WEST);
            row.add(lines[i], java.awt.BorderLayout.CENTER);
            add(row);
        }
        add(buttons(button("Setup Guide", () -> new GettingStarted(project).show()),
                button("Open Settings", () -> {
                    ShowSettingsUtil.getInstance().showSettingsDialog(project, CodewalkConfigurable.class);
                    refresh();
                }),
                button("Check Again", this::refresh)));
        add(text("Or let it be set up for you: a setup script (Windows) or a prompt for Codex or Claude Code. Both ask a few "
                + "questions, install nothing, never ask for keys, and write one settings file that you import:"));
        List<JComponent> wizard = new ArrayList<>();
        if (SystemInfo.isWindows) wizard.add(button("Setup Script (PowerShell)…", () -> SetupWizard.saveScript(project)));
        wizard.add(button("Copy Setup Prompt…", () -> SetupWizard.copyPrompt(project)));
        wizard.add(button("Import the Result…", () -> SetupWizard.importResult(project, this::refresh)));
        add(buttons(wizard.toArray(new JComponent[0])));
        add(gap());
        add(heading("2  Try it"));
        add(buttons(button("Open Sample Walk…", () -> OpenSampleWalk.run(project))));
        add(text("A small project whose walk plays at once: captions, or a voice once it is set up. Its second chapter is a "
                + "tour of this panel and its settings."));
        add(buttons(button("Import a Walk…", onImport)));
        add(text("Did someone send you a walk (a .codewalk.zip file)? It is added to this project, and you can listen at once."));
        add(gap());
        add(buttons(button("Hide This Card", onHide)));
        add(text("The ? in the panel's title bar brings it back."));
        JPanel help = new JPanel(new WrapLayout(FlowLayout.LEFT, 4, 0));      // the GitHub contact, as in the Setup Guide
        help.setOpaque(false);
        help.setBorder(JBUI.Borders.empty(2, 0));
        help.add(new JBLabel("Questions or bugs:"));
        help.add(new com.intellij.ui.components.BrowserLink("GitHub issues", ISSUES));
        add(help);
        for (Component c : getComponents()) ((JComponent) c).setAlignmentX(Component.LEFT_ALIGNMENT);
        refresh();
    }

    /** Re-reads what is set up (runs Python and reads the password store: off the EDT). */
    void refresh() {
        for (int i = 0; i < 4; i++) { icons[i].setIcon(AllIcons.General.Information); lines[i].setText("Checking…"); }
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            Status[] s = statuses();
            ApplicationManager.getApplication().invokeLater(() -> {
                for (int i = 0; i < 4; i++) { icons[i].setIcon(s[i].icon()); lines[i].setText(s[i].text()); }
                revalidate();
                repaint();
            }, ModalityState.any());
        });
    }

    private Status[] statuses() {
        CodewalkSettings settings = CodewalkSettings.get();
        CodewalkSettings.Data d = settings.getState();
        String py = d.python.isBlank() ? CodewalkSettings.detectPython() : d.python;
        Status pyS;
        if (py.isBlank()) pyS = bad("Python 3.10 or newer: not found. Install it (python.org), then Settings › Detect.");
        else try { pyS = ok("Python " + dev.arahet.idea.core.NativePlayer.pythonVersion(py) + ": " + py); }
        catch (Exception e) { pyS = bad("Python: " + e.getMessage()); }

        Status voiceS;
        if (!d.azureEnabled) voiceS = new Status(AllIcons.General.Information, "Voice: off, walks play as captions.");
        else if (settings.effectiveAzureKey() != null) voiceS = ok("Voice: Azure Speech key set (" + settings.effectiveAzureRegion() + ").");
        else voiceS = bad("Voice: no Azure Speech key yet; walks play as captions.");

        Status quickS;
        if ("none".equals(d.quickProvider)) quickS = bad("Quick answers: none chosen.");
        else {
            boolean claude = "claude".equals(d.quickProvider);
            String exe = claude ? (d.claudeExe.isBlank() ? CodewalkSettings.detectClaude() : d.claudeExe)
                                : (d.codexExe.isBlank() ? CodewalkSettings.detectCodex() : d.codexExe);
            String name = claude ? "Claude Code" : "Codex CLI";
            quickS = exists(exe) ? ok("Quick answers: " + name + ".") : bad("Quick answers: " + name + " not found.");
        }

        CodewalkProjectSettings.Data p = CodewalkProjectSettings.get(project).getState();
        boolean claudeT2 = "claude".equals(p.t2Provider);
        java.util.List<String> distros = claudeT2 && !p.t2Wsl.isBlank() && SystemInfo.isWindows ? dev.arahet.idea.core.Wsl.installed(10) : null;
        Status deeperS = "none".equals(p.t2Provider) || p.t2Session.isBlank()
                ? bad("Go deeper: no session set for this project.")
                : distros != null && dev.arahet.idea.core.Wsl.match(p.t2Wsl, distros) == null
                ? bad("Go deeper: WSL distribution \"" + p.t2Wsl.strip() + "\" is not installed here"
                        + (distros.isEmpty() ? "." : " (installed: " + String.join(", ", distros) + ").") + " Choose it in Settings.")
                : ok("Go deeper: " + (claudeT2 ? "Claude session " : "Codex ") + StringUtil.first(p.t2Session, 13, true)
                        + (p.t2Wsl.isBlank() || !claudeT2 ? "" : " in WSL " + p.t2Wsl) + ".");
        return new Status[]{pyS, voiceS, quickS, deeperS};
    }

    private static boolean exists(String path) {
        try { return path != null && !path.isBlank() && Files.isRegularFile(Path.of(path)); } catch (Exception e) { return false; }
    }
    private static Status ok(String t) { return new Status(AllIcons.General.InspectionsOK, t); }
    private static Status bad(String t) { return new Status(AllIcons.General.Warning, t); }

    private static JBLabel heading(String t) {
        JBLabel l = new JBLabel(t);
        l.setFont(l.getFont().deriveFont(Font.BOLD));
        l.setBorder(JBUI.Borders.emptyBottom(2));
        return l;
    }
    private static WrapText text(String t) {
        WrapText w = new WrapText(t);
        w.setBorder(JBUI.Borders.empty(2, 0));
        return w;
    }

    /** An icon and its wrapping line; never taller than its content (BoxLayout would hand it spare height). */
    private static final class FitRow extends JPanel {
        FitRow() {
            super(new java.awt.BorderLayout(JBUI.scale(4), 0));
            setOpaque(false);
            setBorder(JBUI.Borders.emptyBottom(2));
        }
        @Override public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, getPreferredSize().height); }
    }
    private static JComponent gap() { return (JComponent) javax.swing.Box.createVerticalStrut(JBUI.scale(10)); }
    private static JButton button(String t, Runnable r) { JButton b = new JButton(t); b.addActionListener(e -> r.run()); return b; }
    private static JPanel buttons(JComponent... cs) {
        JPanel p = new JPanel(new WrapLayout(FlowLayout.LEFT, 4, 2));
        p.setBorder(JBUI.Borders.empty());
        for (JComponent c : cs) p.add(c);
        return p;
    }

    // Scrollable: follow the viewport's width, so the texts wrap instead of scrolling sideways
    @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
    @Override public int getScrollableUnitIncrement(Rectangle r, int o, int d) { return JBUI.scale(16); }
    @Override public int getScrollableBlockIncrement(Rectangle r, int o, int d) { return r.height; }
    @Override public boolean getScrollableTracksViewportWidth() { return true; }
    @Override public boolean getScrollableTracksViewportHeight() { return false; }
}
