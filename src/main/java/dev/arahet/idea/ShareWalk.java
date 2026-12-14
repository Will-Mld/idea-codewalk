package dev.arahet.idea;

import com.intellij.notification.NotificationType;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.fileChooser.FileChooser;
import com.intellij.openapi.fileChooser.FileChooserDescriptor;
import com.intellij.openapi.fileChooser.FileChooserFactory;
import com.intellij.openapi.fileChooser.FileSaverDescriptor;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBLabel;
import com.intellij.util.ui.FormBuilder;
import dev.arahet.idea.core.WalkCatalog;
import dev.arahet.idea.core.WalkShare;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JPanel;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * "Export this walk…" and "Import a walk…": a walk as one file, for someone else. The author ticks what goes in besides
 * the walk and its diagrams (recordings, code); who imports sees what will be added, and where, before anything is written.
 */
final class ShareWalk {
    private ShareWalk() {}

    static final String EXPORT = "Export Walk", IMPORT = "Import Walk";
    static final String KEY_AUDIO = "arahet.codewalk.exportAudio";          // application level: the last choice
    record Choice(boolean audio, WalkShare.Record record, boolean code, Path file) {}
    /** For the tests: answers the export dialog and the file choosers, which a headless IDE can't show. */
    static volatile Function<WalkShare.Plan, Choice> exportAnswer;
    static volatile Path importAnswer;

    static void export(Project project, WalkCatalog.Entry walk, String voice, Path engine, Path stateDir) {
        if (engine == null) { Messages.showErrorDialog(project, "The bundled engine was not found. Reinstall the plugin.", EXPORT); return; }
        CodewalkSettings settings = CodewalkSettings.get();
        String[] key = new String[1];                                        // the Azure key, if narration is allowed: for what isn't recorded yet
        background(project, "Looking at the walk", false, (stop, report) -> {
            if (settings.hasConsent("azure")) key[0] = settings.effectiveAzureKey();
            return WalkShare.plan(tools(engine, stateDir, null), walk.file(), walk.walkRoot(), voice, stop);
        }, plan -> {
            if (!plan.ok()) { Messages.showErrorDialog(project, sentence(plan.error()), EXPORT); return; }
            Choice c = exportAnswer != null ? exportAnswer.apply(plan) : ask(project, plan, walk.file(), key[0] != null);
            if (c != null && c.file() != null && exportAnswer != null) {                      // the dialog asks this itself, before the file name
                Boolean add = codeQuestion(project, plan, c.code());
                c = add == null ? null : add == c.code() ? c : new Choice(c.audio(), c.record(), add, c.file());
            }
            if (c == null || c.file() == null) return;
            Choice chosen = c;
            background(project, "Exporting the walk", true,
                    (stop, report) -> WalkShare.pack(tools(engine, stateDir, chosen.record() != WalkShare.Record.NONE ? key[0] : null), walk.file(), walk.walkRoot(), voice, chosen.file(), chosen.audio(), chosen.record(), chosen.code(), stop,
                            pr -> report.accept(pr)),
                    done -> {
                        if (!done.ok()) { if (!"canceled".equals(done.error())) Messages.showErrorDialog(project, sentence(done.error()), EXPORT); return; }
                        GenerateWalk.notify(project, "Walk exported: " + done.file() + " (" + size(done.bytes()) + ", " + (chosen.audio() ? done.audio() + " of " + done.phrases() + " phrases recorded" : "no recordings")
                                + ", " + (done.code() ? done.codeFiles() + " code files" : "no code files") + "). Whoever gets it chooses Import a Walk in the Codewalk panel.", NotificationType.INFORMATION);
                    });
        });
    }

    private static Choice ask(Project project, WalkShare.Plan plan, Path walkFile, boolean canRecord) {
        ExportDialog d = new ExportDialog(project, plan, canRecord);
        if (!d.showAndGet()) return null;
        com.intellij.ide.util.PropertiesComponent.getInstance().setValue(KEY_AUDIO, d.form.audio.isSelected(), false);
        Boolean code = codeQuestion(project, plan, d.form.code.isSelected());
        if (code == null) return null;
        VirtualFile home = LocalFileSystem.getInstance().findFileByPath(System.getProperty("user.home").replace('\\', '/'));
        var target = FileChooserFactory.getInstance().createSaveFileDialog(new FileSaverDescriptor(EXPORT, "", "zip"), project).save(home, WalkShare.fileName(walkFile));
        return target == null ? null : new Choice(d.form.audio.isSelected(), d.form.toRecord(), code, target.getFile().toPath());
    }

