package dev.arahet.idea.core;

import java.nio.file.Path;
import java.time.Duration;

/** On real Windows: one quick answer per CLI, and optionally a resume. Args: kind exe workDir model effort [session] */
public final class WinAnswerCheck {
    public static void main(String[] a) {
        AnswerCli.Kind kind = AnswerCli.Kind.valueOf(a[0]);
        String session = a.length > 5 && !a[5].isBlank() ? a[5] : null;
        String prompt = session != null
                ? "Plugin resume check: reply with exactly the word RESUMED and nothing else."
                : a.length > 7 ? AnswerCli.prompt(a[6], a[7], null, null, false)
                : AnswerCli.prompt("What does this class keep track of?", "The player owns all walk state; pages only render it.",
                        "codewalk.py:590-601", null, false);
        // optional: -Dapp=auto (Codex app service, if running) or -Dwsl=<distro> (Claude in WSL)
        String app = "auto".equals(System.getProperty("app")) ? AnswerCli.codexAppAddress(System.getenv("CODEX_HOME"), System.getProperty("user.home")) : null;
        String wsl = System.getProperty("wsl");
        AnswerCli.Result r = AnswerCli.run(new AnswerCli.Request(kind, a[1], a[3].isBlank() ? null : a[3], a[4].isBlank() ? null : a[4],
                Path.of(a[2]), prompt, session, Duration.ofSeconds(180), app, wsl));
        System.out.println((r.ok() ? "OK " : "FAILED ") + kind + (session != null ? " resume" : " quick") + " in " + r.ms() + " ms" + (r.ok() && !r.via().isEmpty() ? " " + r.via() : "")
                + (app != null ? " [app " + app + "]" : "") + (wsl != null ? " [wsl " + wsl + "]" : ""));
        System.out.println(r.ok() ? r.text().substring(0, Math.min(500, r.text().length())) : r.error());
        System.exit(r.ok() ? 0 : 1);
    }
}
