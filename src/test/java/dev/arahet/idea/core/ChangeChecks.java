package dev.arahet.idea.core;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;

/** ✋ Discuss: what the agent is told, what is refused in its answer, and applying it with the shipped engine. */
final class ChangeChecks {
    private ChangeChecks() {}

    private static String refused(String answer) {
        try { WalkChanger.parse(answer); return null; } catch (WalkChanger.Refused e) { return e.getMessage(); }
    }

    private static String refusedPath(String path, Path code, Path project) throws Exception {
        JsonObject f = new JsonObject(), o = new JsonObject();
        f.addProperty("path", path); f.addProperty("content", "x");
        var files = new com.google.gson.JsonArray(); files.add(f);
        o.addProperty("reply", "ok"); o.add("files", files);
        WalkChanger.Change c = WalkChanger.parse(o.toString());
        try { WalkChanger.checkFiles(c, code, project); return null; } catch (WalkChanger.Refused e) { return e.getMessage(); }
    }

    /** Every file under a folder with its content: to see that a failed change left nothing behind. */
    private static TreeMap<String, String> snapshot(Path dir) throws Exception {
        TreeMap<String, String> m = new TreeMap<>();
        try (var w = Files.walk(dir)) { for (Path p : (Iterable<Path>) w::iterator) m.put(dir.relativize(p).toString(), Files.isRegularFile(p) ? Files.readString(p) : "dir"); }
        return m;
    }

