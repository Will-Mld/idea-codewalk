package dev.arahet.idea.core;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/** On real Windows: prime a quick-answer session with the project overview, then ask through the Codex app and directly. Args: codexExe project walkFile model effort question phrase */
public final class WinQuickCheck {
    public static void main(String[] a) throws Exception {
        Path root = Path.of(a[1]);
        WalkIndex walk = WalkIndex.parse(Files.readString(Path.of(a[2]), StandardCharsets.UTF_8));
        QuickContext.Pack pack = QuickContext.build(root, walk);
        System.out.println("pack: " + pack.text().length() + " chars, full " + pack.fullFiles() + ", links-only " + pack.linkedFiles());
        AnswerCli.Primed pr = AnswerCli.primeCodex(a[0], a[3], a[4], root, QuickContext.primePrompt(pack), Duration.ofSeconds(240));
        System.out.println("prime: " + (pr.threadId() != null ? "OK " + pr.threadId() : "FAILED " + pr.error()) + " in " + pr.ms() + " ms");
        if (pr.threadId() == null) System.exit(1);
        String app = AnswerCli.codexAppAddress(System.getenv("CODEX_HOME"), System.getProperty("user.home"));
        String prompt = AnswerCli.primedPrompt(a[5], a[6], null, null);
        for (int i = 0; i < 2; i++) {
            AnswerCli.Result r = AnswerCli.run(new AnswerCli.Request(AnswerCli.Kind.CODEX, a[0], a[3], a[4], root, prompt, pr.threadId(),
                    Duration.ofSeconds(180), i == 0 ? app : null, null, true));
            System.out.println((i == 0 ? "via app" : "direct") + ": " + (r.ok() ? "OK" : "FAILED " + r.error()) + " in " + r.ms() + " ms " + r.via());
            if (r.ok()) System.out.println("  " + r.text().replace('\n', ' ').substring(0, Math.min(420, r.text().length())));
        }
        if (app != null) {
            AnswerCli.Result r = AnswerCli.run(new AnswerCli.Request(AnswerCli.Kind.CODEX, a[0], a[3], a[4], root,
                    AnswerCli.primedPrompt("Which file holds the player's state, and what are its main states?", "The player owns all walk state; pages only render it.", null, null),
                    pr.threadId(), Duration.ofSeconds(180), app, null, true));
            System.out.println("2nd question via app: " + (r.ok() ? "OK" : "FAILED " + r.error()) + " in " + r.ms() + " ms");
            if (r.ok()) System.out.println("  " + r.text().replace('\n', ' ').substring(0, Math.min(420, r.text().length())));
        }
    }
}
