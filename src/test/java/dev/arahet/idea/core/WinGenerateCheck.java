package dev.arahet.idea.core;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

/** On real Windows: write a short walk for a tiny project with Codex, then validate. Args: codexExe python engineDir project model effort java plantumlJar */
public final class WinGenerateCheck {
    public static void main(String[] a) throws Exception {
        Path engine = Path.of(a[2]), project = Path.of(a[3]);
        String tpl = Files.readString(engine.resolve("prompts/create-walk.md")), add = Files.readString(engine.resolve("prompts/accuracy-addendum.md"));
        String name = "tiny-overview";
        String prompt = WalkGenerator.prompt(tpl, true, add, new WalkGenerator.Spec(project.toString(), engine.toString(), a[1], name,
                "A developer new to these two modules: what they do and how they fit.", "About 2 minutes: 2 chapters, 8 to 12 phrases, one small diagram.",
                "1. Overview\n2. The two modules", a[6], a[7]));
        Path log = project.resolveSibling("generate.log"), last = project.resolveSibling("generate.report.txt");
        Files.writeString(project.resolveSibling("generate.prompt.md"), prompt);
        long t0 = System.currentTimeMillis();
        Process p = WalkGenerator.start(WalkGenerator.command(AnswerCli.Kind.CODEX, a[0], a[4], a[5], project, last), project, prompt, log);
        boolean done = p.waitFor(40, TimeUnit.MINUTES);
        if (!done) { p.descendants().forEach(ProcessHandle::destroyForcibly); p.destroyForcibly(); }
        System.out.println("agent " + (done ? "exit " + p.exitValue() : "TIMEOUT") + " after " + (System.currentTimeMillis() - t0) / 1000 + " s");
        Path walk = project.resolve("walks").resolve(name).resolve(name + ".walk.json");
        System.out.println("walk written: " + Files.isRegularFile(walk));
        if (Files.isRegularFile(walk)) {
            String[] v = WalkGenerator.validate(a[1], engine, walk, project);
            System.out.println("validate ok: " + v[0]);
            System.out.println(v[1].length() > 600 ? v[1].substring(0, 600) : v[1]);
            try (var s = Files.walk(walk.getParent())) { s.forEach(f -> System.out.println("  " + walk.getParent().relativize(f))); }
        }
        if (Files.isRegularFile(last)) System.out.println("report:\n" + Files.readString(last));
    }
}
