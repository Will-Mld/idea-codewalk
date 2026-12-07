package dev.arahet.idea;

import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTextArea;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.FormBuilder;
import dev.arahet.idea.core.AnswerCli;
import dev.arahet.idea.core.WalkGenerator;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComboBox;
import javax.swing.JComponent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * "New walk…": a dialog to pick a prompt (Codewalk's default create-walk.md, bundled, or one of the user's
 * own *.md prompts) and describe the walk, then a cancellable background run of the configured agent CLI that writes
 * {@code walks/<name>/<name>.walk.json} in the project, validates it and adds it to the walk list.
 */
final class GenerateWalk {
    private record PromptChoice(String label, Path file, boolean isDefault) { @Override public String toString() { return label; } }

    private GenerateWalk() {}

    /** Opens the dialog and, on OK, starts the generation. {@code onDone} gets the new walk file (EDT), or null. */
    static void open(Project project, String root, Path engineDir, Consumer<Path> onDone) {
        if (root == null || engineDir == null) return;
        CodewalkSettings.Data d = CodewalkSettings.get().getState();
        Path promptsDir = d.promptsDir.isBlank() ? Path.of(root, ".codewalk", "prompts") : Path.of(d.promptsDir);
        List<PromptChoice> prompts = new ArrayList<>();
        prompts.add(new PromptChoice("Default: create-walk.md (Codewalk)", engineDir.resolve("prompts").resolve("create-walk.md"), true));
        String[] template = {null};
        // file reads off the UI thread (review P3), under a short modal progress
        com.intellij.openapi.progress.ProgressManager.getInstance().runProcessWithProgressSynchronously(() -> {
            try (var files = Files.list(promptsDir)) {
                files.filter(f -> f.getFileName().toString().endsWith(".md")).sorted()
                     // a prompt that came with a cloned repository is not the user's own
                     .forEach(f -> prompts.add(new PromptChoice((promptsDir.toAbsolutePath().normalize().startsWith(Path.of(root).toAbsolutePath().normalize())
                             ? "From this project (read it first): " : "Yours: ") + f.getFileName(), f, false)));
            } catch (Exception ignored) {}
            try { template[0] = Files.readString(prompts.get(0).file()); } catch (Exception ignored) {}
        }, "Reading Prompts", false, project);
        if (template[0] == null) { com.intellij.openapi.ui.Messages.showErrorDialog(project, "The bundled prompt is missing: " + prompts.get(0).file(), "New Walk"); return; }
        Dialog dialog = new Dialog(project, prompts, WalkGenerator.defaultPlan(template[0]), promptsDir,
                WalkGenerator.slug((Path.of(root).getFileName() == null ? "project" : Path.of(root).getFileName().toString()) + "-overview"), d);
        if (!dialog.showAndGet()) return;
        CodewalkSettings.get().grantConsent(Consent.generateKey(d.genProvider));
        String name = WalkGenerator.slug(dialog.name.getText());
        Path walkFile = Path.of(root, "walks", name, name + ".walk.json");
        if (Files.exists(walkFile) && com.intellij.openapi.ui.Messages.showYesNoDialog(project,
                "walks/" + name + " already exists. Let the agent rewrite it?", "New Walk", null) != com.intellij.openapi.ui.Messages.YES) return;
        PromptChoice pc = (PromptChoice) dialog.prompt.getSelectedItem();
        run(project, root, engineDir, pc, name, dialog.purpose.getText().strip(), dialog.depth.getText().strip(),
                pc != null && pc.isDefault() ? dialog.plan.getText().strip() : "", walkFile, onDone);
    }

