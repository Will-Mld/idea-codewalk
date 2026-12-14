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
import javax.swing.JEditorPane;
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
    static {                                                    // before any tree is made: it keeps its first icons
        for (String k : List.of("Tree.collapsedIcon", "Tree.expandedIcon")) javax.swing.UIManager.put(k, new javax.swing.Icon() {     // this theme's own arrows can't be painted without a component
            @Override public void paintIcon(Component c, java.awt.Graphics g, int x, int y) { g.setColor(java.awt.Color.DARK_GRAY); g.drawString(k.contains("collapsed") ? "▸" : "▾", x, y + 9); }
            @Override public int getIconWidth() { return 9; }
            @Override public int getIconHeight() { return 9; }
        });
    }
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
        WelcomeCard card = edt(() -> new WelcomeCard(alpha, () -> hiddenByCard.set(true), () -> {}));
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
            // and the player is in it: two commands sent at once can arrive in either order (12 Dec: Continue came first)
            boolean discussing = waitFor(30, () -> callEdt(ps2::mcpStatus).get("statusLine").getAsString().contains("press Continue")
                    && "discussing".equals(callEdt(ps2::mcpStatus).getAsJsonObject("player").get("status").getAsString()));
            edt(() -> ps2.mcpCommand("continue", null));
            boolean noteGone = waitFor(60, () -> !callEdt(ps2::mcpStatus).get("statusLine").getAsString().contains("press Continue"));
            check("discuss: the note is shown, and goes once Continue lets the walk go on (E1)", discussing && noteGone,
                    String.valueOf(edt(ps2::mcpStatus).get("statusLine")));
            edt(() -> ps2.mcpCommand("pause", null));
            // Ask opens the Q&A tab (and takes the welcome card away); it stays until the walk goes on, then Contents is back
            java.util.function.Supplier<String> status = () -> callEdt(ps2::mcpStatus).getAsJsonObject("player").get("status").getAsString();
            waitFor(30, () -> "paused".equals(status.get()));
            com.intellij.ui.components.JBTabbedPane tabs = edt(() -> com.intellij.util.ui.UIUtil.findComponentOfType(ps2, com.intellij.ui.components.JBTabbedPane.class));
            javax.swing.JTextField askField = edt(() -> com.intellij.util.ui.UIUtil.findComponentsOfType(ps2, javax.swing.JTextField.class).stream().filter(Component::isVisible).findFirst().orElseThrow());
            AbstractButton askButton = edt(() -> button(ps2, "Ask"));
            edt(() -> ps2.mcpCommand("play", null));
            boolean contents0 = waitFor(60, () -> "playing".equals(status.get())) && callEdt(tabs::getSelectedIndex) == 0;
            edt(() -> { askField.setText("What is this line for?"); askButton.doClick(); return null; });
            boolean toQa = waitFor(30, () -> callEdt(tabs::getSelectedIndex) == 1), pausedByAsk = waitFor(10, () -> "paused".equals(status.get()));
            Thread.sleep(1500);
            check("ask: a question during play pauses the walk and opens the Q&A tab, which stays open",
                    contents0 && toQa && pausedByAsk && callEdt(tabs::getSelectedIndex) == 1, contents0 + " " + toQa + " " + status.get());
            edt(() -> ps2.mcpCommand("play", null));
            check("ask: Play goes back to Contents", waitFor(30, () -> "playing".equals(status.get()) && callEdt(tabs::getSelectedIndex) == 0), status.get());
            edt(() -> { tabs.setSelectedIndex(1); return null; });
            edt(() -> ps2.mcpCommand("next", null));
            Thread.sleep(2500);
            check("ask: a Q&A tab opened by hand while the walk plays stays open at the next phrase", callEdt(tabs::getSelectedIndex) == 1, status.get());
            edt(() -> ps2.mcpCommand("pause", null));
            waitFor(30, () -> "paused".equals(status.get()));
            edt(() -> { tabs.setSelectedIndex(0); ps2.showWelcome(); askField.setText("And this one?"); askButton.doClick(); return null; });
            check("ask: with the welcome card open, a question closes it and shows the Q&A tab",
                    waitFor(30, () -> !welcome(ps2) && callEdt(tabs::getSelectedIndex) == 1), welcome(ps2) + " " + callEdt(tabs::getSelectedIndex));
            // Go deeper pressed while the quick answer is still on its way (live report 12 Dec: it seemed to stop), and asked at once
            CodewalkSettings.Data ds = CodewalkSettings.get().getState();
            CodewalkProjectSettings.Data deeperSet = CodewalkProjectSettings.get(sp).getState();
            String consents0 = ds.consents, claude0 = ds.claudeExe, provider0 = ds.quickProvider;
            Path claudeFake = env.resolve("fakes").resolve("claude.fake");
            ds.quickProvider = "claude"; ds.claudeExe = env.resolve("fakes").resolve("claude.exe").toString();
            deeperSet.t2Provider = "none"; deeperSet.t2Session = ""; deeperSet.t2Wsl = "";
            answer = m -> m.contains("Allow?") ? 0 : 2;
            AbstractButton deeperButton = edt(() -> button(ps2, "Go deeper"));
            JEditorPane qaPane = edt(() -> (JEditorPane) all(ps2).stream().filter(c -> c instanceof JEditorPane e && e.getText().contains("deeper:")).findFirst().orElseThrow());
            int asked = callEdt(ps2::mcpStatus).getAsJsonArray("qa").size();
            edt(() -> { askField.setText("No session yet"); deeperButton.doClick(); return null; });
            Thread.sleep(1000);
            check("go deeper at once: without a session the panel says so, keeps the typed text and asks nothing",
                    callEdt(ps2::mcpStatus).get("statusLine").getAsString().startsWith("No Go deeper session set") && callEdt(askField::getText).equals("No session yet")
                            && callEdt(ps2::mcpStatus).getAsJsonArray("qa").size() == asked, String.valueOf(callEdt(ps2::mcpStatus).get("statusLine")));
            deeperSet.t2Provider = "claude"; deeperSet.t2Session = "test-session";
            Files.writeString(claudeFake, "signedIn=1\r\nquickMs=4000\r\ndeeperMs=12000\r\n");
            edt(() -> { askField.setText("Both at once?"); askButton.doClick(); return null; });
            boolean noteOld = waitFor(10, () -> !callEdt(ps2::mcpStatus).get("statusLine").getAsString().startsWith("No Go deeper session set"));
            check("go deeper at once: that note goes with the next question", noteOld, String.valueOf(callEdt(ps2::mcpStatus).get("statusLine")));
            boolean quickOn = waitFor(30, () -> lastQa(ps2, "Both at once?", "note").contains("claude quick is answering"));
            String qid = lastQa(ps2, "Both at once?", "qid");
            edt(() -> { qaPane.fireHyperlinkUpdate(new javax.swing.event.HyperlinkEvent(qaPane, javax.swing.event.HyperlinkEvent.EventType.ACTIVATED, null, "deeper:" + qid)); return null; });
            String both = lastQa(ps2, "Both at once?", "note");
            check("go deeper during a quick answer: both are shown as on their way", quickOn && both.contains("claude quick is answering") && both.contains("Go deeper: claude (test-session) is answering"), both);
            boolean quickIn = waitFor(60, () -> lastQa(ps2, "Both at once?", "answer").equals("QUICK ANSWER"));
            String after = lastQa(ps2, "Both at once?", "note");
            boolean stillShown = callEdt(qaPane::getText).replaceAll("\\s+", " ").contains("Go deeper: claude (test-session) is answering");   // the pane wraps its HTML
            check("go deeper during a quick answer: the quick answer arrives and Go deeper is still shown as on its way", quickIn && stillShown && after.contains("Go deeper: claude (test-session) is answering")
                    && !after.contains("quick"), lastQa(ps2, "Both at once?", "answer") + " / " + after);
            edt(() -> render(ps2, 380, "panel-go-deeper.png"));
            check("go deeper during a quick answer: the deeper answer arrives", waitFor(60, () -> lastQa(ps2, "Both at once?", "answer").equals("DEEPER ANSWER"))
                    && lastQa(ps2, "Both at once?", "note").isEmpty(), lastQa(ps2, "Both at once?", "answer") + " / " + lastQa(ps2, "Both at once?", "note"));
            Files.writeString(claudeFake, "signedIn=1\r\nquickMs=9000\r\ndeeperMs=500\r\n");
            edt(() -> { askField.setText("Deeper first?"); askButton.doClick(); return null; });
            waitFor(30, () -> lastQa(ps2, "Deeper first?", "note").contains("claude quick is answering"));
            edt(() -> ps2.mcpGoDeeper(lastQa(ps2, "Deeper first?", "qid")));
            boolean deeperIn = waitFor(60, () -> lastQa(ps2, "Deeper first?", "answer").equals("DEEPER ANSWER"));
            boolean quickEnded = waitFor(60, () -> lastQa(ps2, "Deeper first?", "note").isEmpty());
            Thread.sleep(1500);
            check("go deeper before the quick answer is in: a quick answer that comes later does not replace the deeper one",
                    deeperIn && quickEnded && lastQa(ps2, "Deeper first?", "answer").equals("DEEPER ANSWER"), lastQa(ps2, "Deeper first?", "answer") + " / " + lastQa(ps2, "Deeper first?", "note"));
            long quickBefore = answerCalls(false), deeperBefore = answerCalls(true);
            edt(() -> { tabs.setSelectedIndex(0); askField.setText("Straight to it?"); deeperButton.doClick(); return null; });
            boolean direct = waitFor(60, () -> lastQa(ps2, "Straight to it?", "answer").equals("DEEPER ANSWER"));
            check("go deeper at once: the question goes to the session without a quick answer, and the Q&A tab opens",
                    direct && answerCalls(false) == quickBefore && answerCalls(true) == deeperBefore + 1 && callEdt(tabs::getSelectedIndex) == 1 && callEdt(askField::getText).isEmpty(),
                    direct + " quick " + (answerCalls(false) - quickBefore) + " deeper " + (answerCalls(true) - deeperBefore));
            changeChecks(sp, ps2, tabs, qaPane, claudeFake);
            shareChecks(sp, ps2, alpha, pa);
            Files.writeString(claudeFake, "signedIn=1\r\n");
            ds.consents = consents0; ds.claudeExe = claude0; ds.quickProvider = provider0;
            deeperSet.t2Provider = "none"; deeperSet.t2Session = "";
            answer = m -> 2;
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
        List<String> made = calls.stream().filter(s -> !s.isBlank() && !s.startsWith("claude -p")).toList();   // the answers asked for above are counted there
        check("no Codex or Claude call except the script's two sign-in checks; WSL only listed (the script, the card, the settings page)",
                made.stream().distinct().sorted().toList().equals(List.of("claude auth status", "codex login status", "wsl -l -q"))
                        && made.stream().filter(c -> !c.equals("wsl -l -q")).count() == 2, calls.toString());
        Files.writeString(results.resolve("state.json"), stateJson(alpha).toString());
    }

    /** Voice on/off, and a walk that goes from one project to another as a file. {@code p} plays the starter's walk. */
    private void shareChecks(Project sp, CodewalkPanel p, Project listener, CodewalkPanel lp) throws Exception {
        java.util.function.Supplier<String> line = () -> callEdt(p::mcpStatus).get("statusLine").getAsString();
        int port = edt(p::mcpStatus).get("port").getAsInt();
        javax.swing.JCheckBox voice = edt(() -> (javax.swing.JCheckBox) button(p, "Voice"));
        javax.swing.JComboBox<?> whose = edt(() -> (javax.swing.JComboBox<?>) all(p).stream().filter(c -> c instanceof javax.swing.JComboBox<?> b && String.valueOf(b.getSelectedItem()).endsWith("Neural")).findFirst().orElseThrow());
        check("voice: on at first, and the player says so", callEdt(voice::isSelected) && player(port).get("sound").getAsBoolean(), player(port).toString());
        edt(() -> p.mcpCommand("play", null));
        waitFor(30, () -> "playing".equals(player(port).get("status").getAsString()));
        edt(() -> { voice.doClick(); return null; });
        boolean off = waitFor(20, () -> !player(port).get("sound").getAsBoolean());
        check("voice: the tick box switches it off while the walk plays, and the walk goes on", off && !callEdt(whose::isEnabled) && "playing".equals(player(port).get("status").getAsString())
                && !PropertiesComponent.getInstance().getBoolean("arahet.codewalk.sound", true), player(port).toString());
        edt(() -> render(p, 380, "panel-voice-off.png"));

        // ---- the script (the caption) folds and unfolds; the walk goes on
        javax.swing.JToggleButton fold = edt(() -> (javax.swing.JToggleButton) all(p).stream().filter(c -> "script-toggle".equals(c.getName())).findFirst().orElseThrow());
        javax.swing.JTextArea script = edt(() -> (javax.swing.JTextArea) all(p).stream().filter(c -> "script-text".equals(c.getName())).findFirst().orElseThrow());
        java.util.function.BooleanSupplier scriptShown = () -> callEdt(() -> javax.swing.SwingUtilities.getAncestorOfClass(javax.swing.JScrollPane.class, script).isVisible());
        java.util.function.IntSupplier topHeight = () -> callEdt(() -> ((java.awt.BorderLayout) p.getLayout()).getLayoutComponent(java.awt.BorderLayout.NORTH).getPreferredSize().height);
        int unfoldedH = topHeight.getAsInt();
        edt(() -> render(p, 380, "panel-script-unfolded.png"));
        check("script: it starts unfolded, with a header 'Script', an accessible name and a tooltip", scriptShown.getAsBoolean() && !callEdt(p::scriptFolded) && callEdt(fold::getText).equals("▾ Script") && !callEdt(script::getText).isBlank()
                && callEdt(() -> fold.getAccessibleContext().getAccessibleName()).equals("Script") && callEdt(fold::getToolTipText).startsWith("Fold the script") && callEdt(fold::isFocusable), callEdt(fold::getText));
        edt(() -> { fold.doClick(); return null; });
        check("script: a click folds it, the contents below get the space, and the walk goes on", !scriptShown.getAsBoolean() && callEdt(p::scriptFolded) && callEdt(fold::getText).equals("▸ Script") && callEdt(fold::getToolTipText).startsWith("Unfold the script")
                && topHeight.getAsInt() < unfoldedH - 40 && "playing".equals(player(port).get("status").getAsString()) && PropertiesComponent.getInstance().getBoolean("arahet.codewalk.scriptFolded", false), unfoldedH + " -> " + topHeight.getAsInt());
        edt(() -> render(p, 380, "panel-script-folded.png"));
        Thread.sleep(2500);
        check("script: while folded the player goes on and the text is still there when it is unfolded", "playing".equals(player(port).get("status").getAsString()) && !callEdt(script::getText).isBlank(), callEdt(script::getText));
        CodewalkPanel other = edt(() -> new CodewalkPanel(sp));
        check("script: folded is remembered for all projects (a new panel starts folded)", callEdt(other::scriptFolded), null);
        edt(() -> { Disposer.dispose(other); return null; });
        check("script: the arrow is reached by keyboard (Space presses it)", callEdt(() -> fold.getInputMap(JComponent.WHEN_FOCUSED).get(javax.swing.KeyStroke.getKeyStroke("pressed SPACE")) != null), null);
        edt(() -> { fold.doClick(); return null; });
        check("script: a second click unfolds it, and that is remembered too", scriptShown.getAsBoolean() && !callEdt(p::scriptFolded) && topHeight.getAsInt() > unfoldedH - 40 && !PropertiesComponent.getInstance().getBoolean("arahet.codewalk.scriptFolded", false), null);

        // ---- Contents folds too: the whole part with the Q&A, and the tree to its chapter titles
        javax.swing.JToggleButton foldContents = edt(() -> (javax.swing.JToggleButton) all(p).stream().filter(c -> "contents-toggle".equals(c.getName())).findFirst().orElseThrow());
        javax.swing.JCheckBox chaptersBox = edt(() -> (javax.swing.JCheckBox) all(p).stream().filter(c -> "chapters-only".equals(c.getName())).findFirst().orElseThrow());
        javax.swing.JTree tree = edt(() -> (javax.swing.JTree) all(p).stream().filter(c -> c instanceof javax.swing.JTree).findFirst().orElseThrow());
        javax.swing.JTabbedPane lower = edt(() -> (javax.swing.JTabbedPane) all(p).stream().filter(c -> c instanceof javax.swing.JTabbedPane).findFirst().orElseThrow());
        java.util.function.BooleanSupplier lowerShown = () -> callEdt(() -> lower.getParent().isVisible());
        PropertiesComponent settings = PropertiesComponent.getInstance();
        int chapters = callEdt(() -> tree.getModel().getChildCount(tree.getModel().getRoot())), allRows = callEdt(tree::getRowCount);
        java.util.function.IntSupplier openChapters = () -> callEdt(() -> { int n = 0; Object top = tree.getModel().getRoot(); for (int i = 0; i < chapters; i++) if (tree.isExpanded(new javax.swing.tree.TreePath(new Object[]{top, tree.getModel().getChild(top, i)}))) n++; return n; });
        check("contents: it starts unfolded with every chapter open", lowerShown.getAsBoolean() && callEdt(foldContents::getText).equals("▾ Contents") && !callEdt(chaptersBox::isSelected) && openChapters.getAsInt() == chapters && chapters > 2, chapters + " chapters, " + allRows + " rows");
        edt(() -> { chaptersBox.doClick(); return null; });
        check("contents: Chapters only leaves the titles and the chapter that is playing, and is remembered", openChapters.getAsInt() == 1 && callEdt(tree::getRowCount) < allRows && callEdt(tree::getSelectionPath) != null
                && callEdt(() -> tree.isVisible(tree.getSelectionPath())) && settings.getBoolean("arahet.codewalk.chaptersOnly", false), openChapters.getAsInt() + " open, " + callEdt(tree::getRowCount) + " rows");
        edt(() -> render(p, 380, "panel-chapters-only.png"));
        Object chapterNow = callEdt(() -> tree.getSelectionPath().getPathComponent(1));
        edt(() -> { button(p, "⏭").doClick(); return null; });
        check("contents: in the next chapter, that one opens and the last one folds", waitFor(30, () -> callEdt(() -> tree.getSelectionPath() != null && tree.getSelectionPath().getPathComponent(1) != chapterNow)) && openChapters.getAsInt() == 1, openChapters.getAsInt() + " open");
        edt(() -> { chaptersBox.doClick(); return null; });
        check("contents: without it every chapter is open again", openChapters.getAsInt() == chapters && callEdt(tree::getRowCount) == allRows && !settings.getBoolean("arahet.codewalk.chaptersOnly", false), callEdt(tree::getRowCount) + " rows");
        edt(() -> { foldContents.doClick(); return null; });
        check("contents: the arrow folds the whole part, the walk goes on, and it is remembered", !lowerShown.getAsBoolean() && callEdt(foldContents::getText).equals("▸ Contents") && !callEdt(chaptersBox::isVisible)
                && waitFor(30, () -> "playing".equals(player(port).get("status").getAsString())) && settings.getBoolean("arahet.codewalk.contentsFolded", false), player(port).toString());
        edt(() -> render(p, 380, "panel-contents-folded.png"));
        edt(() -> { var m = CodewalkPanel.class.getDeclaredMethod("showTab", int.class); m.setAccessible(true); m.invoke(p, 1); return null; });
        check("contents: an answer opens the folded part on Q&A, only for now", lowerShown.getAsBoolean() && callEdt(lower::getSelectedIndex) == 1 && settings.getBoolean("arahet.codewalk.contentsFolded", false), null);
        edt(() -> p.mcpCommand("pause", null)); waitFor(30, () -> "paused".equals(player(port).get("status").getAsString()));
        edt(() -> p.mcpCommand("play", null));
        check("contents: when the walk goes on it is folded again", waitFor(30, () -> !lowerShown.getAsBoolean()) && callEdt(lower::getSelectedIndex) == 0, null);
        edt(() -> { foldContents.doClick(); return null; });
        check("contents: a second click unfolds it, and that is remembered too", lowerShown.getAsBoolean() && callEdt(chaptersBox::isVisible) && !settings.getBoolean("arahet.codewalk.contentsFolded", false), null);

        // ---- the whole name of a walk as a tooltip, on the closed list and on every row
        javax.swing.JComboBox<?> list = edt(() -> (javax.swing.JComboBox<?>) all(p).stream().filter(c -> c instanceof javax.swing.JComboBox<?> b && b.getSelectedItem() instanceof WalkCatalog.Entry).findFirst().orElseThrow());
        WalkCatalog.Entry chosen = (WalkCatalog.Entry) callEdt(list::getSelectedItem);
        check("walks: the closed list has the whole name with its version as a tooltip", callEdt(list::getToolTipText).equals(chosen.tooltip()) && chosen.tooltip().contains("(version " + chosen.version() + ")") && chosen.tooltip().contains(chosen.title()), callEdt(list::getToolTipText));
        boolean rows = callEdt(() -> {
            for (int i = 0; i < list.getItemCount(); i++) {
                WalkCatalog.Entry e = (WalkCatalog.Entry) list.getItemAt(i);
                @SuppressWarnings("unchecked") javax.swing.ListCellRenderer<Object> r = (javax.swing.ListCellRenderer<Object>) list.getRenderer();
                if (!e.tooltip().equals(((JComponent) r.getListCellRendererComponent(new javax.swing.JList<>(), e, i, false, false)).getToolTipText())) return false;
            }
            return list.getItemCount() > 0 && list.getPopupMenuListeners().length > 0;
        });
        check("walks: every row of the open list has it too", rows, null);
        dev.arahet.idea.core.PlayerClient page = dev.arahet.idea.core.PlayerClient.forTest(port, ev -> {});       // what the player's page or another client does
        JsonObject on = new JsonObject(); on.addProperty("value", "on");
        page.commandReply("sound", on, null).get();
        check("voice: switched on elsewhere, the panel shows it", waitFor(20, () -> callEdt(voice::isSelected) && callEdt(whose::isEnabled)), null);
        Object m = edt(() -> p.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).get(javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_M, 0)));
        javax.swing.Action byKey = edt(() -> p.getActionMap().get(m));
        edt(() -> { byKey.actionPerformed(new java.awt.event.ActionEvent(p, 0, "m")); return null; });
        boolean keyOff = waitFor(20, () -> !player(port).get("sound").getAsBoolean());
        edt(() -> { byKey.actionPerformed(new java.awt.event.ActionEvent(p, 0, "m")); return null; });
        check("voice: the M key switches it off and on", keyOff && waitFor(20, () -> player(port).get("sound").getAsBoolean()) && PropertiesComponent.getInstance().getBoolean("arahet.codewalk.sound", true), null);
        edt(() -> p.mcpCommand("pause", null));

        // ---- export: one recording of the walk's first phrase is in the author's cache
        WalkCatalog.Entry mine = WalkCatalog.list(Path.of(sp.getBasePath())).get(0);
        JsonObject first = JsonParser.parseString(Files.readString(mine.file())).getAsJsonObject().getAsJsonArray("chapters").get(0).getAsJsonObject().getAsJsonArray("items").get(0).getAsJsonObject().getAsJsonArray("phrases").get(0).getAsJsonObject();
        String key = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest((callEdt(whose::getSelectedItem) + "\n" + first.get("text").getAsString()).getBytes(StandardCharsets.UTF_8))).substring(0, 24);
        Path cache;
        try (var s = Files.list(env.resolve("system").resolve("arahet-codewalk"))) { cache = s.filter(d -> d.getFileName().toString().startsWith(sp.getName() + "-")).findFirst().orElseThrow().resolve("tts-cache"); }
        Files.createDirectories(cache);
        Files.write(cache.resolve(key + ".mp3"), "ID3 a clip".getBytes(StandardCharsets.UTF_8));
        Files.writeString(cache.resolve(key + ".json"), "{\"durationSec\": 2.0}");
        Path file = env.resolve("files").resolve("a walk.codewalk.zip");
        Files.createDirectories(file.getParent());
        List<dev.arahet.idea.core.WalkShare.Plan> plans = new CopyOnWriteArrayList<>();
        ShareWalk.exportAnswer = plan -> { plans.add(plan); return new ShareWalk.Choice(true, dev.arahet.idea.core.WalkShare.Record.NONE, true, file); };
        edtRun(p::exportWalk);
        boolean exported = waitFor(60, () -> NOTICES.stream().anyMatch(n -> n.getContent().startsWith("Walk exported: ")));
        check("export: the dialog gets the numbers, and the notice says what is in the file", exported && plans.size() == 1 && plans.get(0).recorded() == 1 && plans.get(0).phrases() > 10 && plans.get(0).codeFiles() > 2
                && Files.size(file) > 1000 && NOTICES.stream().anyMatch(n -> n.getContent().contains("1 of " + plans.get(0).phrases() + " phrases recorded")), plans + " " + DIALOGS);
        edt(() -> render(new ShareWalk.ExportForm(plans.get(0), true).panel, 640, "export-dialog.png"));
        ShareWalk.ExportForm form = edt(() -> new ShareWalk.ExportForm(plans.get(0), false));
        check("export: recordings and code are not ticked by themselves, and recording more needs a key", !form.audio.isSelected() && !form.code.isSelected() && !form.record.isVisible()
                && form.toRecord() == dev.arahet.idea.core.WalkShare.Record.NONE, null);
        ShareWalk.ExportForm keyed = edt(() -> new ShareWalk.ExportForm(plans.get(0), true));
        List<Object> picks = edt(() -> { List<Object> l = new ArrayList<>(); l.add(keyed.toRecord()); keyed.audio.doClick(); for (int i = 0; i < keyed.record.getItemCount(); i++) { keyed.record.setSelectedIndex(i); l.add(keyed.toRecord()); } return l; });
        check("export: with a key it can record the missing phrases or all of them again", picks.toString().equals("[NONE, NONE, MISSING, ALL]"), picks.toString());
        List<String> labels = edt(() -> { List<String> l = new ArrayList<>(); for (int i = 0; i < keyed.record.getItemCount(); i++) l.add(keyed.record.getItemAt(i)); return l; });
        check("export: the choices that record say how long it takes", labels.size() == 3 && labels.get(0).equals("Use the recordings there are") && labels.get(1).endsWith(", " + dev.arahet.idea.core.WalkShare.duration(plans.get(0).estimateMissingSec()) + ")")
                && labels.get(2).endsWith(", " + dev.arahet.idea.core.WalkShare.duration(plans.get(0).estimateAllSec()) + ")") && plans.get(0).estimateMissingSec() > 0, labels.toString());
        line("INFO export choices: " + labels);

        // ---- the walk shows code, the project has no public address: leaving the code out is asked about
        check("export: the sample project has no repository address (so the question applies)", plans.get(0).repository() == null && ShareWalk.needsCodeQuestion(plans.get(0), false) && !ShareWalk.needsCodeQuestion(plans.get(0), true), String.valueOf(plans.get(0).repository()));
        long notices0 = NOTICES.stream().filter(n -> n.getContent().startsWith("Walk exported: ")).count();
        Path bare = env.resolve("files").resolve("without code.codewalk.zip");
        ShareWalk.exportAnswer = plan -> new ShareWalk.Choice(false, dev.arahet.idea.core.WalkShare.Record.NONE, false, bare);
        DIALOGS.clear();
        answer = q -> 2;                                                                // Cancel
        edtRun(p::exportWalk);
        boolean asked0 = waitFor(60, () -> DIALOGS.stream().anyMatch(d -> d.contains("no public address")));
        Thread.sleep(2000);
        check("export: the question names the reason; Cancel exports nothing", asked0 && DIALOGS.get(0).contains("nobody else can import the walk") && !Files.exists(bare)
                && NOTICES.stream().filter(n -> n.getContent().startsWith("Walk exported: ")).count() == notices0, DIALOGS.toString());
        line("INFO code question: " + (DIALOGS.isEmpty() ? "" : DIALOGS.get(0)));
        answer = q -> 1;                                                                // Export without them
        edtRun(p::exportWalk);
        check("export: 'Export without them' exports without code", waitFor(60, () -> NOTICES.stream().filter(n -> n.getContent().startsWith("Walk exported: ")).count() == notices0 + 1) && Files.exists(bare)
                && NOTICES.stream().anyMatch(n -> n.getContent().contains("without code.codewalk.zip") && n.getContent().contains(", no code files)")), NOTICES.toString());
        Files.delete(bare);
        answer = q -> 0;                                                                // Add the code files
        edtRun(p::exportWalk);
        check("export: 'Add the code files' puts them in", waitFor(60, () -> NOTICES.stream().filter(n -> n.getContent().startsWith("Walk exported: ")).count() == notices0 + 2) && Files.exists(bare)
                && NOTICES.stream().anyMatch(n -> n.getContent().contains("without code.codewalk.zip") && n.getContent().matches("(?s).*, \\d+ code files\\)\\..*")), NOTICES.toString());
        DIALOGS.clear();
        ShareWalk.exportAnswer = plan -> new ShareWalk.Choice(false, dev.arahet.idea.core.WalkShare.Record.NONE, true, env.resolve("files").resolve("ticked.codewalk.zip"));
        edtRun(p::exportWalk);
        check("export: with the code ticked there is no question", waitFor(60, () -> Files.exists(env.resolve("files").resolve("ticked.codewalk.zip"))) && DIALOGS.stream().noneMatch(d -> d.contains("no public address")), DIALOGS.toString());
        ShareWalk.exportAnswer = plan -> { plans.add(plan); return new ShareWalk.Choice(true, dev.arahet.idea.core.WalkShare.Record.NONE, true, file); };

        // ---- import into another project
        Path root = Path.of(listener.getBasePath());
        int before = WalkCatalog.list(root).size();
        ShareWalk.importAnswer = file;
        java.util.function.ToIntFunction<String> answer0 = answer;
        DIALOGS.clear();
        answer = q -> 1;
        edtRun(lp::importWalk);
        boolean asked = waitFor(60, () -> DIALOGS.stream().anyMatch(d -> d.startsWith("Import \"")));
        Thread.sleep(1500);
        check("import: it says what comes in and where; Cancel adds nothing", asked && DIALOGS.get(0).contains("code files it shows come with it") && DIALOGS.get(0).contains("for 1 of ") && DIALOGS.get(0).contains("only from people you trust")
                && WalkCatalog.list(root).size() == before && !Files.exists(root.resolve("walks").resolve(mine.file().getParent().getFileName().toString()).resolve("audio")), DIALOGS.toString());
        line("INFO import question: " + (DIALOGS.isEmpty() ? "" : DIALOGS.get(0).replace("\n", " / ")));
        answer = q -> 0;
        edt(() -> { lp.showWelcome(); return null; });
        edtRun(lp::importWalk);
        java.util.function.Supplier<String> there = () -> callEdt(lp::mcpStatus).get("statusLine").getAsString();
        boolean imported = waitFor(60, () -> there.get().startsWith("Imported \""));
        List<WalkCatalog.Entry> now = WalkCatalog.list(root);
        WalkCatalog.Entry got = now.stream().filter(e -> dev.arahet.idea.core.WalkShare.recorded(e.file())).findFirst().orElse(null);
        check("import: the walk is in the other project, playable and selected, and the welcome card is gone", imported && now.size() == before + 1 && got != null && got.playable() && got.version() == mine.version() && !welcome(lp)
                && waitFor(20, () -> callEdt(lp::mcpWalks).stream().anyMatch(e -> e.file().equals(got.file()))), there.get() + " " + now + " " + DIALOGS);
        edtRun(lp::importWalk);
        check("import: the same file again is recognized, nothing is added", waitFor(60, () -> there.get().startsWith("This walk is here already")) && WalkCatalog.list(root).size() == now.size(), there.get());
        if (got != null) {
            edtRun(() -> { for (javax.swing.JComboBox<?> c : combos(lp)) for (int i = 0; i < c.getItemCount(); i++) if (c.getItemAt(i) instanceof WalkCatalog.Entry e && e.file().equals(got.file())) c.setSelectedIndex(i); button(lp, "Start").doClick(); });
            boolean started = waitFor(60, () -> callEdt(lp::mcpStatus).get("stateReceived").getAsBoolean());
            check("import: it starts with the recorded voice, without any key", started && player(edt(lp::mcpStatus).get("port").getAsInt()).get("soundReady").getAsBoolean(), there.get());
            edt(lp::mcpStop);
            waitFor(30, () -> !callEdt(lp::mcpStatus).get("startedByPlugin").getAsBoolean());
        }
        // ---- a second file with the same walk name: Replace / Keep both / Cancel
        java.util.function.Function<String, Path> another = suffix -> {                 // the author's walk gets a new title; the file made from it
            try {
                JsonObject w = JsonParser.parseString(Files.readString(mine.file())).getAsJsonObject();
                w.addProperty("title", w.get("title").getAsString() + suffix);
                Files.writeString(mine.file(), w.toString());
                Path f = env.resolve("files").resolve("second" + suffix.replaceAll("\\W", "") + ".codewalk.zip");
                long n0 = NOTICES.stream().filter(n -> n.getContent().startsWith("Walk exported: ")).count();
                ShareWalk.exportAnswer = plan -> new ShareWalk.Choice(true, dev.arahet.idea.core.WalkShare.Record.NONE, true, f);
                edtRun(p::exportWalk);
                if (!waitFor(60, () -> NOTICES.stream().filter(n -> n.getContent().startsWith("Walk exported: ")).count() > n0)) throw new IllegalStateException("no export");
                return f;
            } catch (Exception e) { throw new RuntimeException(e); }
        };
        Path second = another.apply(" (second)");
        ShareWalk.exportAnswer = null;
        WalkCatalog.Entry old = got;
        String oldTitle = old == null ? "" : old.title();
        Path oldFolder = old == null ? root : old.file().getParent();
        ShareWalk.importAnswer = second;
        DIALOGS.clear();
        answer = q -> 2;                                                                // Cancel
        edtRun(lp::importWalk);
        boolean asked2 = waitFor(60, () -> DIALOGS.stream().anyMatch(d -> d.contains("has this walk already")));
        Thread.sleep(1500);
        check("import: a walk with the same name asks, says which version is there, and Cancel changes nothing", asked2 && DIALOGS.get(0).contains("in walks/" + oldFolder.getFileName() + " (version " + (old == null ? 0 : old.version()) + ")") && DIALOGS.get(0).contains("Replace moves that whole folder to walks/.replaced/")
                && DIALOGS.get(0).contains("Keep both adds this one as walks/") && ShareWalk.REPLACE.equals("Replace") && ShareWalk.KEEP_BOTH.equals("Keep both")
                && WalkCatalog.list(root).size() == now.size() && WalkCatalog.list(root).stream().anyMatch(e -> e.title().equals(oldTitle)) && !Files.exists(root.resolve("walks").resolve(".replaced")), DIALOGS.toString());
        line("INFO replace question: " + (DIALOGS.isEmpty() ? "" : DIALOGS.get(0).replace("\n", " / ")));
        if (got != null) {                                                              // the old walk is open in the player: Replace stops it first
            edtRun(() -> { for (javax.swing.JComboBox<?> c : combos(lp)) for (int i = 0; i < c.getItemCount(); i++) if (c.getItemAt(i) instanceof WalkCatalog.Entry e && e.file().equals(got.file())) c.setSelectedIndex(i); button(lp, "Start").doClick(); });
            check("replace: the old walk plays", waitFor(60, () -> callEdt(lp::mcpStatus).get("stateReceived").getAsBoolean()), there.get());
        }
        answer = q -> 0;                                                                // Replace
        edtRun(lp::importWalk);
        boolean replaced = waitFor(60, () -> there.get().contains("The old one is in walks/.replaced/"));
        List<WalkCatalog.Entry> afterReplace = WalkCatalog.list(root);
        Path trash = root.resolve("walks").resolve(".replaced");
        List<Path> kept = Files.isDirectory(trash) ? Files.list(trash).toList() : List.of();
        check("replace: the new walk is in place, the old one is whole in walks/.replaced/, and the list shows one walk", replaced && afterReplace.size() == now.size() && afterReplace.stream().anyMatch(e -> e.title().equals(oldTitle + " (second)"))
                && afterReplace.stream().noneMatch(e -> e.title().equals(oldTitle)) && kept.size() == 1 && kept.get(0).getFileName().toString().startsWith(oldFolder.getFileName() + "-") && Files.isDirectory(kept.get(0).resolve("audio"))
                && Files.readString(kept.get(0).resolve(old.file().getFileName())).contains(oldTitle) && there.get().contains(".replaced"), there.get() + " " + afterReplace + " " + kept);
        check("replace: the player that had the old walk open was stopped first", got == null || waitFor(30, () -> !callEdt(lp::mcpStatus).get("startedByPlugin").getAsBoolean() && !callEdt(lp::mcpStatus).get("connected").getAsBoolean()), there.get());
        check("replace: a notice says where the old walk is", NOTICES.stream().anyMatch(n -> n.getContent().startsWith("Walk replaced. The old one is in walks/.replaced/")), NOTICES.toString());
        Path third = another.apply(" (third)");
        ShareWalk.exportAnswer = null;
        ShareWalk.importAnswer = third;
        answer = q -> 1;                                                                // Keep both
        edtRun(lp::importWalk);
        boolean both = waitFor(60, () -> WalkCatalog.list(root).size() == now.size() + 1);
        List<WalkCatalog.Entry> afterBoth = WalkCatalog.list(root);
        check("import: Keep both adds the walk beside the other one, and the .replaced folder is not touched", both && afterBoth.stream().anyMatch(e -> e.title().endsWith("(second)")) && afterBoth.stream().anyMatch(e -> e.title().endsWith("(third)"))
                && Files.list(trash).count() == 1 && there.get().startsWith("Imported \""), afterBoth + " " + there.get());
        // ---- a change to an older version while a newer one is in its folder: asked before any agent starts
        WalkCatalog.Entry older = afterBoth.stream().filter(e -> e.title().endsWith("(second)")).findFirst().orElse(null);
        Path newerFile = older == null ? null : older.file().resolveSibling("newer.walk.json");
        if (older != null) {
            JsonObject nw = JsonParser.parseString(Files.readString(older.file())).getAsJsonObject();
            nw.addProperty("version", older.version() + 1);
            Files.writeString(newerFile, nw.toString());
            int v = older.version();
            String wanted = "You are on version " + v + ", but version " + (v + 1) + " is newer. A change to version " + v + " won't contain what version " + (v + 1) + " changed.";
            edtRun(() -> { for (javax.swing.JComboBox<?> c : combos(lp)) for (int i = 0; i < c.getItemCount(); i++) if (c.getItemAt(i) instanceof WalkCatalog.Entry e && e.file().equals(older.file())) c.setSelectedIndex(i); button(lp, "Start").doClick(); });
            check("newer: the older version plays", waitFor(60, () -> callEdt(lp::mcpStatus).get("stateReceived").getAsBoolean()), there.get());
            java.util.function.IntSupplier logged = () -> { try { return Files.readAllLines(env.resolve("fakes").resolve("calls.log")).size(); } catch (java.io.IOException e) { return -1; } };
            java.util.function.Supplier<String> qaText = () -> callEdt(lp::mcpStatus).toString();
            int calls0 = logged.getAsInt();
            edt(() -> lp.mcpCommand("play", null));
            waitFor(30, () -> "playing".equals(callEdt(lp::mcpStatus).getAsJsonObject("player").get("status").getAsString()));
            DIALOGS.clear();
            answer = q -> q.contains("is newer") ? 2 : 1;                                // Cancel
            discuss(lp, "Fix one");
            boolean asked1 = waitFor(60, () -> DIALOGS.stream().anyMatch(d -> d.contains("is newer")));
            Thread.sleep(1500);
            check("newer: the question names both versions; Cancel starts no agent and sends nothing", asked1 && DIALOGS.get(0).equals(wanted) && logged.getAsInt() == calls0 && !qaText.get().contains("Fix one") && ShareWalk.class != null
                    && there.get().contains("Nothing was changed") && callEdt(() -> all(lp).stream().anyMatch(c -> c instanceof javax.swing.JTextField f && f.getText().equals("Fix one"))), DIALOGS + " " + there.get());
            // "Make this change" under an answer: after a Cancel the link is still there, so that it can be pressed again
            boolean linkStays = edt(() -> {
                JsonObject q = JsonParser.parseString("{\"id\": \"link-test\", \"text\": \"Explain it better\", \"answer\": {\"text\": \"A draft.\"}}").getAsJsonObject();
                var put = CodewalkPanel.class.getDeclaredMethod("put", JsonObject.class); put.setAccessible(true); put.invoke(lp, q);
                var from = CodewalkPanel.class.getDeclaredMethod("changeFrom", JsonObject.class); from.setAccessible(true); from.invoke(lp, q);
                var render = CodewalkPanel.class.getDeclaredMethod("renderQa"); render.setAccessible(true); render.invoke(lp);
                return all(lp).stream().anyMatch(c -> c instanceof javax.swing.JEditorPane e && e.getText().contains("change:link-test"));
            });
            check("newer: after a Cancel, 'Make this change' is still offered under the answer", linkStays && DIALOGS.stream().filter(d -> d.contains("is newer")).count() == 2 && logged.getAsInt() == calls0, DIALOGS.toString());
            DIALOGS.clear();
            answer = q -> q.contains("is newer") ? 1 : 1;                                // Change version anyway
            discuss(lp, "Fix three");
            check("newer: 'Change version anyway' goes on as before", waitFor(60, () -> qaText.get().contains("Fix three")) && DIALOGS.stream().anyMatch(d -> d.contains("is newer")), qaText.get());
            waitFor(60, () -> qaText.get().contains("Nothing was changed") || qaText.get().contains("Version "));
            DIALOGS.clear();
            answer = q -> q.contains("is newer") ? 0 : 1;                                // Switch
            discuss(lp, "Fix two");
            boolean switched = waitFor(60, () -> there.get().contains("Version " + (v + 1) + " is loaded") || there.get().contains("Switching to version " + (v + 1)));
            check("newer: Switch opens the newer version, keeps the note in the field and sends nothing", switched && !qaText.get().contains("Fix two") && callEdt(() -> all(lp).stream().anyMatch(c -> c instanceof javax.swing.JTextField f && f.getText().equals("Fix two"))), there.get());
            edt(lp::mcpStop);
            waitFor(30, () -> !callEdt(lp::mcpStatus).get("startedByPlugin").getAsBoolean());
            com.intellij.openapi.ui.TestDialogManager.setTestInputDialog(com.intellij.openapi.ui.TestInputDialog.DEFAULT);
            Files.deleteIfExists(newerFile);
        } else check("newer: the older version is in the list", false, afterBoth.toString());
        answer = q -> 0;
        Path broken = env.resolve("files").resolve("broken.zip");
        Files.writeString(broken, "this is no zip");
        ShareWalk.importAnswer = broken;
        DIALOGS.clear();
        edtRun(lp::importWalk);
        check("import: a broken file is refused with a reason", waitFor(60, () -> DIALOGS.stream().anyMatch(d -> d.contains("not a valid walk file"))) && WalkCatalog.list(root).size() == afterBoth.size(), DIALOGS.toString());
        ShareWalk.importAnswer = null; ShareWalk.exportAnswer = null;
        answer = answer0;
    }

    private static List<javax.swing.JComboBox<?>> combos(JComponent root) {
        List<javax.swing.JComboBox<?>> l = new ArrayList<>();
        for (Component c : all(root)) if (c instanceof javax.swing.JComboBox<?> b) l.add(b);
        return l;
    }

    /** The state that a running player reports itself. */
    private static JsonObject player(int port) {
        return JsonParser.parseString(dev.arahet.idea.core.PlayerClient.forTest(port, ev -> {}).getText("/api/state")).getAsJsonObject().getAsJsonObject("state");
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

    /** A field of the newest question with this text, from the panel's status; "" when absent. */
    private static String lastQa(CodewalkPanel p, String question, String field) {
        String v = "";
        for (var e : callEdt(p::mcpStatus).getAsJsonArray("qa")) {
            JsonObject q = e.getAsJsonObject();
            if (question.equals(q.get("text").getAsString())) v = q.has(field) && !q.get(field).isJsonNull() ? q.get(field).getAsString() : "";
        }
        return v;
    }

    // ---- ✋ Discuss: an agent (the fake Claude) changes the walk that plays
    private void discuss(CodewalkPanel p, String note) {
        com.intellij.openapi.ui.TestDialogManager.setTestInputDialog(m -> note);
        callEdt(() -> { button(p, "✋ Discuss").doClick(); return null; });
    }

    private void nextAnswer(int n, String json) throws java.io.IOException { Files.writeString(env.resolve("fakes").resolve("change." + n + ".json"), json, StandardCharsets.UTF_8); }

    private void changeChecks(Project sp, CodewalkPanel p, com.intellij.ui.components.JBTabbedPane tabs, JEditorPane qaPane, Path claudeFake) throws Exception {
        CodewalkSettings.Data ds = CodewalkSettings.get().getState();
        String gen0 = ds.genProvider;
        java.util.function.Supplier<String> line = () -> callEdt(p::mcpStatus).get("statusLine").getAsString();
        java.util.function.Supplier<JsonObject> player = () -> callEdt(p::mcpStatus).getAsJsonObject("player");
        java.util.function.BooleanSupplier paused = () -> !"playing".equals(player.get().get("status").getAsString());
        Path walk = edt(p::mcpWalks).get(0).file(), dir = walk.getParent();
        String original = Files.readString(walk), stem = walk.getFileName().toString().replace(".walk.json", "");
        ds.genProvider = "claude";
        Files.writeString(claudeFake, "signedIn=1\r\nchangeMs=3000\r\n");
        edt(() -> p.mcpCommand("pause", null));
        waitFor(30, paused);
        String here = player.get().get("phraseId").getAsString();
        String insert = "{\"reply\": \"%s\", \"ops\": [{\"op\": \"insert_after\", \"phrase\": \"%s\", \"phrases\": [{\"id\": \"%s\", \"text\": \"%s\"}]}]}";

        long calls0 = answerCalls(false);
        answer = m -> 1;                                                          // Not Now
        discuss(p, "Not allowed?");
        boolean no = waitFor(30, () -> lastQa(p, "✋ Not allowed?", "note").startsWith("Nothing was changed: you didn't allow"));
        check("change: without the consent nothing runs, and the Q&A tab says so", no && answerCalls(false) == calls0 && callEdt(tabs::getSelectedIndex) == 1, lastQa(p, "✋ Not allowed?", "note"));
        edt(() -> p.mcpDiscuss("from an agent"));
        Thread.sleep(3000);
        check("change: a Discuss over MCP only leaves the note (no agent runs)", answerCalls(false) == calls0, null);

        answer = m -> m.contains("Allow?") ? 0 : 1;
        edt(() -> { tabs.setSelectedIndex(0); return null; });
        nextAnswer(1, insert.formatted("I tried.", "no-such-phrase", "new.p1", "x"));      // refused: the agent is asked once more, with the reason
        nextAnswer(2, insert.formatted("Added one phrase.", here, "new.p1", "This phrase is new."));
        discuss(p, "Add a phrase here");
        boolean working = waitFor(30, () -> lastQa(p, "✋ Add a phrase here", "note").contains("claude is changing the walk"));
        check("change: Discuss opens the Q&A tab and shows that the agent works, with a Cancel link", working && callEdt(tabs::getSelectedIndex) == 1
                && callEdt(qaPane::getText).contains("cancel:change-"), lastQa(p, "✋ Add a phrase here", "note"));
        edt(() -> render(p, 380, "panel-changing.png"));
        boolean loaded = waitFor(90, () -> line.get().startsWith("Version 2 is loaded: press Continue"));
        String said = lastQa(p, "✋ Add a phrase here", "answer");
        check("change: the new version is written, checked and loaded; the Q&A tab says what changed", loaded && said.contains("Added one phrase.") && said.contains("Version 2: " + stem + ".v2.walk.json"),
                line.get() + " / " + said + " / " + lastQa(p, "✋ Add a phrase here", "note"));
        edt(() -> render(p, 380, "panel-changed.png"));
        String prompts = Files.readString(env.resolve("fakes").resolve("change-prompts.log"));
        check("change: a refused answer is sent back with the reason; the agent has read-only tools", prompts.contains("could not be used: ") && prompts.contains("no-such-phrase not found")
                && prompts.contains("Add a phrase here") && prompts.contains("phrase " + here) && Files.readAllLines(env.resolve("fakes").resolve("calls.log")).stream().filter(c -> c.startsWith("claude -p"))
                .allMatch(c -> c.contains("--tools Read,Grep,Glob") && !c.contains("Write") && !c.contains("Edit")), null);
        check("change: the old version is untouched, no draft is left", Files.readString(walk).equals(original) && names(dir).stream().noneMatch(n -> n.contains("rejected") || n.endsWith(".tmp")), names(dir).toString());
        javax.swing.JTree toc = edt(() -> com.intellij.util.ui.UIUtil.findComponentOfType(p, javax.swing.JTree.class));
        check("change: Contents has the new phrase, and the walk list has version 2 selected", waitFor(30, () -> callEdt(() -> treeText(toc)).contains("This phrase is new."))
                && waitFor(30, () -> callEdt(() -> selectedWalk(p)).contains("(version 2)")), callEdt(() -> selectedWalk(p)));
        check("change: the new phrase can be played", waitFor(30, () -> !callEdt(() -> p.mcpCommand("goto", "new.p1")).has("error")) && waitFor(30, () -> "new.p1".equals(player.get().get("phraseId").getAsString())), line.get());

        // a new file: asked first; "no" changes nothing
        edt(() -> p.mcpCommand("pause", null)); waitFor(30, paused);
        Path code = edt(p::mcpWalks).get(0).walkRoot(), made = code.resolve("notes").resolve("example.md");
        String withFile = "{\"reply\": \"Added an example file.\", \"ops\": [{\"op\": \"insert_after\", \"phrase\": \"new.p1\", \"phrases\": [{\"id\": \"new.p2\", \"text\": \"Here is the example.\", "
                + "\"code\": {\"file\": \"notes/example.md\", \"start\": 1, \"end\": 1, \"anchor\": \"Example\"}}]}], \"files\": [{\"path\": \"notes/example.md\", \"content\": \"Example\\n\"}]}";
        Files.writeString(claudeFake, "signedIn=1\r\nchangeMs=300\r\n");
        nextAnswer(1, withFile);
        DIALOGS.clear();
        discuss(p, "With a file, refused");
        boolean kept = waitFor(60, () -> lastQa(p, "✋ With a file, refused", "note").contains("you didn't allow the new files"));
        check("change: a new file is asked about first, by name; No creates nothing and changes nothing", kept && DIALOGS.stream().anyMatch(m -> m.contains("notes/example.md")) && !Files.exists(made.getParent())
                && names(dir).stream().noneMatch(n -> n.contains(".v3.")) && DIALOGS.stream().noneMatch(m -> m.contains("Be careful")), DIALOGS.toString());
        nextAnswer(1, withFile.replace("notes/example.md", "CLAUDE.md"));
        DIALOGS.clear();
        discuss(p, "With an agent file");
        boolean warned = waitFor(60, () -> lastQa(p, "✋ With an agent file", "note").contains("you didn't allow the new files"));
        check("change: a file that agents or build tools act on is named in a warning; No creates nothing", warned && DIALOGS.stream().anyMatch(m -> m.contains("Be careful with CLAUDE.md: build tools or coding agents read such a file by themselves")) && !Files.exists(code.resolve("CLAUDE.md"))
                && names(dir).stream().noneMatch(n -> n.contains(".v3.")), DIALOGS.toString());
        answer = m -> 0;
        nextAnswer(1, withFile);
        discuss(p, "With a file");
        check("change: Yes creates the file and the phrase that shows it", waitFor(60, () -> line.get().startsWith("Version 3 is loaded")) && Files.isRegularFile(made)
                && lastQa(p, "✋ With a file", "answer").contains("New files: notes/example.md"), line.get() + " / " + lastQa(p, "✋ With a file", "note"));

        // Cancel ends the agent
        Files.writeString(claudeFake, "signedIn=1\r\nchangeMs=20000\r\n");
        nextAnswer(1, insert.formatted("Too late.", here, "new.p3", "Never."));
        discuss(p, "Cancel me");
        waitFor(30, () -> lastQa(p, "✋ Cancel me", "note").contains("is changing the walk"));
        String cid = lastQa(p, "✋ Cancel me", "qid");
        discuss(p, "A second one");
        check("change: one change at a time", waitFor(20, () -> line.get().startsWith("One change at a time")) && lastQa(p, "✋ A second one", "qid").isEmpty(), line.get());
        edt(() -> { qaPane.fireHyperlinkUpdate(new javax.swing.event.HyperlinkEvent(qaPane, javax.swing.event.HyperlinkEvent.EventType.ACTIVATED, null, "cancel:" + cid)); return null; });
        Thread.sleep(2500);
        boolean gone = ProcessHandle.allProcesses().noneMatch(h -> h.info().command().orElse("").equalsIgnoreCase(env.resolve("fakes").resolve("claude.exe").toString()));
        check("change: Cancel ends the agent and changes nothing", lastQa(p, "✋ Cancel me", "note").startsWith("Canceled") && gone && names(dir).stream().noneMatch(n -> n.contains(".v4.")), lastQa(p, "✋ Cancel me", "note") + " gone " + gone);
        Files.deleteIfExists(env.resolve("fakes").resolve("change.1.json"));

        // ready while the walk plays: it is not cut off, the new version loads at the pause
        Files.writeString(claudeFake, "signedIn=1\r\nchangeMs=4000\r\n");
        nextAnswer(1, insert.formatted("Added while playing.", here, "new.p4", "Made while it played."));
        discuss(p, "While it plays");
        waitFor(30, () -> lastQa(p, "✋ While it plays", "note").contains("is changing the walk"));
        edt(() -> p.mcpCommand("goto", here));
        boolean waits = waitFor(60, () -> line.get().startsWith("Version 4 is ready: it loads when the walk pauses")) && "playing".equals(player.get().get("status").getAsString());
        edt(() -> p.mcpCommand("pause", null));
        check("change: ready during play, it waits for the pause and then loads", waits && waitFor(30, () -> line.get().startsWith("Version 4 is loaded")), waits + " / " + line.get());
        edt(() -> p.mcpCommand("play", null));
        check("change: the note goes when the walk goes on", waitFor(30, () -> "playing".equals(player.get().get("status").getAsString()) && !line.get().startsWith("Version 4")), line.get());
        edt(() -> p.mcpCommand("pause", null)); waitFor(30, paused);

        // an answer that changes nothing, and a coding session that listens
        Files.writeString(claudeFake, "signedIn=1\r\nchangeMs=300\r\n");
        nextAnswer(1, "{\"reply\": \"The parser is in a.py.\", \"ops\": []}");
        discuss(p, "Only a question");
        check("change: a question gets its answer, and no new version", waitFor(60, () -> lastQa(p, "✋ Only a question", "answer").contains("The parser is in a.py.")) && names(dir).stream().noneMatch(n -> n.contains(".v5.")), null);
        // a request for a change typed as a question (live report 13 Dec: Ask and Go deeper explained it, and nothing was made)
        Path fakes = env.resolve("fakes"), promptLog = fakes.resolve("change-prompts.log");
        javax.swing.JTextField askField = edt(() -> com.intellij.util.ui.UIUtil.findComponentsOfType(p, javax.swing.JTextField.class).stream().filter(Component::isVisible).findFirst().orElseThrow());
        Files.writeString(claudeFake, "signedIn=1\r\nchangeMs=300\r\nquickMs=300\r\ndeeperMs=300\r\n");
        Files.writeString(fakes.resolve("quick.txt"), "CODEWALK-CHANGE");
        nextAnswer(1, insert.formatted("Added from Ask.", here, "new.p5", "Asked for in the question field."));
        edt(() -> { askField.setText("Add an example here"); button(p, "Ask").doClick(); return null; });
        boolean fromAsk = waitFor(90, () -> line.get().startsWith("Version 5 is loaded"));
        check("ask: a request for a change is passed on and made, without pressing Discuss", fromAsk && lastQa(p, "✋ Add an example here", "answer").contains("Added from Ask.")
                && lastQa(p, "Add an example here", "answer").startsWith("You asked for a change, so I passed it on"), line.get() + " / " + lastQa(p, "Add an example here", "answer") + " / " + lastQa(p, "✋ Add an example here", "note"));
        edt(() -> render(p, 380, "panel-ask-change.png"));
        Files.writeString(fakes.resolve("deeper.txt"), "CODEWALK-CHANGE\nUse the parser in a.py, line 3.");
        nextAnswer(1, insert.formatted("Added from Go deeper.", here, "new.p6", "Asked for with Go deeper."));
        edt(() -> { askField.setText("Add a bigger example"); button(p, "Go deeper").doClick(); return null; });
        check("go deeper: a request for a change is made too, with what the session found out as notes", waitFor(90, () -> line.get().startsWith("Version 6 is loaded"))
                && Files.readString(promptLog).contains("<notes>\nUse the parser in a.py, line 3.\n</notes>"), line.get() + " / " + lastQa(p, "✋ Add a bigger example", "note"));
        Files.writeString(fakes.resolve("quick.txt"), "You could add a phrase about the parser.");
        nextAnswer(1, insert.formatted("Added from the link.", here, "new.p7", "Asked for with the link."));
        edt(() -> { askField.setText("What is missing?"); button(p, "Ask").doClick(); return null; });
        boolean plain = waitFor(60, () -> lastQa(p, "What is missing?", "answer").startsWith("You could add"));
        Thread.sleep(1500);
        check("ask: an ordinary answer changes nothing, and offers the change as a link", plain && names(dir).stream().noneMatch(n -> n.contains(".v7.")) && callEdt(qaPane::getText).contains("change:" + lastQa(p, "What is missing?", "qid")), null);
        String linkId = lastQa(p, "What is missing?", "qid");
        edt(() -> { qaPane.fireHyperlinkUpdate(new javax.swing.event.HyperlinkEvent(qaPane, javax.swing.event.HyperlinkEvent.EventType.ACTIVATED, null, "change:" + linkId)); return null; });
        check("ask: the link makes the change, with the answer as notes", waitFor(90, () -> line.get().startsWith("Version 7 is loaded")) && Files.readString(promptLog).contains("<notes>\nYou could add a phrase about the parser.\n</notes>")
                && !callEdt(qaPane::getText).contains("change:" + linkId), line.get() + " / " + lastQa(p, "✋ What is missing?", "note"));
        Files.writeString(fakes.resolve("quick.txt"), "CODEWALK-CHANGE");
        int dialogs = DIALOGS.size();
        edt(() -> p.mcpAsk("Add something over MCP"));
        check("ask: over MCP a request for a change starts nothing and opens no dialog", waitFor(60, () -> lastQa(p, "Add something over MCP", "answer").startsWith("This asks for a change. Press Discuss"))
                && DIALOGS.size() == dialogs && lastQa(p, "✋ Add something over MCP", "qid").isEmpty(), lastQa(p, "Add something over MCP", "answer") + " / " + lastQa(p, "Add something over MCP", "note"));
        long calls1 = answerCalls(false);
        int port = edt(p::mcpStatus).get("port").getAsInt();
        Thread listener = new Thread(() -> { try { new java.net.URI("http://127.0.0.1:" + port + "/api/wait?after=9999&timeout=25").toURL().openStream().readAllBytes(); } catch (Exception ignored) {} });
        listener.setDaemon(true); listener.start();
        Thread.sleep(1500);
        discuss(p, "For the session");
        check("change: a listening coding session gets the note; no second author is started", waitFor(30, () -> lastQa(p, "✋ For the session", "note").startsWith("A coding session is listening")) && answerCalls(false) == calls1,
                lastQa(p, "✋ For the session", "note"));
        com.intellij.openapi.ui.TestDialogManager.setTestInputDialog(com.intellij.openapi.ui.TestInputDialog.DEFAULT);
        ds.genProvider = gen0;
    }

    private static List<String> names(Path dir) throws java.io.IOException { try (var s = Files.walk(dir)) { return s.map(f -> f.getFileName().toString()).toList(); } }

    private static String selectedWalk(CodewalkPanel p) {
        return com.intellij.util.ui.UIUtil.findComponentsOfType(p, javax.swing.JComboBox.class).stream().map(javax.swing.JComboBox::getSelectedItem).filter(x -> x instanceof WalkCatalog.Entry).map(String::valueOf).findFirst().orElse("");
    }

    private static String treeText(javax.swing.JTree t) {
        StringBuilder s = new StringBuilder();
        var e = ((javax.swing.tree.DefaultMutableTreeNode) t.getModel().getRoot()).depthFirstEnumeration();
        while (e.hasMoreElements()) s.append(e.nextElement()).append('\n');
        return s.toString();
    }

    /** How many answers the fake Claude was asked for: in the Go deeper session, or quick ones. */
    private long answerCalls(boolean deeper) throws java.io.IOException {
        return Files.readAllLines(env.resolve("fakes").resolve("calls.log")).stream().filter(c -> c.startsWith("claude -p") && c.contains("--resume") == deeper).count();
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