    static final String ADD_CODE = "Add the code files", WITHOUT_CODE = "Export without them";

    /** Whether the walk needs a question about its code files: it shows code, they are not going in, and the project has no public address. */
    static boolean needsCodeQuestion(WalkShare.Plan plan, boolean codeTicked) {
        return plan.codeFiles() > 0 && !codeTicked && (plan.repository() == null || plan.repository().isBlank());
    }

    static String codeQuestionText(WalkShare.Plan plan) {
        return "This walk shows code in " + plan.codeFiles() + (plan.codeFiles() == 1 ? " file" : " files") + ", and this project has no public address. "
                + "Without the code files in the export, nobody else can import the walk: Codewalk has no way to find the code.";
    }

    /** Ticked as is, or asked: true = the code files go in, false = they don't, null = canceled. */
    static Boolean codeQuestion(Project project, WalkShare.Plan plan, boolean codeTicked) {
        if (!needsCodeQuestion(plan, codeTicked)) return codeTicked;
        int a = Messages.showDialog(project, codeQuestionText(plan), EXPORT, new String[]{ADD_CODE, WITHOUT_CODE, "Cancel"}, 0, Messages.getQuestionIcon());
        return a == 0 ? Boolean.TRUE : a == 1 ? Boolean.FALSE : null;
    }

    /** {@code done} gets the walk's file, or is not called when nothing was imported. */
    static void importWalk(Project project, String root, Path engine, Path stateDir, Function<Path, Runnable> beforeReplace, Consumer<WalkShare.Imported> done) {
        if (engine == null || root == null) { Messages.showErrorDialog(project, root == null ? "This project has no folder." : "The bundled engine was not found. Reinstall the plugin.", IMPORT); return; }
        Path file = importAnswer;
        if (file == null) {
            VirtualFile vf = FileChooser.chooseFile(new FileChooserDescriptor(true, false, false, false, false, false).withTitle(IMPORT)
                    .withDescription("A walk that someone exported: a .codewalk.zip file. It is added to this project.").withExtensionFilter("zip"),
                    project, LocalFileSystem.getInstance().findFileByPath(System.getProperty("user.home").replace('\\', '/')));
            if (vf == null) return;
            file = vf.toNioPath();
        }
        Path from = file, to = Path.of(root);
        background(project, "Checking the walk file", false, (stop, report) -> WalkShare.add(tools(engine, stateDir, null), from, to, true, null, stop), plan -> {
            if (!plan.ok()) { Messages.showErrorDialog(project, sentence(plan.error()), IMPORT); return; }
            if (plan.already()) { done.accept(plan); return; }
            String[] token = {null};                                                     // a replace: the engine's token of the walk that is there now
            Runnable stopPlayer = null;
            if (plan.existing() != null) {
                int a = Messages.showDialog(project, question(plan), IMPORT, new String[]{REPLACE, KEEP_BOTH, "Cancel"}, 1, Messages.getQuestionIcon());
                if (a != 0 && a != 1) return;
                if (a == 0) {
                    token[0] = plan.existing().token();
                    stopPlayer = beforeReplace == null ? null : beforeReplace.apply(to.resolve(plan.existing().folder()));  // if the old walk is open in the player, it stops first
                }
            } else if (Messages.showDialog(project, question(plan), IMPORT, new String[]{"Import", "Cancel"}, 0, Messages.getQuestionIcon()) != 0) return;
            Runnable stopped = stopPlayer;
            background(project, token[0] != null ? "Replacing the walk" : "Importing the walk", false, (stop, report) -> {
                if (stopped != null) stopped.run();
                WalkShare.Imported r = WalkShare.add(tools(engine, stateDir, null), from, to, false, plan.sha256(), token[0], stop);
                if (r.ok()) LocalFileSystem.getInstance().refreshAndFindFileByNioFile(r.walk());
                return r;
            }, r -> {
                if (!r.ok()) { Messages.showErrorDialog(project, sentence(r.error()) + (stopped != null ? " The player was stopped." : ""), IMPORT); return; }
                if (r.replacedTo() != null) GenerateWalk.notify(project, "Walk replaced. The old one is in " + r.replacedTo() + " (moved, not deleted).", NotificationType.INFORMATION);
                done.accept(r);
            });
        });
    }