    private static void run(Project project, String root, Path engineDir, PromptChoice pc, String name, String purpose, String depth,
                            String plan, Path walkFile, Consumer<Path> onDone) {
        CodewalkSettings.Data d = CodewalkSettings.get().getState();
        AnswerCli.Kind kind = "claude".equals(d.genProvider) ? AnswerCli.Kind.CLAUDE : AnswerCli.Kind.CODEX;
        Path logDir = com.intellij.openapi.application.PathManager.getSystemDir().resolve("arahet-codewalk").resolve("generate");
        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        Path log = logDir.resolve(name + "-" + stamp + ".log"), last = logDir.resolve(name + "-" + stamp + ".report.txt");
        new Task.Backgroundable(project, "Writing walk " + name + " (" + d.genProvider + (d.genModel.isBlank() ? "" : " " + d.genModel) + ")", true) {
            Path result;
            String summary;
            @Override public void run(@NotNull ProgressIndicator indicator) {
                indicator.setIndeterminate(true);
                // detection checks files: here in the background, not on the EDT
                String exe = kind == AnswerCli.Kind.CLAUDE ? (d.claudeExe.isBlank() ? CodewalkSettings.detectClaude() : d.claudeExe)
                                                           : (d.codexExe.isBlank() ? CodewalkSettings.detectCodex() : d.codexExe);
                String python = d.python.isBlank() ? CodewalkSettings.detectPython() : d.python;
                if (exe.isBlank()) { summary = "no " + d.genProvider + " CLI found (⚙ settings)"; return; }
                Process p = null;
                long before = -1;
                try { if (Files.exists(walkFile)) before = Files.getLastModifiedTime(walkFile).toMillis(); } catch (Exception ignored) {}
                try {
                    String template = Files.readString(pc.file(), StandardCharsets.UTF_8);
                    String addendum = Files.readString(engineDir.resolve("prompts").resolve("accuracy-addendum.md"), StandardCharsets.UTF_8);
                    String prompt = WalkGenerator.prompt(template, pc.isDefault(), addendum, new WalkGenerator.Spec(root, engineDir.toString(), python,
                            name, purpose, depth, plan, CodewalkSettings.ideJava(), CodewalkSettings.detectPlantUml()), kind == AnswerCli.Kind.CODEX);
                    Files.createDirectories(logDir);
                    Files.writeString(logDir.resolve(name + "-" + stamp + ".prompt.md"), prompt, StandardCharsets.UTF_8);
                    p = WalkGenerator.start(WalkGenerator.command(kind, exe, d.genModel, d.genEffort, Path.of(root), last), Path.of(root), prompt, log);
                    long start = System.currentTimeMillis(), limit = TimeUnit.MINUTES.toMillis(90);
                    while (!p.waitFor(1, TimeUnit.SECONDS)) {
                        long min = (System.currentTimeMillis() - start) / 60000;
                        indicator.setText2("Running " + min + " min · log: " + log.getFileName());
                        if (indicator.isCanceled() || System.currentTimeMillis() - start > limit) {
                            p.descendants().forEach(ProcessHandle::destroyForcibly); p.destroyForcibly();
                            summary = indicator.isCanceled() ? "cancelled" : "stopped after 90 min";
                            return;
                        }
                    }
                    if (!Files.isRegularFile(walkFile)) { summary = "the agent finished (exit " + p.exitValue() + ") without writing " + walkFile.getFileName() + "; see " + log; return; }
                    long after = Files.getLastModifiedTime(walkFile).toMillis();
                    if (before >= 0 && after == before) { summary = "the agent (exit " + p.exitValue() + ") did not rewrite the existing walk; see " + log; return; }
                    String agentNote = p.exitValue() == 0 ? "" : " (agent exit " + p.exitValue() + ")";
                    indicator.setText2("Rendering diagrams…");
                    WalkGenerator.Rendered rendered = WalkGenerator.render(CodewalkSettings.ideJava(), CodewalkSettings.detectPlantUml(), walkFile.getParent());
                    indicator.setText2("Validating…");
                    String[] v = WalkGenerator.validate(python, engineDir, walkFile, Path.of(root));
                    result = walkFile;
                    boolean valid = Boolean.parseBoolean(v[0]);
                    String failed = !valid && !rendered.ok() ? "validation and diagrams FAILED" : !valid ? "validation FAILED" : "diagrams FAILED";
                    summary = (valid && rendered.ok() ? "written and valid" : "written, but " + failed + "; see " + log) + agentNote + "; " + rendered.text();
                    if (!valid) Files.writeString(log, "\n\n== validate ==\n" + v[1] + "\n", StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.APPEND);
                    if (!rendered.ok()) Files.writeString(log, "\n\n== diagrams ==\n" + rendered.text() + "\n", StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.APPEND);
                } catch (Exception e) {
                    summary = "failed: " + e.getMessage();
                } finally {
                    if (p != null && p.isAlive()) { p.descendants().forEach(ProcessHandle::destroyForcibly); p.destroyForcibly(); }   // review: never orphan the agent
                }
            }
            @Override public void onFinished() {
                boolean ok = result != null && summary != null && summary.startsWith("written and valid");
                GenerateWalk.notify(project, "New walk " + name + ": " + summary, ok ? NotificationType.INFORMATION : result != null ? NotificationType.WARNING : NotificationType.ERROR);
                onDone.accept(result);
            }
        }.queue();
    }