    static void run(String python, boolean windows) throws Exception {
        // ---- the answer
        WalkChanger.Change c = WalkChanger.parse("Here it is:\n```json\n{\"reply\": \"Done.\", \"ops\": [{\"op\": \"delete\", \"phrase\": \"p1\"}], \"files\": [{\"path\": \"a\\\\b.md\", \"content\": \"x\"}]}\n```\n");
        CoreChecks.check("change: an answer in a fence is read; a Windows path is taken as a/b", c.reply().equals("Done.") && c.ops().size() == 1 && c.changesWalk()
                && c.diagrams().isEmpty() && c.files().get(0).path().equals("a/b.md"));
        CoreChecks.check("change: an answer without a change is one", WalkChanger.parse("{\"reply\": \"It is the parser.\", \"ops\": null}").nothing());
        CoreChecks.check("change: no JSON, broken JSON, no reply, an unknown or engine-only operation, wrong types: refused with a reason",
                "the answer has no JSON object".equals(refused("I can't do that.")) && refused("{\"reply\": \"x\", \"ops\": [}").startsWith("the answer is not valid JSON")
                        && refused("{\"ops\": []}").contains("reply") && refused("{\"reply\":\"x\",\"ops\":[{\"op\":\"run\"}]}").contains("\"run\"")
                        && refused("{\"reply\":\"x\",\"ops\":[{\"op\":\"add_diagram\"}]}").contains("add_diagram") && refused("{\"reply\":\"x\",\"ops\":{}}").contains("must be a list")
                        && refused("{\"reply\":\"x\",\"ops\":[3]}") != null && refused("{\"reply\":\"x\",\"files\":[{\"path\":\"a\"}]}").contains("content")
                        && refused("{\"reply\":\"x\",\"diagrams\":[{\"id\":\"../x\",\"puml\":\"y\"}]}").contains("letters") && refused(null) != null);

        // ---- the request
        WalkChanger.Spec told = new WalkChanger.Spec("Add the error case", Path.of("walks/w/w.walk.json"), 2, "c1.p2", "The parser starts.", "Parsing", "/proj/code", true, null), noted = new WalkChanger.Spec("Add it", Path.of("w.walk.json"), 1, null, null, null, "/proj", true, "Use a.py:3");
        String p = WalkChanger.prompt(told, new java.util.TreeSet<>(Set.of("d1", "d2")), null, null), again = WalkChanger.prompt(told, Set.of(), "c1.p9 not found", "{\"reply\": \"old\"}");
        CoreChecks.check("change: the agent gets the request, the walk, the place and the taken diagram ids; the second try says what was wrong",
                p.contains("Add the error case") && p.contains("w.walk.json") && p.contains("(version 2)") && p.contains("phrase c1.p2 in \"Parsing\": \"The parser starts.\"") && p.contains("d1, d2")
                        && !p.contains("could not be used") && again.contains("could not be used: c1.p9 not found") && again.contains("{\"reply\": \"old\"}"));

        CoreChecks.check("change: notes from Ask or Go deeper reach the agent, as something to check; without notes nothing is said",
                WalkChanger.prompt(noted, Set.of(), null, null).contains("<notes>\nUse a.py:3\n</notes>") && !p.contains("<notes>"));
        // ---- Ask and Go deeper tell a request for a change from a question
        CoreChecks.check("ask: an answer that starts with the change word is a request for a change; its notes are kept",
                "".equals(AnswerCli.changeNotes("CODEWALK-CHANGE")) && "".equals(AnswerCli.changeNotes("\n**CODEWALK-CHANGE**.\n")) && "```md\nx\n```".equals(AnswerCli.changeNotes("`CODEWALK-CHANGE`\n```md\nx\n```"))
                        && "Add a phrase.".equals(AnswerCli.changeNotes("CODEWALK-CHANGE: Add a phrase.")));
        CoreChecks.check("ask: an ordinary answer is not, also when it names the word", AnswerCli.changeNotes("It is the parser.") == null && AnswerCli.changeNotes(null) == null
                && AnswerCli.changeNotes("The agent answers CODEWALK-CHANGE then.") == null && AnswerCli.changeNotes("CODEWALK-CHANGES are kept in a file.") == null);
        CoreChecks.check("ask: all three prompts say so, and only Go deeper is asked for notes", AnswerCli.prompt("q", "p", null, null, false).contains(AnswerCli.CHANGE) && AnswerCli.primedPrompt("q", "p", null, null).contains("answer only with the word " + AnswerCli.CHANGE)
                && AnswerCli.prompt("q", "p", null, null, true).contains("the full text of every new file") && !AnswerCli.primedPrompt("q", "p", null, null).contains("full text"));

        // ---- a walk to change, through the shipped engine
        Path engine = Path.of(System.getProperty("codewalk.engine", "engine-not-set")).toAbsolutePath();
        if (!Files.isRegularFile(engine.resolve("codewalk.py"))) { System.out.println("SKIP change: no engine here"); return; }
        // ---- files that build tools or agents act on: the same list as the engine's, and a warning in the question
        String share = Files.readString(engine.resolve("walk_share.py"));
        java.util.Set<String> names = new java.util.TreeSet<>(), kinds = new java.util.TreeSet<>();
        var quoted = java.util.regex.Pattern.compile("\"([^\"]+)\"");
        var m1 = quoted.matcher(share.substring(share.indexOf("\nACTIVE = {"), share.indexOf("}", share.indexOf("\nACTIVE = {")))); while (m1.find()) names.add(m1.group(1));
        var m2 = quoted.matcher(share.substring(share.indexOf("\nACTIVE_KINDS = ("), share.indexOf(")", share.indexOf("\nACTIVE_KINDS = (")))); while (m2.find()) kinds.add(m2.group(1));
        CoreChecks.check("change: the list of files that something acts on is the engine's", names.equals(new java.util.TreeSet<>(WalkChanger.ACTIVE)) && kinds.equals(new java.util.TreeSet<>(WalkChanger.ACTIVE_KINDS)) && names.size() > 15);
        CoreChecks.check("change: agent, CI and build files are seen at any depth and in any case; notes and sources are not", java.util.stream.Stream.of("CLAUDE.md", "docs/Agents.MD", ".mcp.json", ".github/workflows/x.yml",
                "a/.cursor/rules.md", "build.gradle.kts", "x/deploy.SH", "Dockerfile").allMatch(WalkChanger::isActive) && java.util.stream.Stream.of("notes/example.md", "src/Main.java", "docs/claude-notes.md", "a.b/c.txt").noneMatch(WalkChanger::isActive));
        String ask = WalkChanger.filesQuestion(WalkChanger.parse("{\"reply\":\"r\",\"files\":[{\"path\":\"notes/a.md\",\"content\":\"x\"},{\"path\":\"CLAUDE.md\",\"content\":\"x\\ny\"}]}"), "D:/p");
        String plain = WalkChanger.filesQuestion(WalkChanger.parse("{\"reply\":\"r\",\"files\":[{\"path\":\"notes/a.md\",\"content\":\"x\"}]}"), "D:/p");
        CoreChecks.check("change: the question names each file and warns about the active one only", ask.contains("notes/a.md  (1 lines)") && ask.contains("CLAUDE.md  (2 lines)") && ask.contains("Be careful with CLAUDE.md: ") && ask.endsWith("Create these files?")
                && !plain.contains("Be careful") && plain.endsWith("Create this file?"));
        Path project = Files.createTempDirectory("cw-change ü ").toRealPath(), outside = Files.createTempDirectory("cw-change-outside").toRealPath();
        try {
            Path code = Files.createDirectories(project.resolve("src")), dir = Files.createDirectories(project.resolve("walks/w"));
            Files.writeString(code.resolve("a.txt"), "one\ntwo\nthree\n");
            Path walk = dir.resolve("w.walk.json");
            Files.writeString(walk, "{\"schema\":\"codewalk-script-v1\",\"id\":\"w\",\"version\":1,\"title\":\"W\",\"project\":{\"root\":\"../../src\"},\"chapters\":["
                    + "{\"id\":\"c1\",\"title\":\"One\",\"items\":[{\"id\":\"i1\",\"title\":\"One\",\"phrases\":[{\"id\":\"p1\",\"text\":\"First.\",\"code\":{\"file\":\"a.txt\",\"start\":1,\"end\":1,\"anchor\":\"one\"}}]}]}]}");
            for (String bad : List.of("../x.md", "/etc/x", "C:/x.md", "a/../../x", ".git/hooks/pre-commit", "sub/.GIT/x", ".git./config", ".git /config", "GIT~1/config", ".idea/workspace.xml",
                    ".claude/settings.json", "a//b", "", "new.walk.json", "a\nb", "a.txt"))
                if (refusedOrEmpty(bad, code, project) == null) CoreChecks.check("change: a file at \"" + bad + "\" is refused", false);
            CoreChecks.check("change: new files stay inside the project, out of .git/.idea and over nothing that exists; a plain new path is fine",
                    refusedPath("a.txt", code, project).contains("exists already") && refusedPath("docs/.air/x.md", code, project) == null && refusedPath(".air/workflows/x.md", code, project) == null);
            if (!windows) {
                Files.createSymbolicLink(code.resolve("link"), outside);
                CoreChecks.check("change: a link that leads out of the project is refused", refusedPath("link/x.md", code, project).contains("outside"));
                Files.delete(code.resolve("link"));
            }

            Path plantDir = Path.of(System.getProperty("codewalk.plantuml", "plantuml-not-set"));
            String jar = null;
            if (Files.isDirectory(plantDir)) try (var s = Files.list(plantDir)) { jar = s.map(Path::toString).filter(n -> n.endsWith(".jar")).findFirst().orElse(null); }
            String javaExe = Path.of(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java").toString();
            WalkChanger.Tools tools = new WalkChanger.Tools(python, engine, jar == null ? null : javaExe, jar);
            WalkChanger.Spec spec = new WalkChanger.Spec("Add an example", walk, 1, "p1", "First.", "One", code.toString(), jar != null, null);
            TreeMap<String, String> before = snapshot(project);

            String file = "{\"path\":\"docs/ex.md\",\"content\":\"# Example\\nline two\\n\"}", dia = "{\"id\":\"d1\",\"title\":\"Parts\",\"puml\":\"@startuml\\nparticipant A as a\\na -> a : x\\n@enduml\"}";
            String phrase = "{\"id\":\"p2\",\"text\":\"An example.\",\"code\":{\"file\":\"docs/ex.md\",\"start\":2,\"end\":2,\"anchor\":\"%s\"},\"diagram\":\"d1\",\"diagramComponents\":[\"a\"]}";
            String answer = "{\"reply\":\"Added an example.\",\"ops\":[{\"op\":\"insert_chapter_after\",\"chapter\":\"c1\",\"newChapter\":{\"id\":\"c2\",\"title\":\"Example\",\"items\":[{\"id\":\"i2\",\"title\":\"Example\",\"phrases\":["
                    + phrase + "]}]}}],\"diagrams\":[" + dia + "],\"files\":[" + file + "]}";
            if (jar == null) { System.out.println("SKIP change: no PlantUML here"); return; }
            WalkChanger.Applied wrong = WalkChanger.apply(WalkChanger.parse(answer.formatted("not there")), spec, project, tools, "test");
            CoreChecks.check("change: a wrong code pointer is refused with its reason, and nothing is left behind (" + wrong.error() + ")",
                    !wrong.ok() && wrong.error().contains("p2 'not there' not found in docs/ex.md:2-2") && snapshot(project).equals(before));
            WalkChanger.Applied drawn = WalkChanger.apply(WalkChanger.parse(answer.formatted("line two").replace("a -> a : x", "this is not plantuml")), spec, project, tools, "test");
            CoreChecks.check("change: a diagram PlantUML can't draw is refused, and nothing is left behind (" + drawn.error() + ")", !drawn.ok() && drawn.error().contains("d1.puml") && snapshot(project).equals(before));
            WalkChanger.Applied part = WalkChanger.apply(WalkChanger.parse(answer.formatted("line two").replace("\"diagramComponents\":[\"a\"]", "\"diagramComponents\":[\"zz\"]")), spec, project, tools, "test");
            CoreChecks.check("change: a part the new diagram doesn't have is refused (" + part.error() + ")", !part.ok() && part.error().contains("zz") && snapshot(project).equals(before));
            WalkChanger.Applied ok = WalkChanger.apply(WalkChanger.parse(answer.formatted("line two")), spec, project, tools, "test");
            TreeMap<String, String> after = snapshot(project);
            CoreChecks.check("change: a good one writes version 2 beside the old walk, with the new file, diagram and change log (" + ok.error() + ")",
                    ok.ok() && ok.version() == 2 && ok.file().equals(dir.resolve("w.v2.walk.json")) && after.get(project.relativize(walk).toString()).equals(before.get(project.relativize(walk).toString()))
                            && Files.readString(code.resolve("docs/ex.md")).equals("# Example\nline two\n") && Files.isRegularFile(dir.resolve("assets/d1.puml")) && Files.readString(dir.resolve("assets/svg/d1.svg")).contains("<svg")
                            && Files.readString(dir.resolve("changelog.jsonl")).contains("Add an example") && after.keySet().stream().noneMatch(n -> n.contains("rejected") || n.endsWith(".tmp")));
            if (!ok.ok()) return;
            JsonObject v2 = JsonParser.parseString(Files.readString(ok.file())).getAsJsonObject();
            WalkIndex w2 = WalkIndex.load(ok.file());
            CoreChecks.check("change: the new version plays: its phrase, code and diagram are there", v2.getAsJsonObject("diagrams").has("d1") && w2 != null && w2.phrase("p2") != null && "docs/ex.md".equals(w2.phrase("p2").file));

            // the old version again: the next number is free, and the taken diagram id and file are refused, not replaced
            WalkChanger.Applied twice = WalkChanger.apply(WalkChanger.parse("{\"reply\":\"r\",\"ops\":[],\"diagrams\":[" + dia + "]}"), spec, project, tools, "test");
            WalkChanger.Applied third = WalkChanger.apply(WalkChanger.parse("{\"reply\":\"r\",\"ops\":[{\"op\":\"replace_text\",\"phrase\":\"p1\",\"text\":\"Other.\"}]}"), spec, project, tools, "test");
            CoreChecks.check("change: an old version changed again becomes version 3 (parent 1); a taken diagram id is refused", !twice.ok() && twice.error().contains("taken")
                    && third.ok() && third.version() == 3 && JsonParser.parseString(Files.readString(third.file())).getAsJsonObject().get("parentVersion").getAsInt() == 1);
            List<WalkCatalog.Entry> list = WalkCatalog.list(project);
            CoreChecks.check("catalog: the versions of one walk are told apart, the newest first", list.size() == 3 && list.get(0).toString().equals("W  (version 3)") && list.get(1).toString().equals("W  (version 2)")
                    && list.get(2).toString().equals("W"));
            WalkChanger.Applied only = WalkChanger.apply(WalkChanger.parse("{\"reply\":\"r\",\"files\":[{\"path\":\"n/only.txt\",\"content\":\"x\"}]}"), spec, project, tools, "test");
            CoreChecks.check("change: only a file, no change to the walk: no new version", only.ok() && only.file() == null && Files.isRegularFile(code.resolve("n/only.txt")) && WalkCatalog.list(project).size() == 3);
        } finally {
            for (Path d : List.of(project, outside)) try (var w = Files.walk(d)) { w.sorted(java.util.Comparator.reverseOrder()).forEach(f -> f.toFile().delete()); }
        }
    }

    private static String refusedOrEmpty(String path, Path code, Path project) throws Exception {
        try { return refusedPath(path, code, project); } catch (WalkChanger.Refused e) { return e.getMessage(); }      // an empty path is refused while reading
    }
}