    static final String REPLACE = "Replace", KEEP_BOTH = "Keep both";

    static String question(WalkShare.Imported p) {
        StringBuilder s = new StringBuilder("Import \"").append(text(p.title())).append("\" (version ").append(p.version()).append(")?\n\n")
                .append(p.audio() == 0 ? "It has no voice recordings: it plays as captions, or with your own Azure Speech key."
                        : p.audio() >= p.phrases() ? "It comes with voice recordings (a synthetic voice), so it needs no Azure key."
                        : "It comes with voice recordings (a synthetic voice) for " + p.audio() + " of " + p.phrases() + " phrases. The others play as captions, or with your own Azure Speech key.")
                .append("\n\n").append("file".equals(p.code()) ? "The " + p.codeFiles() + " code files it shows come with it, because this project doesn't have them in the same version."
                        : "project".equals(p.code()) ? "It shows code of this project." : "It shows no code.");
        if (!p.different().isEmpty()) s.append(" ").append(p.different().size()).append(p.different().size() == 1 ? " file has" : " files have")
                .append(" changed since the walk was made, so some highlighted lines may be a little off: ").append(some(p.different())).append(".");
        if (!p.active().isEmpty()) s.append("\n\nAmong the code files are settings, build or agent files: ").append(some(p.active()))
                .append(". Codewalk only shows them, but build tools and coding agents that work in this project may read them.");
        WalkShare.Existing ex = p.existing();
        if (ex != null) {
            s.append("\n\nThis project has this walk already, in ").append(ex.folder()).append(" (").append(WalkShare.versionsText(List.of(ex.version()))).append(").");
            if (ex.versions().size() > 1) s.append(" There are ").append(WalkShare.versionsText(ex.versions())).append(" of it now.");
            return s.append("\n\nReplace moves that whole folder to walks/.replaced/ (nothing is deleted) and puts this one in its place. Keep both adds this one as ").append(p.folder())
                    .append(". Import walks only from people you trust.").toString();
        }
        return s.append("\n\nIt is added to this project in ").append(p.folder()).append(". Nothing is overwritten. Import walks only from people you trust.").toString();
    }

    private static String some(List<String> l) { return String.join(", ", l.subList(0, Math.min(4, l.size()))) + (l.size() > 4 ? " and " + (l.size() - 4) + " more" : ""); }
    /** Words from the file, for a message that may be shown as HTML: no tags. */
    private static String text(String s) { return s.replace('<', '\u2039').replace('>', '\u203a'); }
    private static String sentence(String e) { String s = text(e); return s.isEmpty() || ".!?".indexOf(s.charAt(s.length() - 1)) >= 0 ? s : s + "."; }
    static String size(long bytes) { return bytes < 1_000_000 ? Math.max(1, bytes / 1000) + " KB" : String.format(java.util.Locale.ROOT, "%.1f MB", bytes / 1e6); }

    private static WalkShare.Tools tools(Path engine, Path stateDir, String key) {
        CodewalkSettings s = CodewalkSettings.get();
        String python = s.getState().python.isBlank() ? CodewalkSettings.detectPython() : s.getState().python;
        return new WalkShare.Tools(python, engine, stateDir, key, key == null ? null : s.effectiveAzureRegion());
    }

    private interface Work<T> { T run(java.util.function.BooleanSupplier canceled, Consumer<WalkShare.Progress> report); }

    private static <T> void background(Project project, String title, boolean cancelable, Work<T> work, Consumer<T> done) {
        ProgressManager.getInstance().run(new Task.Backgroundable(project, title, cancelable) {
            private T result;
            @Override public void run(@NotNull ProgressIndicator indicator) {
                indicator.setIndeterminate(true);
                result = work.run(indicator::isCanceled, pr -> {                  // a recording export: the bar shows how far it is
                    indicator.setIndeterminate(false);
                    indicator.setFraction(pr.total() == 0 ? 0 : (double) pr.done() / pr.total());
                    indicator.setText(WalkShare.progressText(pr));
                });
            }
            @Override public void onSuccess() { done.accept(result); }
        });
    }

    /** The export dialog's contents; on its own, so that a test can draw it. */
    static final class ExportForm {
        final JBCheckBox audio = new JBCheckBox(), code = new JBCheckBox();
        final JComboBox<String> record = new JComboBox<>();
        private final List<WalkShare.Record> choices = new java.util.ArrayList<>();
        final JPanel panel;

