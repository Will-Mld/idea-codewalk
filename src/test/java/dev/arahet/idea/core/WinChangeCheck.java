package dev.arahet.idea.core;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/**
 * On real Windows: ✋ Discuss with the real Codex CLI, on a copy of a project. Every new file is accepted.
 * Args: codexExe python engineDir project walkFile phraseId noteFile java plantumlJar model effort [notesFile]
 */
public final class WinChangeCheck {
    public static void main(String[] a) throws Exception {
        Path engine = Path.of(a[2]), project = Path.of(a[3]), walk = Path.of(a[4]);
        WalkIndex w = WalkIndex.load(walk);
        WalkCatalog.Entry e = WalkCatalog.list(project).stream().filter(x -> x.file().equals(walk)).findFirst().orElseThrow();
        PlayerEvent.Phrase at = w.phrase(a[5]);
        WalkChanger.Spec spec = new WalkChanger.Spec(Files.readString(Path.of(a[6])).strip(), walk, e.version(), a[5], at == null ? null : at.text, null, e.walkRoot().toString(), true, a.length > 11 ? Files.readString(Path.of(a[11])) : null);
        String error = null, before = null;
        for (int attempt = 1; attempt <= 2; attempt++) {
            String prompt = WalkChanger.prompt(spec, WalkChanger.takenDiagramIds(walk), error, before);
            AnswerCli.Result r = AnswerCli.run(new AnswerCli.Request(AnswerCli.Kind.CODEX, a[0], a[9], a[10], e.walkRoot(), prompt, null, Duration.ofMinutes(15)));
            System.out.println("try " + attempt + ": agent " + (r.ok() ? "answered" : "FAILED: " + r.error()) + " after " + r.ms() / 1000 + " s");
            if (!r.ok()) System.exit(1);
            before = r.text();
            Files.writeString(project.resolveSibling("answer-" + attempt + ".json"), before);
            try {
                WalkChanger.Change c = WalkChanger.parse(before);
                WalkChanger.checkFiles(c, e.walkRoot(), project);
                System.out.println("reply: " + c.reply() + "\nops " + c.ops().size() + ", diagrams " + c.diagrams().stream().map(WalkChanger.Diagram::id).toList() + ", files " + c.files().stream().map(WalkChanger.NewFile::path).toList());
                if (c.nothing()) System.exit(2);
                WalkChanger.Applied done = WalkChanger.apply(c, spec, project, new WalkChanger.Tools(a[1], engine, a[7], a[8]), "codex (real check)");
                if (done.ok()) { System.out.println("applied: version " + done.version() + ", " + done.file()); System.exit(0); }
                error = done.error();
            } catch (WalkChanger.Refused x) { error = x.getMessage(); }
            System.out.println("refused: " + error);
        }
        System.exit(3);
    }
}