    static void notify(Project project, String text, NotificationType type) {
        NotificationGroupManager.getInstance().getNotificationGroup("Codewalk").createNotification(text, type).notify(project);
    }

    private static final class Dialog extends DialogWrapper {
        final JComboBox<PromptChoice> prompt;
        final JBTextField name = new JBTextField();
        final JBTextArea purpose = new JBTextArea(3, 60), depth = new JBTextArea(2, 60), plan = new JBTextArea(8, 60);
        final com.intellij.ui.components.JBCheckBox agree = new com.intellij.ui.components.JBCheckBox();
        private final Path promptsDir;
        private final CodewalkSettings.Data d;

        Dialog(Project project, List<PromptChoice> prompts, String defaultPlan, Path promptsDir, String suggestedName, CodewalkSettings.Data d) {
            super(project, true);
            this.prompt = new JComboBox<>(prompts.toArray(new PromptChoice[0]));
            this.promptsDir = promptsDir;
            this.d = d;
            name.setText(suggestedName);
            // everything but the name is optional; blank = the prompt's own
            purpose.getEmptyText().setText("Optional. Blank: " + WalkGenerator.DEFAULT_PURPOSE);
            depth.getEmptyText().setText("Optional. Blank: " + WalkGenerator.DEFAULT_DEPTH);
            plan.setText(defaultPlan);
            for (JBTextArea a : List.of(purpose, depth, plan)) { a.setLineWrap(true); a.setWrapStyleWord(true); }
            prompt.addActionListener(e -> {
                PromptChoice c = (PromptChoice) prompt.getSelectedItem();
                boolean def = c != null && c.isDefault();
                plan.setEnabled(def);
                purpose.getEmptyText().setText(def ? "Optional. Blank: " + WalkGenerator.DEFAULT_PURPOSE : "Optional. Blank: your prompt decides");
                depth.getEmptyText().setText(def ? "Optional. Blank: " + WalkGenerator.DEFAULT_DEPTH : "Optional. Blank: your prompt decides");
            });
            agree.setText("<html>" + Consent.generateText(d.genProvider).replace("<name>", "&lt;name&gt;") + "</html>");
            agree.setSelected(CodewalkSettings.get().hasConsent(Consent.generateKey(d.genProvider)));
            setTitle("New Walk for This Project");
            setOKButtonText("Write Walk");
            init();
        }

        @Override protected @Nullable JComponent createCenterPanel() {
            return FormBuilder.createFormBuilder()
                    .addLabeledComponent("Prompt:", prompt)
                    .addComponentToRightColumn(new JBLabel("<html><small>Your own prompts: *.md files in " + promptsDir + "</small></html>"))
                    .addLabeledComponent("Walk name:", name)
                    .addLabeledComponent("Purpose and audience:", new JBScrollPane(purpose))
                    .addLabeledComponent("Depth and length:", new JBScrollPane(depth))
                    .addLabeledComponent("Plan (default prompt):", new JBScrollPane(plan))
                    .addComponentToRightColumn(new JBLabel("<html><small>Only the name is required. Blank plan: the default prompt's six chapters. "
                            + "With your own prompt, purpose and depth fill its &lt;purpose&gt; / &lt;depth&gt;, or are added at the end; the plan is your prompt's.</small></html>"))
                    .addComponent(new JBLabel("<html><small>Runs " + d.genProvider + (d.genModel.isBlank() ? " (its default model)" : " " + d.genModel) + (d.genEffort.isBlank() ? "" : " (" + d.genEffort + ")")
                            + " in the background, unattended, inside this project only (told to write just walks/&lt;name&gt;/"
                            + ("claude".equals(d.genProvider) ? "; no shell: the IDE renders and validates" : "") + "). Change it in ⚙ › Walk generation. This can take 10–40 minutes.</small></html>"))
                    .addComponent(agree)
                    .getPanel();
        }

        @Override protected @Nullable com.intellij.openapi.ui.ValidationInfo doValidate() {
            if (WalkGenerator.slug(name.getText()).equals("walk") && name.getText().strip().length() < 2) return new com.intellij.openapi.ui.ValidationInfo("Give the walk a name", name);
            if (!agree.isSelected()) return new com.intellij.openapi.ui.ValidationInfo("Tick the box to allow this", agree);
            return null;
        }
    }
}