        ExportForm(WalkShare.Plan p, boolean canRecord) {
            int missing = p.phrases() - p.recorded();
            audio.setText(missing == 0 ? "Voice recordings (all " + p.phrases() + " phrases)" : "Voice recordings (" + p.recorded() + " of " + p.phrases() + " phrases have one)");
            audio.setSelected(com.intellij.ide.util.PropertiesComponent.getInstance().getBoolean(KEY_AUDIO, false) && (p.recorded() > 0 || canRecord));
            audio.setEnabled(p.recorded() > 0 || canRecord);
            if (p.recorded() > 0) choice(WalkShare.Record.NONE, "Use the recordings there are");
            if (missing > 0) choice(WalkShare.Record.MISSING, (p.recorded() > 0 ? "Record the other " : "Record all ") + missing + " now" + chars(p.missingChars(), p.estimateMissingSec()));
            if (p.recorded() > 0) choice(WalkShare.Record.ALL, "Record all " + p.phrases() + " again" + chars(p.chars(), p.estimateAllSec()));
            record.setVisible(canRecord);
            record.setEnabled(audio.isSelected());
            audio.addActionListener(e -> record.setEnabled(audio.isSelected()));
            code.setText("The code files it shows (" + p.codeFiles() + (p.codeFiles() == 1 ? " file, " : " files, ") + size(p.codeBytes()) + ")");
            code.setEnabled(p.codeFiles() > 0);
            FormBuilder f = FormBuilder.createFormBuilder()
                    .addComponent(new JBLabel("<html><div style='width:430px'>\"" + com.intellij.openapi.util.text.StringUtil.escapeXmlEntities(p.title()) + "\" (version " + p.version()
                            + ") goes into one file. Someone else adds it to a project with <b>Import a Walk</b>.</div></html>"))
                    .addVerticalGap(6)
                    .addComponent(audio)
                    .addComponent(note("Listeners then need no Azure key. Share recordings only if you made them with a paid Azure Speech key: Microsoft doesn't allow it for the free tier. "
                            + (canRecord ? "If you made them with a free key, set your paid key in the settings first, then record all again. Recording sends the text to Azure Speech. " : "")
                            + "The file says that the voice is synthetic."));
            if (record.isVisible()) f.addComponent(indent(record));
            panel = f.addVerticalGap(6)
                    .addComponent(code)
                    .addComponent(note("Listeners who don't have this project need them. Include them only if you may share them. "
                            + (p.licenses().isEmpty() ? "No license file was found in the project." : "The project's " + String.join(" and ", p.licenses()) + " goes along.")))
                    .addVerticalGap(6)
                    .addComponent(note("Always in the file: what the walk says and shows (its text, suggested actions and diagrams) and the project's name" + (p.repository() == null ? "" : " and address (" + com.intellij.openapi.util.text.StringUtil.escapeXmlEntities(p.repository()) + ")")
                            + ". Never: your questions and answers, your requests to agents, keys, or other files."))
                    .getPanel();
        }

        private void choice(WalkShare.Record what, String label) { choices.add(what); record.addItem(label); }
        private static String chars(int n, int seconds) { return " (" + String.format(java.util.Locale.ROOT, "%,d", n) + " characters, " + WalkShare.duration(seconds) + ")"; }
        WalkShare.Record toRecord() { return audio.isSelected() && record.isVisible() ? choices.get(record.getSelectedIndex()) : WalkShare.Record.NONE; }

        private static JComponent note(String text) { return indent(new JBLabel("<html><div style='width:410px'><small>" + text + "</small></div></html>")); }
        private static JComponent indent(JComponent c) {
            JPanel p = new JPanel(new java.awt.BorderLayout());
            p.setBorder(com.intellij.util.ui.JBUI.Borders.emptyLeft(22));
            p.add(c);
            return p;
        }
    }

    private static final class ExportDialog extends DialogWrapper {
        final ExportForm form;
        ExportDialog(Project project, WalkShare.Plan plan, boolean canRecord) {
            super(project, true);
            form = new ExportForm(plan, canRecord);
            setTitle(EXPORT);
            setOKButtonText("Export…");
            init();
        }
        @Override protected @Nullable JComponent createCenterPanel() { return form.panel; }
    }
}
