package dev.arahet.idea;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.ide.impl.ProjectUtil;
import com.intellij.ide.plugins.IdeaPluginDescriptor;
import com.intellij.ide.plugins.PluginManagerCore;
import com.intellij.ide.util.PropertiesComponent;
import com.intellij.notification.Notification;
import com.intellij.notification.Notifications;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ApplicationStarter;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.application.ex.ApplicationManagerEx;
import com.intellij.openapi.extensions.PluginId;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.ide.CopyPasteManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.TestDialogManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.components.JBLabel;
import dev.arahet.idea.core.SettingsBundle;
import dev.arahet.idea.core.WalkCatalog;
import org.jetbrains.annotations.NotNull;

import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.datatransfer.DataFlavor;
import java.awt.image.BufferedImage;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.ToIntFunction;

/**
 * The onboarding tests, run inside a throwaway, headless IDEA whose
 * config, system, plugins, log and user.home are all in one test folder (tools/onboarding-tests/run-ide-tests.sh).
 * Lives in the test edition of the plugin only (same package, same class loader), never in the shipped ZIP.
 * Phase 1 = a fresh install: the notice, the welcome card, the wizard (script saved and run, prompt copied), Import,
 * Open Sample Walk and the first play. Phase 2 = the same folder after a restart: what must have been kept.
 * Dialogs are answered by a TestDialog (headless IDEA routes Messages there); every message is recorded.
 */
public final class OnboardingSelfTest implements ApplicationStarter {
    static final String UUID = "7e57a002-0000-4000-8000-000000000002";

    // ---- notifications: registered as an application and a project listener in the test edition's plugin.xml
    static final Set<Notification> SEEN = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));
    static final List<Notification> NOTICES = new CopyOnWriteArrayList<>();
    public static final class NoticeSpy implements Notifications {
        public NoticeSpy() {}
        public NoticeSpy(Project project) {}
        @Override public void notify(@NotNull Notification n) { if (SEEN.add(n)) NOTICES.add(n); }
    }

    static final List<String> DIALOGS = new CopyOnWriteArrayList<>();
    static volatile ToIntFunction<String> answer = m -> 0;

    private final List<String> out = new ArrayList<>();
    private int pass, fail;
    private Path results, env, home;
    private String phase = "phase";

    @Override public int getRequiredModality() { return NOT_IN_EDT; }

    @Override public void main(@NotNull List<String> args) {
        int code = 3;
        try {
            int i = args.indexOf("codewalkOnboardingTest");
            phase = args.get(i + 1);
            results = Path.of(args.get(i + 2));
            Files.createDirectories(results);
            home = Path.of(System.getProperty("user.home"));
            env = home.getParent();
            TestDialogManager.setTestDialog(m -> { DIALOGS.add(m); return answer.applyAsInt(m); });
            if ("phase1".equals(phase)) phase1(); else phase2();
            code = fail == 0 ? 0 : 1;
        } catch (Throwable t) {
            StringWriter sw = new StringWriter(); t.printStackTrace(new PrintWriter(sw));
            line("FAIL the test crashed: " + sw);
            fail++;
            code = 2;
        } finally {
            line(pass + " passed, " + fail + " failed");
            line("DONE");
            int exit = code;
            try {
                edt(() -> {
                    for (Project p : ProjectManager.getInstance().getOpenProjects()) ProjectManager.getInstance().closeAndDispose(p);
                    ApplicationManager.getApplication().saveSettings();
                    return null;
                });
            } catch (Throwable ignored) {}
            ApplicationManager.getApplication().invokeLater(() -> ApplicationManagerEx.getApplicationEx().exit(true, true, exit), ModalityState.any());
        }
    }

    // ================================================================ phase 1: a fresh install
    private void phase1() throws Exception {
        PropertiesComponent props = PropertiesComponent.getInstance();
        check("isolation: headless (no window can open; the system clipboard is not used)", GraphicsEnvironment.isHeadless(), null);
        check("isolation: IDE config, system and plugins folders and user.home are all in the test folder",
                PathManager.getConfigDir().startsWith(env) && PathManager.getSystemDir().startsWith(env)
                        && Path.of(PathManager.getPluginsPath()).startsWith(env) && home.startsWith(env), PathManager.getConfigDir().toString());
        check("fresh: neither the notice nor the welcome card has been seen", !props.isValueSet(CodewalkStartup.KEY_NOTICE) && !props.isValueSet(WelcomeCard.KEY_HIDDEN), null);
        String plantuml = CodewalkSettings.detectPlantUml();
        check("new walks: diagrams use the PlantUML jar inside the installed plugin (no other plugin needed)",
                plantuml != null && Path.of(plantuml).equals(Path.of(PathManager.getPluginsPath(), "codewalk", "plantuml", "plantuml-mit-1.2026.9.jar")), plantuml);

        // ---- 0) how a new user finds out: the install notice
        Path alphaDir = project("alpha"), betaDir = project("beta");
        Project alpha = open(alphaDir);
        boolean shown = waitFor(90, () -> installNotices().size() >= 1);
        List<Notification> ns = installNotices();
        check("notice: shown once when the first project opens after install", shown && ns.size() == 1, ns.size() + " notices");
        if (!ns.isEmpty()) {
            Notification n = ns.get(0);
            boolean action = n.getActions().stream().map(AnAction::getTemplateText).anyMatch("Open Codewalk"::equals);
            check("notice: says what the panel offers (setup by hand, script, prompt; the sample walk) and has Open Codewalk",
                    n.getContent().contains("set it up") && n.getContent().contains("setup script") && n.getContent().contains("prompt")
                            && n.getContent().contains("sample walk") && action, n.getContent());
        }
        check("notice: remembered app-wide", props.getBoolean(CodewalkStartup.KEY_NOTICE, false), null);
        Project beta = open(betaDir);
        Thread.sleep(8000);
        check("notice: not shown again when the next project opens", installNotices().size() == 1, installNotices().size() + " notices");
        IdeaPluginDescriptor self = PluginManagerCore.getPlugin(PluginId.getId("dev.arahet.codewalk"));
        IdeaPluginDescriptor other = PluginManagerCore.getPlugin(PluginId.getId("com.intellij.mcpServer"));
        new CodewalkInstallListener().pluginLoaded(self);
        Thread.sleep(2000);
        check("install without restart: no second notice once it was shown", installNotices().size() == 1, null);
        props.unsetValue(CodewalkStartup.KEY_NOTICE);
        if (other != null) new CodewalkInstallListener().pluginLoaded(other);
        Thread.sleep(2000);
        boolean quietForOther = installNotices().size() == 1;
        new CodewalkInstallListener().pluginLoaded(self);
        waitFor(10, () -> installNotices().size() == 2);
        check("install without restart: another plugin loading shows nothing; Codewalk loading shows the notice",
                other != null && quietForOther && installNotices().size() == 2, installNotices().size() + " notices");

        // ---- 1) the guide in the same place: the welcome card
        CodewalkSettings settings = CodewalkSettings.get();
        AtomicBoolean hiddenByCard = new AtomicBoolean();
        WelcomeCard card = edt(() -> new WelcomeCard(alpha, () -> hiddenByCard.set(true)));
        List<String> st = statuses(card);
        check("card (fresh): Python found and checked", st.get(0).startsWith("Python 3.") && st.get(0).contains("python"), st.get(0));
        check("card (fresh): no voice key yet, no answerer, no Go deeper session",
                st.get(1).contains("no Azure Speech key yet") && st.get(2).equals("Quick answers: none chosen.")
                        && st.get(3).equals("Go deeper: no session set for this project."), String.join(" | ", st));
        List<String> buttons = edt(() -> buttonTexts(card));
        check("card: every way in is there (guide, settings, script, prompt, import, sample, hide)",
                buttons.containsAll(List.of("Setup Guide", "Open Settings", "Check Again", "Setup Script (PowerShell)…",
                        "Copy Setup Prompt…", "Import the Result…", "Open Sample Walk…", "Hide This Card")), buttons.toString());
        check("card: its last line links the GitHub issues (Questions or bugs)", buttons.contains("GitHub issues"), buttons.toString());
        for (int w : new int[]{260, 480, 640}) {
            int h = edt(() -> render(card, w, "welcome-" + w + ".png"));
            List<String> over = edt(() -> overflow(card, w));
            check("card at " + w + " px: every text and button is shown whole (texts wrap, buttons move to the next row); " + h + " px tall", over.isEmpty(), String.join("; ", over));
        }
        CodewalkSettings.Data d = settings.getState();
        d.python = env.resolve("nowhere").resolve("python.exe").toString();
        d.azureEnabled = false;
        d.quickProvider = "claude";
        d.claudeExe = env.resolve("nowhere").resolve("claude.exe").toString();
        st = statuses(card);
        check("card: a broken Python path, voice off and a missing CLI are shown as such",
                st.get(0).startsWith("Python: ") && st.get(1).equals("Voice: off, walks play as captions.") && st.get(2).equals("Quick answers: Claude Code not found."),
                String.join(" | ", st));
        d.claudeExe = env.resolve("fakes").resolve("claude.exe").toString();
        CodewalkProjectSettings.Data pd = CodewalkProjectSettings.get(alpha).getState();
        pd.t2Provider = "claude"; pd.t2Session = UUID; pd.t2Wsl = "Ubuntu-24.04";
        st = statuses(card);
        check("card: a found CLI and a T2 session are shown as set",
                st.get(2).equals("Quick answers: Claude Code.") && st.get(3).startsWith("Go deeper: Claude session 7e57a002-0000")
                        && st.get(3).endsWith(" in WSL Ubuntu-24.04."), String.join(" | ", st));
        // a mistyped T2 distro (Go deeper only said "exit -1: …F"); the test's wsl.exe lists Ubuntu-24.04 and Debian
        pd.t2Wsl = "Ubunu-24.04";
        st = statuses(card);
        check("card: a T2 distro that is not installed is named, with the installed ones",
                st.get(3).equals("Go deeper: WSL distribution \"Ubunu-24.04\" is not installed here (installed: Ubuntu-24.04, Debian). Choose it in Settings."),
                String.join(" | ", st));
        CodewalkConfigurable conf = new CodewalkConfigurable(alpha);
        edt(() -> { conf.createComponent(); conf.reset(); return null; });
        boolean listed = waitFor(30, () -> { try { return edt(() -> wslItems(conf)).size() == 4; } catch (Exception e) { return false; } });
        List<String> items = edt(() -> wslItems(conf));
        Object chosen = edt(() -> wslCombo(conf).getSelectedItem());
        check("settings: the WSL distro is chosen from the installed ones (or None); a saved typo stays selected, marked as not installed",
                listed && items.equals(List.of("None: Claude on this computer", "Ubuntu-24.04", "Debian", "Ubunu-24.04  (not installed here)"))
                        && "Ubunu-24.04".equals(chosen) && edt(conf::isModified) == Boolean.FALSE, items + " selected " + chosen);
        edt(() -> { wslCombo(conf).setSelectedItem("Ubuntu-24.04"); conf.apply(); return null; });
        check("settings: choosing an installed distro and Apply saves it", "Ubuntu-24.04".equals(pd.t2Wsl), pd.t2Wsl);
        edt(() -> { conf.disposeUIResources(); return null; });
        settings.loadState(new CodewalkSettings.Data());
        CodewalkProjectSettings.get(alpha).loadState(new CodewalkProjectSettings.Data());
        String guide = GettingStarted.HTML;
        check("guide: has the Set up section (by hand, the script, the prompt, the result file, Import the Result, another machine)",
                guide.contains("<h3>Set up</h3>") && guide.contains("Setup Script (PowerShell)") && guide.contains("Copy Setup Prompt")
                        && guide.contains("codewalk-setup.json") && guide.contains("Import the Result") && guide.contains("Export"), null);

        // ---- the panel: the card is where a new user lands; Hide; "?" brings it back
        CodewalkPanel p1 = edt(() -> new CodewalkPanel(alpha));
        check("panel: a new user lands on the welcome card", welcome(p1), null);
        edt(() -> render(p1, 380, "panel-welcome.png"));
        AbstractButton hide = edt(() -> button(p1, "Hide This Card"));
        edt(() -> { hide.doClick(); return null; });
        check("panel: Hide This Card shows the Contents/Q&A tabs and is remembered app-wide",
                !welcome(p1) && props.getBoolean(WelcomeCard.KEY_HIDDEN, false), null);
        CodewalkPanel p2 = edt(() -> new CodewalkPanel(alpha));
        check("panel: once hidden, a new panel opens on the tabs", !welcome(p2), null);
        edt(() -> { p2.showWelcome(); return null; });
        check("panel: the ? action (showWelcome) brings the card back and clears the flag",
                welcome(p2) && !props.getBoolean(WelcomeCard.KEY_HIDDEN, false), null);
        edt(() -> { Disposer.dispose(p1); Disposer.dispose(p2); return null; });

        // ---- 2) the wizard: the script
        Path cfg = home.resolve(".config").resolve("codewalk"), saved = cfg.resolve(SetupWizard.SCRIPT), result = cfg.resolve(SetupWizard.RESULT);
        String cmd = "powershell -NoProfile -ExecutionPolicy Bypass -File \"" + saved + "\"";
        answer = m -> 0;                                                             // "Copy Command"
        DIALOGS.clear();
        Throwable t = edtRun(() -> SetupWizard.saveScript(alpha));
        check("script: saved to ~/.config/codewalk, byte for byte the shipped script",
                Files.isRegularFile(saved) && Arrays.equals(Files.readAllBytes(saved), SetupWizard.resource(SetupWizard.SCRIPT).getBytes(StandardCharsets.UTF_8)), String.valueOf(t));
        check("script: the dialog gives the command that runs that file", DIALOGS.stream().anyMatch(m -> m.contains(cmd)), DIALOGS.toString());
        check("script: Copy Command puts the command on the clipboard", cmd.equals(clipboard()), clipboard());
        VirtualFile savedVf = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(saved);
        check("script: opened in the editor to be read first", savedVf != null && edt(() -> FileEditorManager.getInstance(alpha).isFileOpen(savedVf)), null);

        // ---- 2) the wizard: the prompt
        DIALOGS.clear();
        Throwable tp = edtRun(() -> SetupWizard.copyPrompt(alpha));
        String prompt = clipboard();
        check("prompt: copied at once, with this machine's result file filled in",
                prompt != null && prompt.contains(result.toString()) && !prompt.contains("{{") && prompt.equals(SetupWizard.prompt()), String.valueOf(tp));
        line("INFO prompt dialog in headless IDEA: " + (tp == null ? "created" : tp.getClass().getSimpleName() + " (no window can open here; shown in a normal IDEA)"));

        // ---- Import: nothing yet
        answer = m -> m.contains("No setup result yet") ? 1 : 0;                  // Cancel
        DIALOGS.clear();
        JsonObject before = settings.toJson();
        edtRun(() -> SetupWizard.importResult(alpha, null));
        check("import: before the wizard ran it says where the file will be; Cancel changes nothing",
                DIALOGS.stream().anyMatch(m -> m.contains("No setup result yet") && m.contains(result.toString())) && before.equals(settings.toJson()), DIALOGS.toString());

        // ---- run the saved script as the user would (fakes for codex/claude/wsl on PATH, the real Python)
        settings.getState().portFrom = 60871;                                       // not in the wizard's file: must survive Import
        settings.getState().codexEffort = "medium";
        Process ps = new ProcessBuilder(Path.of(System.getenv("SystemRoot"), "System32", "WindowsPowerShell", "v1.0", "powershell.exe").toString(),
                "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", saved.toString(), "-NonInteractive", "-Answers", "codex", "-Voice", "yes",
                "-Region", "westeurope", "-T2", "claude", "-T2Session", UUID, "-T2Wsl", "ubuntu-24.04").redirectErrorStream(true).start();
        ps.getOutputStream().close();
        String psOut = new String(ps.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        boolean psDone = ps.waitFor(120, TimeUnit.SECONDS);
        Files.writeString(results.resolve("script-run.txt"), psOut);
        check("script: runs as saved and writes ~/.config/codewalk/codewalk-setup.json", psDone && ps.exitValue() == 0 && Files.isRegularFile(result), psOut.strip());

        // ---- Import the Result
        answer = m -> m.contains("Import it?") ? Messages.YES : 0;
        DIALOGS.clear();
        AtomicBoolean saved1 = new AtomicBoolean();
        edtRun(() -> SetupWizard.importResult(alpha, () -> saved1.set(true)));
        waitFor(30, () -> saved1.get() && DIALOGS.stream().anyMatch(m -> m.startsWith("Imported and saved")));
        String changes = DIALOGS.stream().filter(m -> m.startsWith("This file changes:")).findFirst().orElse("");
        String fakes = env.resolve("fakes").toString();
        check("import: lists every change before applying it",
                changes.contains("\nPython: ") && changes.contains("\nCodex CLI: " + fakes) && changes.contains("\nClaude CLI: " + fakes)
                        && changes.contains("\nQuick answers with: codex") && changes.contains("\nAzure region: westeurope")
                        && changes.contains("\nGo deeper session for this project: claude " + UUID + " in WSL Ubuntu-24.04"), changes);
        d = settings.getState();
        check("import: applied (answerer, both CLIs, the real Python, voice region)",
                "codex".equals(d.quickProvider) && d.codexExe.startsWith(fakes) && d.claudeExe.startsWith(fakes) && Files.isRegularFile(Path.of(d.python))
                        && !d.python.startsWith(env.toString()) && d.azureEnabled && "westeurope".equals(d.azureRegion), settings.toJson().toString());
        check("import: what the file leaves out keeps its value (port range, Codex effort)", d.portFrom == 60871 && "medium".equals(d.codexEffort), null);
        CodewalkProjectSettings.Data a2 = CodewalkProjectSettings.get(alpha).getState(), b2 = CodewalkProjectSettings.get(beta).getState();
        check("import: the T2 session is set for the project where Import was pressed, not the other one",
                "claude".equals(a2.t2Provider) && UUID.equals(a2.t2Session) && "Ubuntu-24.04".equals(a2.t2Wsl) && "none".equals(b2.t2Provider), null);
        check("import: no key and no consents came from the wizard's file", CodewalkSettings.azureKey() == null && d.consents.isEmpty(), null);
        st = statuses(card);
        check("card after import: answerer and T2 session shown as set; still no voice key",
                st.get(2).equals("Quick answers: Codex CLI.") && st.get(3).startsWith("Go deeper: Claude session 7e57a002") && st.get(1).contains("no Azure Speech key yet"),
                String.join(" | ", st));
        DIALOGS.clear();
        edtRun(() -> SetupWizard.importResult(alpha, null));
        check("import: the same file again says there is nothing to import", DIALOGS.stream().anyMatch(m -> m.contains("nothing to import")), DIALOGS.toString());

        // ---- Import refuses broken files; values it cannot use are shown as what they become, and Cancel changes nothing
        JsonObject now = settings.toJson();
        answer = m -> m.contains("Import it?") ? Messages.NO : 0;                 // Cancel at the change list
        for (String[] bad : new String[][]{{"not json", "Not a Codewalk settings file"},
                {"{\"format\":\"something-else\"}", "Not a Codewalk settings file"},
                {settingsFile("{\"portFrom\":\"abc\"}", "{}", null), "Can't import: a setting has the wrong type"},
                {settingsFile("{\"azureRegion\":\"West Europe\"}", "{}", null), "\nAzure region: westus2"},
                {settingsFile("{\"quickProvider\":\"gpt\"}", "{}", null), "\nQuick answers with: none"}}) {
            DIALOGS.clear();
            VirtualFile vf = write("bad.json", bad[0]);
            edtRun(() -> SettingsImport.run(alpha, vf, null));
            String label = bad[0].replaceAll("\\s+", " ");
            check("import, odd file: " + bad[1].strip() + "  <- " + label.substring(Math.max(0, label.length() - 70)),
                    DIALOGS.stream().anyMatch(m -> m.contains(bad[1])) && now.equals(settings.toJson()), DIALOGS.toString());
        }
        // a BOM (PowerShell 5.1 -Encoding utf8), consents in a file (never taken), and a key in a file (stored in the password store)
        answer = m -> m.contains("Import it?") ? Messages.YES : 0;
        importFile(alpha, "﻿" + settingsFile("{\"quickProvider\":\"claude\",\"consents\":\"azure,quick\"}", "{}", null));
        d = settings.getState();
        check("import: a file with a BOM is read; consents in a file are ignored", "claude".equals(d.quickProvider) && d.consents.isEmpty(), d.consents);
        String keyChanges = importFile(alpha, settingsFile("{}", "{}", "test-only-not-a-key"));
        String stored = callOffEdt(() -> settings.effectiveAzureKey());
        check("import: a key in a file is announced and goes to the password store (in the test folder)",
                keyChanges.contains("An Azure key") && "test-only-not-a-key".equals(stored), keyChanges);
        st = statuses(card);
        check("card: shows the voice key as set (with the imported region)", st.get(1).equals("Voice: Azure Speech key set (westeurope)."), st.get(1));
        callOffEdt(() -> { CodewalkSettings.setAzureKey(null); return null; });
        check("cleanup: the test key is removed again", callOffEdt(CodewalkSettings::azureKey) == null, null);

        // ---- Open Sample Walk: copies the starter into the home folder and opens it
        answer = m -> m.contains("Copy the Codewalk starter") ? 0 : 2;
        DIALOGS.clear();
        Path starter = home.resolve("codewalk-starter");
        edtRun(() -> OpenSampleWalk.run(alpha));
        boolean opened = waitFor(120, () -> openProject(starter) != null);
        check("sample: copied into the home folder and opened as a new project; the first project stays open",
                opened && Files.isDirectory(starter.resolve("walks")) && !alpha.isDisposed(), DIALOGS.toString());
        answer = m -> 2;
        DIALOGS.clear();
        edtRun(() -> OpenSampleWalk.run(alpha));
        check("sample: the second time it says the starter is already there (Cancel: nothing happens)",
                DIALOGS.stream().anyMatch(m -> m.contains("already in")), DIALOGS.toString());

        // ---- the first play hides the card
        Project sp = openProject(starter);
        if (sp != null) {
            CodewalkPanel ps2 = edt(() -> new CodewalkPanel(sp));
            check("first play: the starter's panel opens on the welcome card", welcome(ps2), null);
            waitFor(60, () -> !callEdt(ps2::mcpWalks).isEmpty());
            List<WalkCatalog.Entry> walks = edt(ps2::mcpWalks);
            String walkId = walks.isEmpty() ? "" : walks.get(0).id();
            JsonObject started = edt(() -> ps2.mcpStart(walkId));
            boolean ready = waitFor(90, () -> callEdt(ps2::mcpStatus).get("stateReceived").getAsBoolean());
            check("first play: the sample walk starts (captions, no key)", ready, started + " / " + edt(ps2::mcpStatus).get("statusLine"));
            // R2 #4: the player refuses Discuss before the walk plays (HTTP 200, ok false): the panel says so, no stuck note
            edt(() -> ps2.mcpDiscuss("too early"));
            boolean refused = waitFor(20, () -> callEdt(ps2::mcpStatus).get("statusLine").getAsString().startsWith("Discuss didn't start"));
            check("discuss before the walk plays: the player refuses it and the panel says why (R2 #4)", refused,
                    String.valueOf(edt(ps2::mcpStatus).get("statusLine")));
            CodewalkPanel pa = edt(() -> new CodewalkPanel(alpha));          // another window, on the card by itself
            boolean paCard = welcome(pa);
            edt(() -> ps2.mcpCommand("play", null));
            boolean hid = waitFor(60, () -> !welcome(ps2));
            check("first play: the card hides itself once the walk plays, and stays hidden app-wide",
                    hid && props.getBoolean(WelcomeCard.KEY_HIDDEN, false), edt(ps2::mcpStatus).toString());
            check("first play: another open window that showed the card by itself hides it too (F4)", paCard && !welcome(pa), null);
            edt(() -> render(ps2, 380, "panel-playing.png"));
            // L1 + L2 (found live 8 Dec): the kit's walk keeps its code outside the project root (../../sample-source)
            String[] pc = walks.isEmpty() ? null : plainThenCoded(walks.get(0).file());
            if (pc != null) {
                String want = "sample-source/" + pc[2] + ":" + pc[3];
                edt(() -> ps2.mcpCommand("goto", pc[0]));       // no code: a note
                boolean noted = waitFor(30, () -> callEdt(ps2::mcpStatus).get("statusLine").getAsString().contains("no code"));
                edt(() -> ps2.mcpCommand("goto", pc[1]));       // headless: no page plays the clip, so go on by hand
                boolean onCoded = waitFor(60, () -> codeLine(callEdt(ps2::mcpStatus)).endsWith(want));
                edt(() -> ps2.mcpCommand("pause", null));
                waitFor(30, () -> "paused".equals(callEdt(ps2::mcpStatus).getAsJsonObject("player").get("status").getAsString()));
                JsonObject s2 = edt(ps2::mcpStatus);
                check("follow: a phrase without code is noted, and the next phrase that follows cleanly takes the note away (L2)",
                        noted && onCoded && !s2.get("statusLine").getAsString().contains("no code"), codeLine(s2) + " / " + s2.get("statusLine"));
                // a panel that attaches gets the current phrase in the player's hello, before it has loaded the walk
                String current = codeLine(s2);
                int port = s2.get("port").getAsInt();
                CodewalkPanel ps3 = edt(() -> new CodewalkPanel(sp));
                edt(() -> ps3.mcpAttach(port));
                boolean followed = waitFor(60, () -> !current.isEmpty() && codeLine(callEdt(ps3::mcpStatus)).equals(current));
                JsonObject s3 = edt(ps3::mcpStatus);
                check("follow: the first phrase after attaching opens from the walk's own root (" + current.replaceAll(".*sample-source/", "sample-source/")
                                + "), not \"Not found\" in the project (L1)",
                        followed && current.contains("sample-source/") && !s3.get("statusLine").getAsString().startsWith("Not found"),
                        codeLine(s3) + " / " + s3.get("statusLine"));
                edt(() -> { Disposer.dispose(ps3); return null; });
            } else check("follow: the kit's walk has a phrase without code just before one with code", false, walks.toString());
            // E1 (live review 8 Dec): the Discuss note left the status line only when something else wrote there
            edt(() -> ps2.mcpDiscuss("a test note"));
            boolean discussing = waitFor(30, () -> callEdt(ps2::mcpStatus).get("statusLine").getAsString().contains("press Continue"));
            edt(() -> ps2.mcpCommand("continue", null));
            boolean noteGone = waitFor(60, () -> !callEdt(ps2::mcpStatus).get("statusLine").getAsString().contains("press Continue"));
            check("discuss: the note is shown, and goes once Continue lets the walk go on (E1)", discussing && noteGone,
                    String.valueOf(edt(ps2::mcpStatus).get("statusLine")));
            edt(() -> ps2.mcpCommand("pause", null));
            // F4: a card opened with ? stays when another window hides its own
            edt(() -> { pa.showWelcome(); ps2.showWelcome(); return null; });
            AbstractButton hide2 = edt(() -> button(ps2, "Hide This Card"));
            edt(() -> { hide2.doClick(); return null; });
            check("hide: Hide in one window keeps a card the user opened with ? in another (F4)", !welcome(ps2) && welcome(pa), null);
            AbstractButton hideA = edt(() -> button(pa, "Hide This Card"));
            edt(() -> { hideA.doClick(); Disposer.dispose(pa); return null; });
            edt(ps2::mcpStop);
            check("first play: the player stops", waitFor(60, () -> !callEdt(ps2::mcpStatus).get("connected").getAsBoolean()
                    && !callEdt(ps2::mcpStatus).get("startedByPlugin").getAsBoolean()), null);
            edt(() -> { Disposer.dispose(ps2); return null; });
        } else check("first play: the starter project is open", false, null);

        // ---- nothing outside the plan was run
        List<String> calls = Files.exists(env.resolve("fakes").resolve("calls.log")) ? Files.readAllLines(env.resolve("fakes").resolve("calls.log")) : List.of();
        List<String> made = calls.stream().filter(s -> !s.isBlank()).toList();
        check("no Codex or Claude call except the script's two sign-in checks; WSL only listed (the script, the card, the settings page)",
                made.stream().distinct().sorted().toList().equals(List.of("claude auth status", "codex login status", "wsl -l -q"))
                        && made.stream().filter(c -> !c.equals("wsl -l -q")).count() == 2, calls.toString());
        Files.writeString(results.resolve("state.json"), stateJson(alpha).toString());
    }

    // ================================================================ phase 2: the same folder after a restart
    private void phase2() throws Exception {
        PropertiesComponent props = PropertiesComponent.getInstance();
        check("restart: the notice and the hidden card are remembered", props.getBoolean(CodewalkStartup.KEY_NOTICE, false)
                && props.getBoolean(WelcomeCard.KEY_HIDDEN, false), null);
        Project alpha = open(env.resolve("projects").resolve("alpha"));
        Thread.sleep(10000);
        check("restart: no install notice the second time", installNotices().isEmpty(), installNotices().size() + " notices");
        JsonObject was = JsonParser.parseString(Files.readString(results.resolve("state.json"))).getAsJsonObject();
        JsonObject is = stateJson(alpha);
        check("restart: imported settings and the project's T2 session were saved", was.equals(is), "was " + was + " is " + is);
        CodewalkPanel p = edt(() -> new CodewalkPanel(alpha));
        check("restart: the panel opens on the tabs (the card was hidden by the first play)", !welcome(p), null);
        edt(() -> { Disposer.dispose(p); return null; });
    }

    // ================================================================ helpers
    private JsonObject stateJson(Project alpha) {
        JsonObject o = new JsonObject();
        o.add("app", CodewalkSettings.get().toJson());
        o.add("alpha", CodewalkProjectSettings.get(alpha).toJson());
        return o;
    }

    private String importFile(Project p, String content) throws Exception {
        DIALOGS.clear();
        AtomicBoolean done = new AtomicBoolean();
        VirtualFile vf = write("import.json", content);
        edtRun(() -> SettingsImport.run(p, vf, () -> done.set(true)));
        waitFor(30, () -> done.get() && DIALOGS.stream().anyMatch(m -> m.startsWith("Imported and saved")));
        return DIALOGS.stream().filter(m -> m.startsWith("This file changes:")).findFirst().orElse("");
    }

    private static String settingsFile(String app, String project, String key) {
        return SettingsBundle.toJson(JsonParser.parseString(app).getAsJsonObject(), JsonParser.parseString(project).getAsJsonObject(), key);
    }

    private VirtualFile write(String name, String content) throws Exception {
        Path f = env.resolve("files").resolve(name);
        Files.createDirectories(f.getParent());
        Files.writeString(f, content, StandardCharsets.UTF_8);
        VirtualFile vf = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(f);
        if (vf != null) vf.refresh(false, false);
        return vf;
    }

    private Path project(String name) throws Exception {
        Path p = env.resolve("projects").resolve(name);
        Files.createDirectories(p);
        Files.writeString(p.resolve("README.md"), "# " + name + "\n");
        return p;
    }

    private static Project open(Path dir) throws Exception {
        return edt(() -> ProjectUtil.openOrImport(dir, null, true));
    }

    private static Project openProject(Path dir) {
        for (Project p : ProjectManager.getInstance().getOpenProjects())
            if (p.getBasePath() != null && Path.of(p.getBasePath()).equals(dir)) return p;
        return null;
    }

    private static List<Notification> installNotices() {
        return NOTICES.stream().filter(n -> "Codewalk".equals(n.getGroupId()) && "Codewalk is installed".equals(n.getTitle())).toList();
    }

    private static boolean welcome(CodewalkPanel p) { return callEdt(p::mcpStatus).get("welcome").getAsBoolean(); }

    /** The four status lines (the labels with an icon), once the off-EDT check has finished. */
    private static List<String> statuses(WelcomeCard card) throws Exception {
        edt(() -> { card.refresh(); return null; });
        List<String> s = new ArrayList<>();
        waitFor(60, () -> {
            List<String> now = callEdt(() -> {
                List<String> l = new ArrayList<>();
                for (Component c : all(card))                                    // a status: wrapping text next to an icon
                    if (c instanceof WrapText t && c.getParent() != null && Arrays.stream(c.getParent().getComponents())
                            .anyMatch(x -> x instanceof JBLabel j && j.getIcon() != null)) l.add(t.getText());
                return l;
            });
            if (now.size() == 4 && now.stream().noneMatch(x -> x.startsWith("Checking"))) { s.clear(); s.addAll(now); return true; }
            return false;
        });
        while (s.size() < 4) s.add("(not ready)");
        return s;
    }

    private static String plain(String html) {
        return html.replaceAll("<[^>]+>", "").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").strip();
    }

    private static List<Component> all(Component c) {
        List<Component> l = new ArrayList<>();
        l.add(c);
        if (c instanceof Container k) for (Component ch : k.getComponents()) l.addAll(all(ch));
        return l;
    }

    private static List<String> buttonTexts(JComponent root) {
        return all(root).stream().filter(c -> c instanceof AbstractButton && c.isVisible()).map(c -> ((AbstractButton) c).getText()).toList();
    }

    private static AbstractButton button(JComponent root, String text) {
        return (AbstractButton) all(root).stream().filter(c -> c instanceof AbstractButton b && text.equals(b.getText())).findFirst().orElseThrow();
    }

    private static void layout(Component c) {
        if (c instanceof Container k) { k.doLayout(); for (Component ch : k.getComponents()) layout(ch); }
    }

    /** Lays the component out at this width (its own preferred height), paints it into a PNG in the results folder. */
    private int render(JComponent c, int w, String file) throws Exception {
        c.setSize(w, 2000);
        for (int i = 0; i < 4; i++) {                       // like revalidate(): drop cached sizes, lay out again
            for (Component k : all(c)) k.invalidate();
            layout(c);
            c.setSize(w, Math.max(60, Math.min(2000, c.getPreferredSize().height)));
        }
        for (Component k : all(c)) k.invalidate();
        layout(c);
        BufferedImage img = new BufferedImage(w, c.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(c.getBackground() != null ? c.getBackground() : Color.WHITE);
        g.fillRect(0, 0, w, c.getHeight());
        c.printAll(g);
        g.dispose();
        ImageIO.write(img, "png", results.resolve(file).toFile());
        return c.getHeight();
    }

    /** Texts and buttons that are cut off: past the width, narrower than one line needs, or lower than the wrapped text needs. */
    private static List<String> overflow(JComponent root, int w) {
        List<String> bad = new ArrayList<>();
        for (Component c : all(root)) {
            if (!c.isVisible() || c.getParent() == null || !(c instanceof JBLabel || c instanceof AbstractButton || c instanceof WrapText)) continue;
            Rectangle r = SwingUtilities.convertRectangle(c.getParent(), c.getBounds(), root);
            String name = c instanceof JBLabel j ? plain(j.getText()) : c instanceof AbstractButton b ? b.getText() : ((WrapText) c).getText();
            if (name == null || name.isBlank()) continue;
            if (r.x + r.width > w + 1) bad.add("'" + name + "' ends at " + (r.x + r.width));
            else if (c instanceof WrapText t) { if (t.getPreferredSize().height > t.getHeight() + 1) bad.add("'" + name + "' needs " + t.getPreferredSize().height + " px, has " + t.getHeight()); }
            else if (c.getPreferredSize().width > c.getWidth() + 1) bad.add("'" + name + "' needs " + c.getPreferredSize().width + " px wide, has " + c.getWidth());
        }
        return bad;
    }

    private static String clipboard() {
        return callEdt(() -> CopyPasteManager.getInstance().getContents(DataFlavor.stringFlavor));
    }

    private static <T> T edt(Callable<T> c) throws Exception {
        AtomicReference<T> r = new AtomicReference<>();
        AtomicReference<Throwable> e = new AtomicReference<>();
        ApplicationManager.getApplication().invokeAndWait(() -> { try { r.set(c.call()); } catch (Throwable t) { e.set(t); } }, ModalityState.any());
        if (e.get() instanceof Exception x) throw x;
        if (e.get() != null) throw new RuntimeException(e.get());
        return r.get();
    }

    private static <T> T callEdt(Callable<T> c) {
        try { return edt(c); } catch (Exception e) { throw new RuntimeException(e); }
    }

    interface Step { void run() throws Exception; }

    /** Runs on the EDT; returns what it threw (null = fine), so one failing step does not stop the rest. */
    private static Throwable edtRun(Step s) {
        try { edt(() -> { s.run(); return null; }); return null; } catch (Throwable t) { return t; }
    }

    private static <T> T callOffEdt(Callable<T> c) throws Exception {
        return ApplicationManager.getApplication().executeOnPooledThread(c).get(30, TimeUnit.SECONDS);
    }

    @SuppressWarnings("unchecked")
    private static javax.swing.JComboBox<String> wslCombo(CodewalkConfigurable c) throws Exception {
        java.lang.reflect.Field f = CodewalkConfigurable.class.getDeclaredField("t2Wsl");
        f.setAccessible(true);
        return (javax.swing.JComboBox<String>) f.get(c);
    }

    /** The WSL list as the user sees it: each item through the combo's renderer. EDT. */
    private static List<String> wslItems(CodewalkConfigurable c) throws Exception {
        javax.swing.JComboBox<String> box = wslCombo(c);
        javax.swing.JList<String> list = new javax.swing.JList<>();
        List<String> out = new java.util.ArrayList<>();
        for (int i = 0; i < box.getItemCount(); i++) {
            java.awt.Component r = box.getRenderer().getListCellRendererComponent(list, box.getItemAt(i), i, false, false);
            out.add(r instanceof javax.swing.JLabel l ? l.getText() : String.valueOf(box.getItemAt(i)));
        }
        return out;
    }

    /** In walk order, a phrase without code directly followed by one with code: {plainId, codedId, codedFile, codedStart}. */
    private static String[] plainThenCoded(Path walkFile) throws Exception {
        JsonObject w = JsonParser.parseString(Files.readString(walkFile, StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject prev = null;
        for (var c : w.getAsJsonArray("chapters")) for (var it : c.getAsJsonObject().getAsJsonArray("items"))
            for (var e : it.getAsJsonObject().getAsJsonArray("phrases")) {
                JsonObject p = e.getAsJsonObject();
                if (prev != null && !(prev.get("code") instanceof JsonObject) && p.get("code") instanceof JsonObject k)
                    return new String[]{prev.get("id").getAsString(), p.get("id").getAsString(), k.get("file").getAsString(), String.valueOf(k.get("start").getAsInt())};
                prev = p;
            }
        return null;
    }

    /** The Codewalk highlight in a panel's status as "path:line" (forward slashes), or "". */
    private static String codeLine(JsonObject status) {
        JsonObject e = status.getAsJsonObject("editor");
        return e == null || e.get("file") == null || e.get("file").isJsonNull() ? "" : e.get("file").getAsString().replace('\\', '/') + ":" + e.get("line").getAsInt();
    }

    private static boolean waitFor(int seconds, BooleanSupplier s) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        while (System.nanoTime() < end) {
            try { if (s.getAsBoolean()) return true; } catch (RuntimeException ignored) {}
            Thread.sleep(250);
        }
        try { return s.getAsBoolean(); } catch (RuntimeException e) { return false; }
    }

    private void check(String name, boolean ok, String detail) {
        if (ok) pass++; else fail++;
        line((ok ? "PASS " : "FAIL ") + name + (ok || detail == null ? "" : "  -- " + detail));
    }

    private synchronized void line(String s) {
        out.add(s);
        try { if (results != null) Files.write(results.resolve(phase + ".txt"), out, StandardCharsets.UTF_8); } catch (Exception ignored) {}
    }
}
