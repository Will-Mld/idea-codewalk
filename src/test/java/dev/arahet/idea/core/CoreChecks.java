package dev.arahet.idea.core;

import com.sun.net.httpserver.HttpServer;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** IDE-free checks for the plugin core. Run: java -cp <classes>:<gson.jar> dev.arahet.idea.core.CoreChecks */
public final class CoreChecks {
    /** The Python the engine checks run with (-Dcodewalk.python; python3 by default). */
    static final String PY = System.getProperty("codewalk.python", "python3");
    static final boolean WIN = System.getProperty("os.name", "").startsWith("Windows");
    private static int passed, failed;

    interface McpCall { Object get() throws McpArgs.Refused; }
    private static int mcpOk(McpCall c) {
        try { Object v = c.get(); return v instanceof Integer i ? i : v instanceof Boolean b ? (b ? 1 : 0) : v instanceof String t ? t.length() : Integer.MIN_VALUE; }
        catch (McpArgs.Refused r) { return Integer.MIN_VALUE; }
    }
    private static boolean mcpRefused(McpCall c) { try { c.get(); return false; } catch (McpArgs.Refused r) { return true; } }

    /** An input the build always provides is missing: a failure under the build (-Dcodewalk.strict=true), else a SKIP. */
    private static void skip(String what) {
        if (Boolean.getBoolean("codewalk.strict")) check("input present (" + what + ")", false);
        else System.out.println("SKIP " + what);
    }

    static void check(String name, boolean ok) {
        if (ok) passed++; else failed++;
        System.out.println((ok ? "PASS " : "FAIL ") + name);
    }

    public static void main(String[] args) throws Exception {
        // SSE parsing
        List<String> evs = SseParser.parseAll("data: {\"a\":1}\n\n: keep-alive\n\ndata: {\"b\":2}\r\n\r\ndata: x\ndata: y\n\n");
        check("sse: three events, comment skipped, CRLF ok", evs.size() == 3 && evs.get(0).equals("{\"a\":1}") && evs.get(1).equals("{\"b\":2}"));
        check("sse: multi-line data joined", evs.get(2).equals("x\ny"));

        // Event parsing
        PlayerEvent p = PlayerEvent.parse("{\"type\":\"phrase\",\"phrase\":{\"id\":\"g.p3\",\"text\":\"The loop\",\"code\":{\"file\":\"codewalk.py\",\"start\":12,\"end\":20}},\"state\":{\"status\":\"playing\"}}");
        check("event: phrase with code", p != null && p.phrase != null && p.phrase.hasCode() && p.phrase.start == 12 && p.phrase.end == 20 && "playing".equals(p.status));
        PlayerEvent h = PlayerEvent.parse("{\"type\":\"hello\",\"current\":{\"type\":\"phrase\",\"phrase\":{\"id\":\"g.p1\",\"text\":\"t\",\"code\":{\"file\":\"a/b.py\",\"start\":5,\"end\":3}}},\"state\":{\"status\":\"paused\"}}");
        check("event: hello carries current phrase; end clamped to start", h != null && h.phrase != null && "g.p1".equals(h.phrase.id) && h.phrase.end == 5);
        PlayerEvent n = PlayerEvent.parse("{\"type\":\"phrase\",\"phrase\":{\"id\":\"g.p4\",\"text\":\"intro\"}}");
        check("event: phrase without code", n != null && n.phrase != null && !n.phrase.hasCode());
        check("event: other types carry no phrase", PlayerEvent.parse("{\"type\":\"settings\",\"state\":{\"status\":\"paused\"}}").phrase == null);
        check("event: bad json -> null", PlayerEvent.parse("{not json") == null && PlayerEvent.parse("[1]") == null);

        // State phrase id and walk id on every event; walk index from the script
        PlayerEvent r = PlayerEvent.parse("{\"type\":\"resume\",\"state\":{\"status\":\"playing\",\"phraseId\":\"x.p5\",\"scriptId\":\"codewalk-design\"}}");
        check("event: resume carries state phrase id and script id, no phrase", r != null && r.phrase == null && "x.p5".equals(r.statePhraseId) && "codewalk-design".equals(r.scriptId));
        String walkJson = "{\"id\":\"w1\",\"chapters\":[{\"items\":[{\"phrases\":[{\"id\":\"a\",\"text\":\"intro\"},{\"id\":\"b\",\"text\":\"loop\",\"code\":{\"file\":\"x.py\",\"start\":3,\"end\":9}}]}]}]}";
        WalkIndex wi = WalkIndex.parse(walkJson);
        check("walk index: id, phrases, code", wi != null && "w1".equals(wi.id) && wi.size() == 2 && wi.phrase("b").hasCode() && wi.phrase("b").end == 9 && !wi.phrase("a").hasCode() && wi.phrase("zz") == null);
        check("walk index: not a walk -> null", WalkIndex.parse("{\"id\":\"x\"}") == null && WalkIndex.parse("nope") == null);
        java.nio.file.Path tmp = java.nio.file.Files.createTempDirectory("walkindex");
        java.nio.file.Files.createDirectories(tmp.resolve("walks/one"));
        java.nio.file.Files.createDirectories(tmp.resolve("walks/two"));
        java.nio.file.Files.writeString(tmp.resolve("walks/one/one.walk.json"), walkJson.replace("\"w1\"", "\"other\""));
        java.nio.file.Files.writeString(tmp.resolve("walks/two/two.walk.json"), walkJson);
        WalkIndex found = WalkIndex.find(tmp, "w1");
        check("walk index: found by id in walks/<name>/", found != null && "w1".equals(found.id) && found.phrase("b") != null);
        check("walk index: unknown id -> null", WalkIndex.find(tmp, "nope") == null && WalkIndex.find(tmp.resolve("missing"), "w1") == null);
        check("path: root helper", "D:/a/b".equals(PathResolver.root("/mnt/d/a/b/", null, true)) && "C:/p".equals(PathResolver.root("", "C:\\p", true)) && PathResolver.root(" ", null, true) == null);

        // Walk catalog (project-owned walks) and the launcher contract
        java.nio.file.Path proj = java.nio.file.Files.createTempDirectory("catalog");
        java.nio.file.Files.createDirectories(proj.resolve("walks/mine"));
        java.nio.file.Files.createDirectories(proj.resolve("walks/foreign"));
        java.nio.file.Files.writeString(proj.resolve("walks/mine/mine.walk.json"), "{\"id\":\"mine\",\"title\":\"My walk\",\"project\":{\"root\":\"../..\"},\"chapters\":[]}");
        java.nio.file.Files.writeString(proj.resolve("walks/foreign/f.walk.json"), "{\"id\":\"f\",\"project\":{\"root\":\"../../../elsewhere\"},\"chapters\":[]}");
        java.nio.file.Files.writeString(proj.resolve("walks/notawalk.walk.json"), "{\"id\":\"x\"}");
        java.util.List<WalkCatalog.Entry> cat = WalkCatalog.list(proj);
        check("catalog: two walks, owned first, non-walk skipped", cat.size() == 2 && cat.get(0).owned() && "mine".equals(cat.get(0).id()) && "My walk".equals(cat.get(0).title()) && !cat.get(1).owned());
        check("catalog: missing folder -> empty", WalkCatalog.list(proj.resolve("nope")).isEmpty());
        // a walk whose root is a subfolder of the project (starter kit sample-source/, demo/ignite-2.17.0)
        java.nio.file.Files.createDirectories(proj.resolve("walks/sub")); java.nio.file.Files.createDirectories(proj.resolve("demo/lib"));
        java.nio.file.Files.writeString(proj.resolve("demo/lib/a.py"), "x = 1\n");
        java.nio.file.Path subWalk = proj.resolve("walks/sub/sub.walk.json");
        java.nio.file.Files.writeString(subWalk, "{\"id\":\"sub\",\"project\":{\"root\":\"../../demo\"},\"chapters\":[{\"title\":\"C\",\"items\":[{\"phrases\":[{\"id\":\"s1\",\"text\":\"t\",\"code\":{\"file\":\"lib/a.py\",\"start\":1,\"end\":1}}]}]}]}");
        WalkCatalog.Entry subEntry = WalkCatalog.list(proj).stream().filter(x -> "sub".equals(x.id())).findFirst().orElse(null);
        WalkIndex subIdx = WalkIndex.load(subWalk);
        check("walk root: a subfolder root is the walk's own root (catalog and index agree), not the project",
                subEntry != null && subEntry.playable() && subEntry.walkRoot().equals(proj.resolve("demo").toAbsolutePath().normalize())
                && subIdx != null && proj.resolve("demo").toAbsolutePath().normalize().equals(subIdx.root)
                && WalkIndex.find(proj, "sub") != null && subEntry.walkRoot().equals(WalkIndex.find(proj, "sub").root));
        check("walk root: code paths resolve from the walk's root to a file that exists",
                java.nio.file.Files.isRegularFile(java.nio.file.Path.of(PathResolver.resolve(subIdx.root.toString(), proj.toString(), subIdx.phrase("s1").file, false))));
        PlayerEvent pd = PlayerEvent.parse("{\"type\":\"phrase\",\"phrase\":{\"id\":\"p\",\"diagram\":{\"id\":\"d1\",\"title\":\"T\",\"url\":\"/diagram/d1.svg\",\"focus\":[\"a\"],\"components\":[\"x.y\"]}},\"state\":{\"index\":4,\"total\":34,\"chapterTitle\":\"C\",\"itemTitle\":\"I\"}}");
        check("event: diagram, position and titles", pd.phrase.diagram != null && "/diagram/d1.svg".equals(pd.phrase.diagram.url) && pd.phrase.diagram.components.contains("x.y") && pd.index == 4 && pd.total == 34 && "C".equals(pd.chapterTitle));

        // Outline (TOC, voices), voice/rate in state, catalog marks
        PlayerEvent hel = PlayerEvent.parse("{\"type\":\"hello\",\"outline\":{\"title\":\"W\",\"voices\":[\"en-US-AndrewNeural\",\"en-GB-RyanNeural\"],\"chapters\":[{\"title\":\"C1\",\"firstPhrase\":\"p1\",\"items\":[{\"title\":\"I1\",\"firstPhrase\":\"p1\",\"phrases\":[{\"id\":\"p1\",\"n\":1,\"text\":\"hello\"},{\"id\":\"p2\",\"n\":2,\"text\":\"world\"}]}]}]},\"state\":{\"voice\":\"en-GB-RyanNeural\",\"rate\":1.25}}");
        Outline ol = Outline.fromHello(hel.raw);
        check("outline: chapters, items, phrases, voices", ol != null && ol.voices.size() == 2 && ol.chapters.size() == 1 && ol.chapters.get(0).items().get(0).phrases().size() == 2
                && "p2".equals(ol.chapters.get(0).items().get(0).phrases().get(1).id()) && "C1".equals(ol.chapters.get(0).title()));
        check("state: voice and rate", "en-GB-RyanNeural".equals(hel.voice) && hel.rate == 1.25 && Double.isNaN(PlayerEvent.parse("{\"type\":\"x\"}").rate));
        check("outline: none -> null", Outline.fromHello(PlayerEvent.parse("{\"type\":\"hello\"}").raw) == null);
        java.nio.file.Path proj2 = java.nio.file.Files.createTempDirectory("catalog2");
        java.nio.file.Files.createDirectories(proj2.resolve("walks/a"));
        java.nio.file.Files.writeString(proj2.resolve("walks/a/coded.walk.json"), "{\"id\":\"coded\",\"title\":\"Coded\",\"project\":{\"root\":\"../..\"},\"chapters\":[{\"items\":[{\"phrases\":[{\"id\":\"x\",\"code\":{\"file\":\"f\",\"start\":1}}]}]}]}");
        java.nio.file.Files.writeString(proj2.resolve("walks/a/nocode.walk.json"), "{\"id\":\"nocode\",\"title\":\"A no code\",\"project\":{\"root\":\"../..\"},\"chapters\":[{\"items\":[{\"phrases\":[{\"id\":\"y\"}]}]}]}");
        java.nio.file.Files.writeString(proj2.resolve("walks/a/missing.walk.json"), "{\"id\":\"missing\",\"title\":\"A missing\",\"project\":{\"root\":\"../../demo/absent\"},\"chapters\":[]}");
        java.util.List<WalkCatalog.Entry> c2 = WalkCatalog.list(proj2);
        check("catalog: coded first, then no-code, then source missing; marks shown", c2.size() == 3 && "coded".equals(c2.get(0).id()) && c2.get(0).codeCount() == 1
                && c2.get(1).toString().endsWith("(no code)") && c2.get(2).toString().endsWith("(source missing)") && !c2.get(2).playable());

        // Answer CLI command lines, fake CLI runs, and a real start/stop of the bundled engine
        java.nio.file.Path outFile = java.nio.file.Path.of("/tmp/out.txt"), wd = java.nio.file.Path.of("/proj");
        java.util.List<String> cq = AnswerCli.command(new AnswerCli.Request(AnswerCli.Kind.CLAUDE, "claude", "sonnet", null, wd, "q", null, java.time.Duration.ofSeconds(5)), outFile);
        java.util.List<String> cd = AnswerCli.command(new AnswerCli.Request(AnswerCli.Kind.CLAUDE, "C:\\x\\claude.cmd", "", null, wd, "q", "sess-1", java.time.Duration.ofSeconds(5)), outFile);
        check("cli: claude quick is read-only print mode without the project's own settings; deeper resumes the session, read-only tools too",
                cq.containsAll(java.util.List.of("-p", "--tools", "Read,Grep,Glob", "--allowedTools", "--strict-mcp-config", "--setting-sources", "user")) && !cq.contains("--resume")
                && cd.get(0).equals("cmd.exe") && cd.contains("--resume") && cd.contains("sess-1") && cd.containsAll(java.util.List.of("--tools", "Read,Grep,Glob"))
                && cd.stream().noneMatch(x -> x.contains("Bash") || x.contains("Write")));
        java.util.List<String> xq = AnswerCli.command(new AnswerCli.Request(AnswerCli.Kind.CODEX, "codex", "gpt-6.1-terra", "medium", wd, "q", null, java.time.Duration.ofSeconds(5)), outFile);
        java.util.List<String> xd = AnswerCli.command(new AnswerCli.Request(AnswerCli.Kind.CODEX, "codex", "", null, wd, "q", "demo T2", java.time.Duration.ofSeconds(5)), outFile);
        check("cli: codex quick = exec read-only ephemeral in the project; deeper = exec resume <session>, read-only sandbox",
                xq.containsAll(java.util.List.of("exec", "-s", "read-only", "-C", wd.toString(), "--ephemeral", "-m", "gpt-6.1-terra", "-o", outFile.toString(), "-")) && xq.contains("model_reasoning_effort=medium")
                && xq.stream().noneMatch(x -> x.contains("\""))
                && xd.subList(0, 4).equals(java.util.List.of("codex", "exec", "resume", "demo T2")) && xd.contains("sandbox_mode=read-only") && !xd.contains("--ephemeral") && xd.contains("-o"));
        // Go deeper routes (Codex app attach, forked Claude, Claude in WSL)
        check("cli: claude deeper forks the session (never writes into a live one)", cd.containsAll(java.util.List.of("--resume", "sess-1", "--fork-session")));
        java.util.List<String> xa = AnswerCli.command(new AnswerCli.Request(AnswerCli.Kind.CODEX, "codex", "gpt-x", "high", wd, "q", "7e57a001-0000-7000-8000-000000000001",
                java.time.Duration.ofSeconds(5), "unix://C:\\Users\\u\\.codex\\app-server-control\\app-server-control.sock", null), outFile);
        check("cli: codex deeper through the Codex app = exec resume --remote, keeping the session's own model, effort and sandbox",
                xa.subList(0, 4).equals(java.util.List.of("codex", "exec", "resume", "7e57a001-0000-7000-8000-000000000001")) && xa.contains("--remote")
                && xa.get(xa.indexOf("--remote") + 1).startsWith("unix://") && !xa.contains("-m") && xa.stream().noneMatch(x -> x.startsWith("model_reasoning_effort") || x.startsWith("sandbox_mode"))
                && xa.contains("-o") && xa.get(xa.size() - 1).equals("-"));
        java.util.List<String> cwl = AnswerCli.command(new AnswerCli.Request(AnswerCli.Kind.CLAUDE, "C:\\x\\claude.cmd", "sonnet", null, java.nio.file.Path.of("D:/p q/proj"), "q",
                "7e57a002-0000-4000-8000-000000000002", java.time.Duration.ofSeconds(5), null, "Ubuntu-24.04"), outFile);
        check("cli: claude in WSL = wsl.exe -d <distro> --cd <project> --exec bash -lc 'set -f; exec claude $@', forked, no cmd.exe",
                cwl.get(0).toLowerCase().endsWith("wsl.exe") && cwl.subList(1, 3).equals(java.util.List.of("-d", "Ubuntu-24.04")) && cwl.contains("--cd") && cwl.contains("D:/p q/proj".replace('/', java.io.File.separatorChar))
                && cwl.containsAll(java.util.List.of("--exec", "bash", "-lc", "set -f; exec claude $@")) && !cwl.contains("cmd.exe") && !cwl.contains("C:\\x\\claude.cmd")
                && cwl.containsAll(java.util.List.of("--resume", "7e57a002-0000-4000-8000-000000000002", "--fork-session", "--tools", "Read,Grep,Glob")));
        boolean badDistro = false, badArg = false;
        try { AnswerCli.command(new AnswerCli.Request(AnswerCli.Kind.CLAUDE, "claude", "", null, wd, "q", "s", java.time.Duration.ofSeconds(5), null, "Ubuntu; rm -rf"), outFile); }
        catch (IllegalArgumentException e) { badDistro = true; }
        try { AnswerCli.command(new AnswerCli.Request(AnswerCli.Kind.CLAUDE, "claude", "son net", null, wd, "q", "s", java.time.Duration.ofSeconds(5), null, "Ubuntu-24.04"), outFile); }
        catch (IllegalArgumentException e) { badArg = true; }
        check("cli: WSL distro and arguments with spaces or shell characters are refused", badDistro && badArg);

        // WSL distro names and wsl.exe's own text (a typo gave only "exit -1: …F"); bytes as wsl.exe wrote them
        byte[] list16 = "Ubuntu-24.04\r\nUbuntu-20.04\r\nUbuntu-24.04-Dev\r\ndocker-desktop\r\n".getBytes(StandardCharsets.UTF_16LE);
        java.util.List<String> four = List.of("Ubuntu-24.04", "Ubuntu-20.04", "Ubuntu-24.04-Dev", "docker-desktop");
        check("wsl: 'wsl -l -q' in UTF-16 (wsl.exe's default) is read", Wsl.parseList(Wsl.decode(list16)).equals(four));
        byte[] bom16 = new byte[list16.length + 2]; bom16[0] = (byte) 0xFF; bom16[1] = (byte) 0xFE; System.arraycopy(list16, 0, bom16, 2, list16.length);
        check("wsl: ... with a BOM too", Wsl.parseList(Wsl.decode(bom16)).equals(four));
        check("wsl: ... and in UTF-8 (WSL_UTF8=1)", Wsl.parseList(Wsl.decode(new String(list16, StandardCharsets.UTF_16LE).getBytes(StandardCharsets.UTF_8))).equals(four));
        check("wsl: wsl.exe's error in UTF-16 becomes readable text",
                Wsl.decode("There is no distribution with the supplied name.\r\nError code: Wsl/Service/WSL_E_DISTRO_NOT_FOUND\r\n".getBytes(StandardCharsets.UTF_16LE))
                        .startsWith("There is no distribution with the supplied name."));
        String utf8 = "Ответ: the loop in codewalk.py:42 — fine ✓";
        check("wsl: Claude's UTF-8 answer through WSL is not mistaken for UTF-16", Wsl.decode(utf8.getBytes(StandardCharsets.UTF_8)).equals(utf8)
                && Wsl.decode("ok".getBytes(StandardCharsets.UTF_8)).equals("ok") && Wsl.decode(new byte[0]).isEmpty());
        check("wsl: names match ignoring case, in WSL's spelling; a typo does not",
                "Ubuntu-24.04".equals(Wsl.match(" ubuntu-24.04 ", four)) && Wsl.match("Ubunu-24.04", four) == null && Wsl.match("Ubuntu", four) == null);
        String why = Wsl.problem("Ubunu-24.04", four);
        check("wsl: a distro that is not installed is named, with the installed ones and where to choose",
                Wsl.problem("Ubuntu-24.04", four) == null && why != null && why.contains("\"Ubunu-24.04\" is not installed")
                        && why.contains("Ubuntu-24.04, Ubuntu-20.04") && why.contains("Settings"));
        check("wsl: no distribution at all is said so", Wsl.problem("Ubuntu-24.04", List.of()).contains("no WSL distribution"));
        if (WIN) {
            java.util.List<String> real = Wsl.installed(20);
            check("wsl (Windows): the real wsl.exe -l -q gives clean names (or WSL can't be asked)",
                    real == null || real.stream().allMatch(d -> d.matches("[A-Za-z0-9._-]{1,64}")));
            AnswerCli.Result typo = AnswerCli.run(new AnswerCli.Request(AnswerCli.Kind.CLAUDE, "claude", "", null, wd, "q", "s",
                    java.time.Duration.ofSeconds(30), null, "Ubunu-24.04-no-such"));
            check("wsl (Windows): Go deeper in a mistyped distro says which, before running anything",
                    real == null || (!typo.ok() && typo.error() != null && typo.error().contains("is not installed") && typo.ms() < 20_000));
        }
        java.nio.file.Path ch = java.nio.file.Files.createTempDirectory("codexhome");
        String none = AnswerCli.codexAppAddress(ch.toString(), "/nowhere");
        java.nio.file.Files.createDirectories(ch.resolve("app-server-control"));
        java.nio.file.Files.createFile(ch.resolve("app-server-control/app-server-control.sock"));
        String some = AnswerCli.codexAppAddress(ch.toString(), "/nowhere");
        check("cli: the Codex app address only when its control socket exists", none == null && some != null && some.startsWith("unix://") && some.endsWith("app-server-control.sock"));
        check("prompt: quick answers come from the narration and excerpt only (no tools); Go deeper may read the project",
                AnswerCli.prompt("q", "p", null, null, false).contains("without running commands or opening files") && !AnswerCli.prompt("q", "p", null, null, true).contains("without running commands"));
        // Quick answers from a primed session
        java.nio.file.Path qp = java.nio.file.Files.createTempDirectory("qproj");
        java.nio.file.Files.createDirectories(qp.resolve("docs")); java.nio.file.Files.createDirectories(qp.resolve("src/app"));
        java.nio.file.Files.createDirectories(qp.resolve("node_modules/x"));
        java.nio.file.Files.writeString(qp.resolve("README.md"), "# Demo\nSee [design](docs/design.md), [api](docs/api%20notes.md#top), [code](src/app/main.py), [license](LICENSE.md), [site](https://example.com/x.md), [up](../outside.md).\n");
        java.nio.file.Files.writeString(qp.resolve("docs/design.md"), "DESIGN BODY");
        java.nio.file.Files.writeString(qp.resolve("docs/api notes.md"), "API BODY");
        java.nio.file.Files.writeString(qp.resolve("LICENSE.md"), "LICENSE BODY");
        java.nio.file.Files.writeString(qp.resolve("src/app/main.py"), "print('MAIN BODY')");
        java.nio.file.Files.writeString(qp.resolve("node_modules/x/junk.js"), "junk");
        QuickContext.Pack pk = QuickContext.build(qp, WalkIndex.parse("{\"id\":\"w\",\"title\":\"Demo walk\",\"chapters\":[{\"title\":\"Start\",\"items\":[{\"phrases\":[{\"id\":\"p1\",\"text\":\"t\",\"code\":{\"file\":\"src/app/main.py\",\"start\":1,\"end\":1}}]}]}]}"));
        check("quick context: README and its linked documents in full; code, license and outside links not loaded",
                pk.text().contains("# Demo") && pk.text().contains("DESIGN BODY") && pk.text().contains("API BODY") && !pk.text().contains("MAIN BODY")
                && !pk.text().contains("LICENSE BODY") && !pk.text().contains("outside.md (") && pk.fullFiles().equals(java.util.List.of("README.md", "docs/design.md", "docs/api notes.md")));
        check("quick context: other links, the walk's files with lines and a two-level file list; build folders left out",
                pk.text().contains("- src/app/main.py") && pk.text().contains("- LICENSE.md") && pk.text().contains("src/app/main.py: 1-1") && pk.text().contains("Chapter: Start")
                && pk.text().contains("src/") && !pk.text().contains("node_modules") && QuickContext.primePrompt(pk).contains("READY"));
        check("quick context: the fingerprint is stable, and changes with the walk",
                pk.fingerprint().equals(QuickContext.build(qp, null).fingerprint()) == false
                && QuickContext.build(qp, null).fingerprint().equals(QuickContext.build(qp, null).fingerprint()));
        check("quick: thread id read from codex exec --json", "7e57a003-0000-7000-8000-000000000003".equals(AnswerCli.threadIdFromJson(
                "{\"type\":\"thread.started\",\"thread_id\":\"7e57a003-0000-7000-8000-000000000003\"}\n{\"type\":\"turn.started\"}")) && AnswerCli.threadIdFromJson("{}") == null);
        java.util.List<String> own = AnswerCli.command(new AnswerCli.Request(AnswerCli.Kind.CODEX, "codex", "gpt-x", "low", wd, "q", "7e57a003-0000-7000-8000-000000000003",
                java.time.Duration.ofSeconds(5), "unix://sock", null, true), outFile);
        check("quick: the plugin's own session through the Codex app gets its model and effort; the user's session doesn't",
                own.contains("--remote") && own.contains("-m") && own.contains("model_reasoning_effort=low") && !xa.contains("-m"));
        check("prompt: a primed question may open one more file, suggests Go deeper", AnswerCli.primedPrompt("q", "p", null, null).contains("at most one more file")
                && AnswerCli.primedPrompt("q", "p", null, null).contains("Go deeper"));
        check("mcp: a command source like idea-mcp:<nonce>:<ticket> is accepted, a malformed one is not",
                PlayerClient.SOURCE.matcher("idea-mcp:0a1b:3").matches() && !PlayerClient.SOURCE.matcher("Idea Plugin").matches());
        String svgx = "<svg><g data-qualified-name=\"server.playerc\"><rect/></g><g data-qualified-name='a&amp;b'/></svg>";
        check("mcp: a diagram part must be a box of the SVG shown (exact data-qualified-name)", DiagramParts.has(svgx, "server.playerc")
                && DiagramParts.has(svgx, "a&b") && !DiagramParts.has(svgx, "server") && !DiagramParts.has(svgx, "server.player") && !DiagramParts.has(svgx, ""));
        // MCP tool arguments (review MCP-01 P2): exact types, no coercion
        McpArgs ma = new McpArgs(com.google.gson.JsonParser.parseString(
                "{\"port\":60870,\"half\":1.5,\"text\":\"80\",\"big\":70000,\"yes\":\"true\",\"on\":true,\"pid\":\"x.p5\",\"bad\":\"a b\",\"empty\":\"\",\"nil\":null,\"whole\":80.0}").getAsJsonObject());
        check("mcp args: a whole-number port is accepted (also 80.0)", mcpOk(() -> ma.port("port")) == 60870 && mcpOk(() -> ma.port("whole")) == 80);
        check("mcp args: 1.5, \"80\" and 70000 are refused as ports", mcpRefused(() -> ma.port("half")) && mcpRefused(() -> ma.port("text")) && mcpRefused(() -> ma.port("big")));
        check("mcp args: booleans must be true/false, strings must be strings", mcpRefused(() -> ma.bool("yes")) && mcpOk(() -> ma.bool("on") ? 1 : 0) == 1
                && mcpRefused(() -> ma.str("port", 10)) && mcpRefused(() -> ma.str("empty", 10)) && mcpOk(() -> ma.str("empty", 10, true).length()) == 0);
        check("mcp args: ids are checked; null counts as missing", mcpOk(() -> ma.id("pid")) == 4 && mcpRefused(() -> ma.id("bad"))
                && !ma.has("nil") && mcpRefused(() -> ma.str("nil", 10)) && mcpRefused(() -> ma.str("text", 1)));
        // "New walk" and `codewalk.py generate` build the same prompt (commands to generate walks)
        java.nio.file.Path engG = java.nio.file.Path.of(System.getProperty("codewalk.engine", "engine-not-set")).toAbsolutePath().normalize();
        if (java.nio.file.Files.isRegularFile(engG.resolve("walk_generator.py"))) {
            java.nio.file.Path projG = java.nio.file.Files.createTempDirectory("genproj").toRealPath();
            java.nio.file.Path reqG = projG.resolve("r.request.md");
            java.nio.file.Files.writeString(reqG, "Name: Ignite Thin Client\nPurpose: A Java developer: how a call travels.\nDepth: About 20 minutes.\nPlan:\n1. The API\n2. The channel\n");
            Process gp = new ProcessBuilder(PY, "-X", "utf8", "-E", "-s", "-B", engG.resolve("codewalk.py").toString(), "generate",
                    "--project", projG.toString(), "--request", reqG.toString(), "--python", "py3", "--print-prompt").redirectErrorStream(true).start();
            String pyPrompt = new String(gp.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            gp.waitFor(60, java.util.concurrent.TimeUnit.SECONDS);
            String template = java.nio.file.Files.readString(engG.resolve("prompts/create-walk.md")), addendum = java.nio.file.Files.readString(engG.resolve("prompts/accuracy-addendum.md"));
            String javaPrompt = WalkGenerator.prompt(template, true, addendum, new WalkGenerator.Spec(projG.toString(), engG.toRealPath().toString(), "py3",
                    "ignite-thin-client", "A Java developer: how a call travels.", "About 20 minutes.", "1. The API\n2. The channel", null, null), true);
            check("generate: the command line builds exactly the prompt of New walk", pyPrompt.equals(javaPrompt) && pyPrompt.contains("walks/ignite-thin-client/"));
            if (!pyPrompt.equals(javaPrompt)) {
                int i = 0; while (i < Math.min(pyPrompt.length(), javaPrompt.length()) && pyPrompt.charAt(i) == javaPrompt.charAt(i)) i++;
                System.out.println("  first difference at " + i + ": py=" + pyPrompt.substring(i, Math.min(pyPrompt.length(), i + 80)).replace("\n", "⏎")
                        + " | java=" + javaPrompt.substring(i, Math.min(javaPrompt.length(), i + 80)).replace("\n", "⏎"));
            }
        } else skip("generate: no walk_generator.py in the engine");

        // The starter kit the plugin ships: "Open Sample Walk…" copies it; its walk plays from sample-source/
        java.nio.file.Path kitS = java.nio.file.Path.of(System.getProperty("codewalk.starter", "starter-not-set"));
        if (java.nio.file.Files.isDirectory(kitS.resolve("walks"))) {
            java.nio.file.Path engS = java.nio.file.Path.of(System.getProperty("codewalk.engine", "engine-not-set")).toAbsolutePath();
            check("starter: found next to the shipped engine", kitS.toAbsolutePath().normalize().equals(StarterKit.inPlugin(engS)));
            java.nio.file.Path toS = java.nio.file.Files.createTempDirectory("kitcopy").resolve(StarterKit.NAME);
            StarterKit.copy(kitS, toS);
            java.util.List<WalkCatalog.Entry> kitWalks = WalkCatalog.list(toS);
            WalkCatalog.Entry design = kitWalks.stream().filter(x -> x.id().equals("codewalk-design")).findFirst().orElse(null);
            check("starter: the copy lists the sample walk, rooted in sample-source/ with its code there",
                    design != null && design.owned() && design.sourceExists() && design.walkRoot().equals(toS.resolve("sample-source").toAbsolutePath().normalize())
                    && java.nio.file.Files.isRegularFile(toS.resolve("sample-source/codewalk.py")));
            com.google.gson.JsonArray kitChapters = com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(
                    toS.resolve("walks/codewalk-design/codewalk-design.walk.json"))).getAsJsonObject().getAsJsonArray("chapters");
            check("starter: the quick-start chapter (panel and settings) comes second, with its wireframes",
                    kitChapters.size() > 2 && kitChapters.get(0).getAsJsonObject().get("id").getAsString().equals("x1")
                    && kitChapters.get(1).getAsJsonObject().get("id").getAsString().equals("q1")
                    && java.nio.file.Files.isRegularFile(toS.resolve("walks/codewalk-design/assets/svg/q1-panel.svg"))
                    && java.nio.file.Files.isRegularFile(toS.resolve("walks/codewalk-design/assets/svg/q2-settings.svg")));
            check("starter: sample-source/ is read-only, the docs stay writable",
                    !java.nio.file.Files.isWritable(toS.resolve("sample-source/codewalk.py")) && java.nio.file.Files.isWritable(toS.resolve("walks/codewalk-design/codewalk-design.walk.json")));
            boolean refusedS = false;
            try { StarterKit.copy(kitS, toS); } catch (java.io.IOException e) { refusedS = true; }
            check("starter: an existing folder is never overwritten", refusedS);
            try (java.util.stream.Stream<java.nio.file.Path> left = java.nio.file.Files.list(toS.getParent())) {
                check("starter: the copy leaves no staging folder behind", left.noneMatch(x -> x.getFileName().toString().startsWith("." + StarterKit.NAME)));
            }
        } else skip("starter: no assembled kit");

        // A link inside the project must not lead a walk, an excerpt or the priming context out of it
        java.nio.file.Path lp = java.nio.file.Files.createTempDirectory("linkproj").toRealPath(), outside = java.nio.file.Files.createTempDirectory("outside").toRealPath();
        java.nio.file.Files.writeString(outside.resolve("secret.txt"), "not for the project");
        java.nio.file.Files.writeString(lp.resolve("real.txt"), "project file");
        boolean links;
        try {
            java.nio.file.Files.createSymbolicLink(lp.resolve("link.txt"), outside.resolve("secret.txt"));
            java.nio.file.Files.createSymbolicLink(lp.resolve("src"), outside);
            links = true;
        } catch (java.io.IOException | UnsupportedOperationException | SecurityException e) { links = false; }
        if (links) {
            check("links: a file link out of the project is outside; a real file is inside",
                    PathResolver.inside(lp.toString(), lp.resolve("link.txt").toString()) && !PathResolver.insideReal(lp.toString(), lp.resolve("link.txt").toString())
                    && PathResolver.insideReal(lp.toString(), lp.resolve("real.txt").toString()) && !PathResolver.insideReal(lp.toString(), lp.resolve("missing.txt").toString()));
            java.nio.file.Files.createDirectories(lp.resolve("walks/w"));
            java.nio.file.Files.writeString(lp.resolve("walks/w/w.walk.json"), "{\"id\":\"w\",\"title\":\"W\",\"project\":{\"root\":\"../../src\"},\"chapters\":[{\"title\":\"c\",\"items\":[{\"phrases\":[{\"id\":\"p\",\"text\":\"t\",\"code\":{\"file\":\"secret.txt\",\"start\":1}}]}]}]}");
            WalkCatalog.Entry linked = WalkCatalog.list(lp).stream().filter(x -> "w".equals(x.id())).findFirst().orElse(null);
            check("links: a walk whose code folder is a link out of the project is not the project's", linked != null && !linked.owned());
            java.nio.file.Files.writeString(lp.resolve("README.md"), "# P\n[secret](link.txt) [real](real.txt)\n");
            QuickContext.Pack packL = QuickContext.build(lp, null);
            check("links: priming reads the project's README and its real links only", packL.text().contains("project file") && !packL.text().contains("not for the project"));
        } else System.out.println("SKIP links: symbolic links can't be created here");
        java.nio.file.Path bin = java.nio.file.Files.createTempDirectory("fakecli");
        String ext = WIN ? ".cmd" : "";
        java.nio.file.Path fakeClaude = bin.resolve("claude" + ext), fakeCodex = bin.resolve("codex" + ext);
        java.nio.file.Files.writeString(fakeClaude, WIN ? "@echo off\r\nfindstr \"^\" >nul\r\necho claude says hi\r\n" : "#!/bin/sh\ncat >/dev/null\necho 'claude says hi'\n");
        java.nio.file.Files.writeString(fakeCodex, WIN
                ? "@echo off\r\n:loop\r\nif \"%~1\"==\"\" goto done\r\nif \"%~1\"==\"-o\" set \"o=%~2\"\r\nshift\r\ngoto loop\r\n:done\r\nfindstr \"^\" >nul\r\n>\"%o%\" echo codex says hi\r\n"
                : "#!/bin/sh\nwhile [ $# -gt 0 ]; do if [ \"$1\" = -o ]; then o=$2; fi; shift; done\ncat >/dev/null\necho 'codex says hi' > \"$o\"\n");
        fakeClaude.toFile().setExecutable(true); fakeCodex.toFile().setExecutable(true);
        AnswerCli.Result rc = AnswerCli.run(new AnswerCli.Request(AnswerCli.Kind.CLAUDE, fakeClaude.toString(), "", null, bin, "question", null, java.time.Duration.ofSeconds(10)));
        AnswerCli.Result rx = AnswerCli.run(new AnswerCli.Request(AnswerCli.Kind.CODEX, fakeCodex.toString(), "", null, bin, "question", null, java.time.Duration.ofSeconds(10)));
        check("cli: answers read from stdout (claude) and the -o file (codex)", rc.ok() && "claude says hi".equals(rc.text()) && rx.ok() && "codex says hi".equals(rx.text()));
        if (WIN) {      // review E3, the real path: a .cmd CLI in a folder with a space, with a working folder with a space
            java.nio.file.Path spaced = java.nio.file.Files.createDirectories(bin.resolve("cli dir with space"));
            java.nio.file.Path work = java.nio.file.Files.createDirectories(bin.resolve("project with space"));
            java.nio.file.Path sc = spaced.resolve("codex.cmd");
            java.nio.file.Files.copy(fakeCodex, sc);
            AnswerCli.Result rs = AnswerCli.run(new AnswerCli.Request(AnswerCli.Kind.CODEX, sc.toString(), "", "low", work, "question", null, java.time.Duration.ofSeconds(10)));
            java.nio.file.Path last = work.resolve("last message.txt");
            Process gp = WalkGenerator.start(WalkGenerator.command(AnswerCli.Kind.CODEX, sc.toString(), "", null, work, last), work, "prompt", work.resolve("log dir").resolve("gen.log"));
            boolean genOk = gp.waitFor(20, TimeUnit.SECONDS) && gp.exitValue() == 0 && java.nio.file.Files.isRegularFile(last)
                    && java.nio.file.Files.readString(last).contains("codex says hi");
            check("cli (Windows, real run): a .cmd CLI in a folder with a space answers, with a working folder with a space; New walk starts it the same way (E3)",
                    rs.ok() && "codex says hi".equals(rs.text()) && genOk);
            if (!rs.ok()) System.out.println("  quick answer: " + rs.error());
        } else System.out.println("SKIP cli: the cmd.exe run with spaced paths is Windows-only");
        // review E2: a Go deeper session Codex doesn't know is refused before anything runs
        java.nio.file.Path cxHome = java.nio.file.Files.createTempDirectory("codexhome");
        String sid = "7e57a004-0000-7000-8000-000000000004";
        java.nio.file.Files.createDirectories(cxHome.resolve("sessions/2026/12/08"));
        java.nio.file.Files.writeString(cxHome.resolve("sessions/2026/12/08/rollout-2026-12-08T12-00-00-" + sid + ".jsonl"), "");
        java.nio.file.Files.writeString(cxHome.resolve("session_index.jsonl"),
                "{\"id\":\"01a00000-0000-7000-8000-000000000001\",\"thread_name\":\"Codewalk deep dive\",\"updated_at\":\"2026-12-08T18:00:00Z\"}\n\n");
        java.nio.file.Path cxBroken = java.nio.file.Files.createTempDirectory("codexhome-broken");   // a damaged or half written entry
        java.nio.file.Files.writeString(cxBroken.resolve("session_index.jsonl"),
                "{\"id\":\"01a00000-0000-7000-8000-000000000001\",\"thread_name\":\"Codewalk deep dive\"}\n{\"id\":\"01a00000-0000-7000-8000-000000000002\",\"thread_name\":\"History re");
        String unknown = AnswerCli.codexSessionMissing("7777777777777777777777", cxHome.toString(), null);
        check("deeper: a Codex session that Codex doesn't know is named as unknown; known ids (rollout or index) and thread names pass; no Codex folder or an index line that isn't a whole entry = not checked (E2, R2 #3)",
                AnswerCli.codexSessionMissing(sid, cxHome.toString(), null) == null
                && AnswerCli.codexSessionMissing("Codewalk deep dive", cxHome.toString(), null) == null
                && AnswerCli.codexSessionMissing("01a00000-0000-7000-8000-000000000001", cxHome.toString(), null) == null
                && unknown != null && unknown.contains("7777777777777777777777")
                && AnswerCli.codexSessionMissing("7e57a004-0000-7000-8000-00000000dead", cxHome.toString(), null) != null
                && AnswerCli.codexSessionMissing("anything", cxHome.resolve("no-such").toString(), null) == null
                && AnswerCli.codexSessionMissing("History review", cxBroken.toString(), null) == null);   // R2-01 #3, R2-02 #1: a line that isn't a whole entry = can't tell
        java.nio.file.Path marker = bin.resolve("ran.txt"), markCli = bin.resolve("mark" + ext);
        java.nio.file.Files.writeString(markCli, WIN ? "@echo off\r\necho ran>\"" + marker + "\"\r\n" : "#!/bin/sh\necho ran > '" + marker + "'\n");
        markCli.toFile().setExecutable(true);
        System.setProperty("codewalk.codexHome", cxHome.toString());
        AnswerCli.Result r2;
        try { r2 = AnswerCli.run(new AnswerCli.Request(AnswerCli.Kind.CODEX, markCli.toString(), "", null, bin, "q", "7777777777777777777777", java.time.Duration.ofSeconds(10))); }
        finally { System.clearProperty("codewalk.codexHome"); }
        check("deeper: run() refuses an unknown Codex session with a pointer to the setting, and never starts Codex (E2)",
                !r2.ok() && r2.error() != null && r2.error().contains("Codex has no session") && r2.error().contains("Go deeper session") && !java.nio.file.Files.exists(marker));
        java.nio.file.Path slowCli = bin.resolve("slow" + ext); java.nio.file.Files.writeString(slowCli, WIN ? "@ping -n 6 127.0.0.1 >nul\r\n" : "#!/bin/sh\nsleep 5\n"); slowCli.toFile().setExecutable(true);
        AnswerCli.Result rt = AnswerCli.run(new AnswerCli.Request(AnswerCli.Kind.CLAUDE, slowCli.toString(), "", null, bin, "q", null, java.time.Duration.ofMillis(700)));
        check("cli: timeout reported", !rt.ok() && rt.error().contains("no answer within"));
        java.nio.file.Path broke = bin.resolve("broke" + ext); java.nio.file.Files.writeString(broke, WIN ? "@echo off\r\nfindstr \"^\" >nul\r\necho Credit balance is too low\r\nexit /b 1\r\n" : "#!/bin/sh\ncat >/dev/null\necho 'Credit balance is too low'\nexit 1\n"); broke.toFile().setExecutable(true);
        AnswerCli.Result rb = AnswerCli.run(new AnswerCli.Request(AnswerCli.Kind.CLAUDE, broke.toString(), "", null, bin, "q", null, java.time.Duration.ofSeconds(10)));
        check("cli: an error printed on stdout is shown", !rb.ok() && rb.error().contains("Credit balance is too low"));
        String pr = AnswerCli.prompt("why?", "The player owns state.", "codewalk.py:590-601", "590: class Player:", false);
        check("cli: prompt carries question, phrase and excerpt", pr.contains("Question: why?") && pr.contains("codewalk.py:590-601") && pr.contains("590: class Player:"));
        java.nio.file.Path eng = java.nio.file.Path.of(System.getProperty("codewalk.engine", "build/pkg/codewalk/engine"));
        java.nio.file.Path fx = java.nio.file.Path.of(System.getProperty("codewalk.fixture", "fixture-not-set"));
        if (java.nio.file.Files.isRegularFile(eng.resolve("codewalk.py")) && java.nio.file.Files.isDirectory(fx)) {
            java.nio.file.Path state = java.nio.file.Files.createTempDirectory("nativeplayer");
            NativePlayer.Running np = NativePlayer.start(new NativePlayer.Config(PY, eng, fx.resolve("walks/codewalk-design/codewalk-design.walk.json"), fx, state,
                    60880, 60889, "dummy-key-not-used", "westus2"), java.time.Duration.ofSeconds(40));
            boolean noKeyFile;
            try (var files = java.nio.file.Files.walk(np.runDir)) { noKeyFile = files.noneMatch(f -> { try { return java.nio.file.Files.isRegularFile(f) && java.nio.file.Files.readString(f).contains("dummy-key-not-used"); } catch (Exception e) { return false; } }); }
            java.net.http.HttpResponse<String> st = java.net.http.HttpClient.newHttpClient().send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(np.url() + "api/state")).build(), java.net.http.HttpResponse.BodyHandlers.ofString());
            String foreignHost;                                  // DNS rebinding sends a foreign Host header
            try (java.net.Socket so = new java.net.Socket("127.0.0.1", np.port)) {
                so.getOutputStream().write(("GET /api/state HTTP/1.1\r\nHost: evil.example:" + np.port + "\r\nConnection: close\r\n\r\n").getBytes());
                foreignHost = new String(so.getInputStream().readNBytes(40));
            }
            check("native: requests with a foreign Host header are refused (403)", foreignHost.startsWith("HTTP/1.0 403") || foreignHost.startsWith("HTTP/1.1 403"));
            // re-review MCP r2: an MCP ask's ticket travels as the command source and the player keeps it on the question
            com.google.gson.JsonObject askArgs = new com.google.gson.JsonObject(); askArgs.addProperty("text", "ticket check?");
            int askCode = PlayerClient.forTest(np.port, ev -> {}).command("ask", askArgs, "idea-mcp:abc123:7").get(10, java.util.concurrent.TimeUnit.SECONDS);
            com.google.gson.JsonObject askPlain = new com.google.gson.JsonObject(); askPlain.addProperty("text", "plain?");
            PlayerClient.forTest(np.port, ev -> {}).command("ask", askPlain, "Bad Source!").get(10, java.util.concurrent.TimeUnit.SECONDS);
            String qlog = java.nio.file.Files.readString(np.runDir.resolve("player").resolve("questions.jsonl"));
            check("native: an ask's source (MCP ticket) is kept on the question; a malformed source becomes idea-plugin",
                    askCode == 200 && qlog.contains("\"source\": \"idea-mcp:abc123:7\"") && qlog.contains("\"source\": \"idea-plugin\"") && !qlog.contains("Bad Source"));
            np.stdin.close();                                    // what happens when the IDE dies
            boolean endedOnEof = np.process.waitFor(8, java.util.concurrent.TimeUnit.SECONDS);
            NativePlayer.stop(np);
            check("native: the player ends by itself when its stdin closes (IDE gone)", endedOnEof);
            check("native: the bundled engine starts with plain Python and serves the walk's state", st.statusCode() == 200 && st.body().contains("codewalk-design"));
            check("native: the Azure key is written to no file", noKeyFile);
            ProcessBuilder kp = new ProcessBuilder(PY, "-X", "utf8", "-E", "-s", "-B", "-c",
                    "import sys; sys.path.insert(0, sys.argv[1]); import codewalk; k, r = codewalk.speech_creds(); print(r if k == 'k-123' else 'WRONG')", eng.toString());
            kp.environment().put("CODEWALK_SPEECH_KEY", "k-123"); kp.environment().put("CODEWALK_SPEECH_REGION", "northeurope");
            kp.environment().put("CODEWALK_KEY_FILE", "/nonexistent/no-key.env");
            String kr = new String(kp.redirectErrorStream(true).start().getInputStream().readAllBytes()).strip();
            check("native: the shipped engine takes the key and region from the environment", kr.endsWith("northeurope"));
            ProcessBuilder bad = new ProcessBuilder(PY, "-X", "utf8", "-E", "-s", "-B", "-c",
                    "import sys; sys.path.insert(0, sys.argv[1]); import codewalk\ntry:\n    codewalk.speech_creds(); print('SENT')\nexcept RuntimeError as e:\n    print('blocked')", eng.toString());
            bad.environment().put("CODEWALK_SPEECH_KEY", "k-123"); bad.environment().put("CODEWALK_SPEECH_REGION", "evil.example/x?");
            bad.environment().put("CODEWALK_KEY_FILE", "/nonexistent/no-key.env");
            String br = new String(bad.redirectErrorStream(true).start().getInputStream().readAllBytes()).strip();
            check("native: a region that isn't a plain name never gets the key", br.endsWith("blocked"));
            String pv = NativePlayer.pythonVersion(PY);
            boolean falseRefused = false;
            try { NativePlayer.pythonVersion(WIN ? java.nio.file.Path.of(System.getenv("SystemRoot"), "System32", "findstr.exe").toString() : (java.nio.file.Files.isExecutable(java.nio.file.Path.of("/usr/bin/false")) ? "/usr/bin/false" : "/bin/false")); } catch (java.io.IOException e) { falseRefused = e.getMessage().contains("not a working Python"); }
            check("native: Python version is checked (3.10+) with a clear message", pv.matches("3\\.\\d+") && Integer.parseInt(pv.substring(2)) >= NativePlayer.MIN_PYTHON_MINOR && falseRefused);
            check("native: stop ends the process", !np.alive());
        } else skip("native: no engine or fixture here");

        // Diagram part -> code, settings file, walk generation prompt
        java.nio.file.Path fx7 = java.nio.file.Path.of(System.getProperty("codewalk.fixture", "fixture-not-set"));
        java.nio.file.Path walk7 = fx7.resolve("walks/codewalk-design/codewalk-design.walk.json");
        if (java.nio.file.Files.isRegularFile(walk7)) {
            WalkIndex wi7 = WalkIndex.parse(java.nio.file.Files.readString(walk7));
            PlayerEvent.Phrase byFull = wi7.codeFor("d2-architecture", "server.playerc"), byShort = wi7.codeFor("d2-architecture", "playerc");
            System.out.println("  d2 server.playerc -> " + (byFull == null ? null : byFull.id + " " + byFull.file + ":" + byFull.start));
            check("diagram click: a part leads to a phrase with code (full or short name)", byFull != null && byFull.hasCode() && byShort != null && byShort.id.equals(byFull.id));
            int linked = 0, parts = 0;
            for (String d : java.util.List.of("d1-context", "d2-architecture", "d3-script", "d4-states", "d5-repl", "d6-next")) {
                java.nio.file.Path svg = fx7.resolve("walks/codewalk-design/assets/svg/" + d + ".svg");
                if (!java.nio.file.Files.isRegularFile(svg)) continue;
                var m = java.util.regex.Pattern.compile("data-qualified-name=\"([^\"]+)\"").matcher(java.nio.file.Files.readString(svg));
                java.util.Set<String> seen = new java.util.LinkedHashSet<>();
                while (m.find()) seen.add(m.group(1));
                for (String part : seen) { parts++; if (wi7.codeFor(d, part) != null) linked++; }
            }
            System.out.println("  fixture walk: " + linked + " of " + parts + " diagram parts lead to code");
            check("diagram click: unknown part -> null", wi7.codeFor("d2-architecture", "no-such-part") == null && wi7.codeFor("d2-architecture", "") == null);
            java.nio.file.Path st7 = java.nio.file.Files.createTempDirectory("sweep");
            java.nio.file.Path old = st7.resolve("runs/run-20000101-000000-000"); java.nio.file.Files.createDirectories(old);
            java.nio.file.Files.writeString(old.resolve("speech.env"), "SPEECH_KEY=x\n");
            java.nio.file.Files.writeString(old.resolve("owner.json"), "{\"processes\": [{\"pid\": 1, \"started\": \"1970-01-01T00:00:00Z\"}]}\n");
            for (int i = 0; i < 22; i++) java.nio.file.Files.createDirectories(st7.resolve("runs/run-20990101-0000" + String.format("%02d", i) + "-000"));
            NativePlayer.sweep(st7);
            long left; try (var ls = java.nio.file.Files.list(st7.resolve("runs"))) { left = ls.count(); }
            check("native: sweep deletes leftover key files, never kills a pid whose start time differs, keeps 20 runs",
                    !java.nio.file.Files.exists(old.resolve("speech.env")) && ProcessHandle.of(1).map(ProcessHandle::isAlive).orElse(true) && left == 20);
        } else skip("diagram click: no fixture");
        com.google.gson.JsonObject app7 = new com.google.gson.JsonObject(); app7.addProperty("python", "C:\\Tools\\py.exe"); app7.addProperty("portFrom", 60870);
        com.google.gson.JsonObject prj7 = new com.google.gson.JsonObject(); prj7.addProperty("t2Provider", "codex");
        SettingsBundle sb = SettingsBundle.parse(SettingsBundle.toJson(app7, prj7, " k3y "));
        SettingsBundle sn = SettingsBundle.parse(SettingsBundle.toJson(app7, prj7, null));
        check("settings file: round trip, key only when given", "C:\\Tools\\py.exe".equals(sb.app.get("python").getAsString()) && sb.app.get("portFrom").getAsInt() == 60870
                && "codex".equals(sb.project.get("t2Provider").getAsString()) && "k3y".equals(sb.azureKey) && sn.azureKey == null
                && !SettingsBundle.toJson(app7, prj7, null).contains("azureKey"));
        boolean rejected = false;
        try { SettingsBundle.parse("{\"format\":\"other\"}"); } catch (IllegalArgumentException e) { rejected = e.getMessage().contains("unknown format"); }
        boolean rejected2 = false;
        try { SettingsBundle.parse("not json"); } catch (IllegalArgumentException e) { rejected2 = true; }
        check("settings file: wrong format and non-JSON rejected", rejected && rejected2);
        check("settings file: a leading BOM is accepted (PowerShell 5.1 -Encoding utf8 writes one)",
                "codex".equals(SettingsBundle.parse("\uFEFF" + SettingsBundle.toJson(app7, prj7, null)).project.get("t2Provider").getAsString()));
        // The setup wizard: a PowerShell script and an agent prompt; both write a settings file for Import
        java.nio.file.Path setupDir = java.nio.file.Path.of(System.getProperty("codewalk.setup", "setup-not-set"));
        if (java.nio.file.Files.isDirectory(setupDir)) {
            String ps1 = java.nio.file.Files.readString(setupDir.resolve("setup-codewalk.ps1"));
            String prm = java.nio.file.Files.readString(setupDir.resolve("setup-prompt.md"));
            check("setup: script and prompt name the settings format and the result file",
                    ps1.contains(SettingsBundle.FORMAT) && prm.contains(SettingsBundle.FORMAT) && ps1.contains("codewalk-setup.json")
                    && prm.contains("{{SETTINGS_FILE}}"));
            check("setup: the script is plain ASCII (Windows PowerShell 5.1 reads scripts in the ANSI code page)", ps1.chars().allMatch(c -> c < 128));
            check("setup: neither writes a key or a consent (no such field set in the script, none in the prompt's file)",
                    !java.util.regex.Pattern.compile("(?i)\\b(azureKey|consents)\\s*=").matcher(ps1).find()
                    && !java.util.regex.Pattern.compile("\"(azureKey|consents)\"\\s*:").matcher(prm).find());
            check("setup: the script runs no installer (install commands are only printed)",
                    !java.util.regex.Pattern.compile("(?m)^\\s*(&\\s*)?(winget|npm|pip|pip3|choco|scoop|Install-Module|Install-Package|Start-Process)\\b").matcher(ps1).find());
            if (WIN) {
                java.nio.file.Path outS = java.nio.file.Files.createTempDirectory("cwsetup").resolve("codewalk-setup.json");
                java.util.function.Function<String[], Integer> runPs = extra -> {
                    java.util.List<String> cmd = new java.util.ArrayList<>(java.util.List.of("powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass",
                            "-File", setupDir.resolve("setup-codewalk.ps1").toString(), "-NonInteractive", "-SkipSignInCheck", "-Out", outS.toString()));
                    cmd.addAll(java.util.List.of(extra));
                    try {
                        Process ps = new ProcessBuilder(cmd).redirectErrorStream(true).start();
                        ps.getOutputStream().close();
                        ps.getInputStream().readAllBytes();
                        return ps.waitFor(120, java.util.concurrent.TimeUnit.SECONDS) ? ps.exitValue() : -1;
                    } catch (Exception e) { return -2; }
                };
                int exit1 = runPs.apply(new String[]{"-Answers", "none", "-Voice", "yes", "-Region", "westeurope", "-T2", "codex", "-T2Session", "my thread"});
                SettingsBundle ws = java.nio.file.Files.isRegularFile(outS) ? SettingsBundle.parse(java.nio.file.Files.readString(outS)) : null;
                check("setup: the script (unattended) writes a file Import reads: answers, voice, region, T2 session, no key",
                        exit1 == 0 && ws != null && ws.azureKey == null && "none".equals(PlayerEvent.str(ws.app, "quickProvider"))
                        && ws.app.get("azureEnabled").getAsBoolean() && "westeurope".equals(PlayerEvent.str(ws.app, "azureRegion"))
                        && "codex".equals(PlayerEvent.str(ws.project, "t2Provider")) && "my thread".equals(PlayerEvent.str(ws.project, "t2Session")));
                java.nio.file.Files.deleteIfExists(outS);
                int exit2 = runPs.apply(new String[]{"-Answers", "none", "-Voice", "yes", "-Region", "west europe", "-T2", "none"});
                int exit3 = runPs.apply(new String[]{"-Answers", "none", "-Voice", "no", "-T2", "claude", "-T2Session", "not-a-session-id"});
                check("setup: a bad region or a bad Claude session id is refused and nothing is written",
                        exit2 != 0 && exit3 != 0 && !java.nio.file.Files.exists(outS));
            } else System.out.println("SKIP setup script run: not Windows");
        } else skip("setup: codewalk.setup not set");
        java.nio.file.Path cw = fx7.resolve("prompts/create-walk.md"), add = fx7.resolve("prompts/accuracy-addendum.md");
        if (java.nio.file.Files.isRegularFile(cw)) {
            String tpl = java.nio.file.Files.readString(cw), addendum = java.nio.file.Files.readString(add);
            String plan = WalkGenerator.defaultPlan(tpl);
            check("generate: default plan read from create-walk.md", plan.startsWith("1. Overview") && plan.contains("6. Other notes"));
            WalkGenerator.Spec spec = new WalkGenerator.Spec("D:\\work\\demo", "C:\\Users\\m\\plugins\\arahet-codewalk\\engine", "C:\\Python314\\python.exe",
                    "demo-overview", "New developers: what the simulator does.", "about 10 minutes", "1. Overview\n2. Modules", "C:\\jbr\\bin\\java.exe", "C:\\p\\plantuml-mit.jar");
            String pr7 = WalkGenerator.prompt(tpl, true, addendum, spec);
            check("generate: prompt filled for this machine (paths, purpose, depth, plan, validate, PlantUML, rules)",
                    pr7.contains("`D:\\work\\demo`") && !pr7.contains("<project path>") && !pr7.contains("<codewalk path>") && !pr7.contains("<name>") && !pr7.contains("<who will listen")
                    && pr7.contains("New developers: what the simulator does.") && pr7.contains("about 10 minutes") && pr7.contains("2. Modules") && !pr7.contains("3. Main design ideas")
                    && pr7.contains("walks/demo-overview/demo-overview.walk.json") && pr7.contains("C:\\Python314\\python.exe") && !pr7.contains("python3 codewalk.py")
                    && pr7.contains("plantuml-mit.jar") && pr7.contains("Unattended run") && pr7.contains("Accuracy rules") && pr7.contains("codewalk-design.walk.json")
                    && !pr7.contains("marketstore"));
            check("generate: the agent's own PlantUML call quotes its Java options (PowerShell splits -Djava.awt.headless=true) and uses SANDBOX (F2)",
                    pr7.contains("C:\\jbr\\bin\\java.exe \"-Djava.awt.headless=true\" \"-DPLANTUML_SECURITY_PROFILE=SANDBOX\" -jar") && !pr7.contains(" -Djava.awt.headless=true "));
            String prNo = WalkGenerator.prompt(tpl, true, addendum, new WalkGenerator.Spec("D:\\p", "C:\\e", "py", "w1", "x", "y", "", null, null));
            check("generate: no PlantUML -> told so; empty plan keeps the default", prNo.contains("PlantUML is not available") && prNo.contains("3. Main design ideas"));
            String custom = WalkGenerator.prompt("Walk <project path> for testers into walks/<name>/.", false, addendum, spec);
            check("generate: a user prompt gets the same placeholders and blocks", custom.startsWith("Walk D:\\work\\demo for testers into walks/demo-overview/.") && custom.contains("Unattended run"));
        } else skip("generate: no prompts");
        check("generate: slug", WalkGenerator.slug("Demo App: Overview!").equals("demo-app-overview") && WalkGenerator.slug("?").equals("walk"));
        java.util.List<String> gx = WalkGenerator.command(AnswerCli.Kind.CODEX, "codex.exe", "gpt-6.2-sol", "medium", java.nio.file.Path.of("/p"), java.nio.file.Path.of("/o"));
        java.util.List<String> gc = WalkGenerator.command(AnswerCli.Kind.CLAUDE, "C:\\n\\claude.cmd", "sonnet", null, java.nio.file.Path.of("/p"), java.nio.file.Path.of("/o"));
        check("generate: codex writes only in the project (workspace-write); claude accepts edits, has no shell, ignores project hooks", gx.containsAll(java.util.List.of("exec", "-s", "workspace-write", "-C", java.nio.file.Path.of("/p").toString(), "-m", "gpt-6.2-sol", "-o", java.nio.file.Path.of("/o").toString(), "-"))
                && gc.get(0).equals("cmd.exe") && gc.containsAll(java.util.List.of("-p", "--permission-mode", "acceptEdits", "--model", "sonnet", "--tools", "Read,Grep,Glob,Write,Edit", "--strict-mcp-config", "--setting-sources", "user"))
                && gc.stream().noneMatch(x -> x.contains("Bash")));
        boolean injected = false;
        try { AnswerCli.command(new AnswerCli.Request(AnswerCli.Kind.CLAUDE, "C:\\n\\claude.cmd", "", null, java.nio.file.Path.of("/p"), "q", "x&calc", java.time.Duration.ofSeconds(5)), java.nio.file.Path.of("/o")); }
        catch (IllegalArgumentException e) { injected = true; }
        boolean exeFine = AnswerCli.command(new AnswerCli.Request(AnswerCli.Kind.CODEX, "codex.exe", "", null, java.nio.file.Path.of("/p"), "q", "demo T2", java.time.Duration.ofSeconds(5)), java.nio.file.Path.of("/o")).contains("demo T2");
        check("cli: cmd.exe metacharacters refused for .cmd programs; a real .exe may take a session name with a space", injected && exeFine);
        java.util.List<String> ce = AnswerCli.command(new AnswerCli.Request(AnswerCli.Kind.CODEX, "C:\\Users\\John Smith\\npm\\codex.cmd", "", "high",
                java.nio.file.Path.of("C:/Users/John Smith/Proj"), "q", null, java.time.Duration.ofSeconds(5)), java.nio.file.Path.of("C:/Users/John Smith/AppData/Local/Temp/a.txt"));
        boolean pctPath = false;
        try { AnswerCli.command(new AnswerCli.Request(AnswerCli.Kind.CODEX, "C:\\100%\\codex.cmd", "", null, java.nio.file.Path.of("/p"), "q", null, java.time.Duration.ofSeconds(5)), java.nio.file.Path.of("/o")); }
        catch (IllegalArgumentException e) { pctPath = true; }
        boolean ampPath = false;                                // R2 #1: no spaces = not quoted, so & would split the line
        try { AnswerCli.command(new AnswerCli.Request(AnswerCli.Kind.CODEX, "C:\\tools&archive\\codex.cmd", "", null, java.nio.file.Path.of("/p"), "q", null, java.time.Duration.ofSeconds(5)), java.nio.file.Path.of("/o")); }
        catch (IllegalArgumentException e) { ampPath = true; }
        check("cli: a .cmd program starts as cmd.exe /d /c call <program> (spaced paths survive cmd.exe); % in its path is refused (E3)",
                ce.subList(0, 5).equals(java.util.List.of("cmd.exe", "/d", "/c", "call", "C:\\Users\\John Smith\\npm\\codex.cmd")) && AnswerCli.exeIndex(ce) == 4
                && WalkGenerator.command(AnswerCli.Kind.CLAUDE, "C:\\a b\\claude.cmd", "", null, java.nio.file.Path.of("C:/c d"), java.nio.file.Path.of("C:/e f/o"))
                        .subList(0, 5).equals(java.util.List.of("cmd.exe", "/d", "/c", "call", "C:\\a b\\claude.cmd"))
                && AnswerCli.exeIndex(java.util.List.of("codex.exe", "exec")) == 0 && pctPath && ampPath);
        boolean spacesOk;                                       // normal paths and the effort value pass cmd.exe
        try {
            spacesOk = AnswerCli.command(new AnswerCli.Request(AnswerCli.Kind.CODEX, "C:\\n\\codex.cmd", "", "high", java.nio.file.Path.of("C:/Users/John Smith/Проект"), "q", null, java.time.Duration.ofSeconds(5)),
                    java.nio.file.Path.of("C:/Users/John Smith/AppData/Local/Temp/arahet-answer-1.txt")).contains("model_reasoning_effort=high")
                && WalkGenerator.command(AnswerCli.Kind.CODEX, "C:\\n\\codex.cmd", "", "medium", java.nio.file.Path.of("C:/My Projects/x"), java.nio.file.Path.of("C:/a b/o.txt")).get(0).equals("cmd.exe");
        } catch (IllegalArgumentException e) { spacesOk = false; }
        boolean quoteRefused = false, percentRefused = false;
        try { AnswerCli.command(new AnswerCli.Request(AnswerCli.Kind.CLAUDE, "C:\\n\\claude.cmd", "", null, java.nio.file.Path.of("/p"), "q", "a\"b", java.time.Duration.ofSeconds(5)), java.nio.file.Path.of("/o")); }
        catch (IllegalArgumentException e) { quoteRefused = true; }
        try { AnswerCli.command(new AnswerCli.Request(AnswerCli.Kind.CLAUDE, "C:\\n\\claude.cmd", "", null, java.nio.file.Path.of("/p"), "q", "%PATH%", java.time.Duration.ofSeconds(5)), java.nio.file.Path.of("/o")); }
        catch (IllegalArgumentException e) { percentRefused = true; }
        check("cli: .cmd programs take paths with spaces and non-ASCII letters, and the effort value; \" and % are refused", spacesOk && quoteRefused && percentRefused);
        check("path: a walk may open project files only", PathResolver.inside("/p/proj", "/p/proj/src/a.py") && !PathResolver.inside("/p/proj", "/p/proj/../other/a.py")
                && !PathResolver.inside("/p/proj", "/home/u/.ssh/id_rsa") && !PathResolver.inside("/p/proj", "/p/project2/a.py"));
        String noShell = WalkGenerator.prompt("Walk <project path>.", false, "", new WalkGenerator.Spec("D:\\p", "C:\\e", "py", "w1", "x", "y", "", "j", "u.jar"), false);
        check("generate: a no-shell prompt says so and gives no commands", noShell.contains("no shell") && !noShell.contains("Validate with:"));
        String tpl = "---\n**Purpose and audience.** `<who will listen, and what>`\n\n**Plan** (one chapter per part):\n1. A\n2. B\n\n**Depth and length.** `<for example: x>`\n";
        String blankDefault = WalkGenerator.prompt(tpl, true, "", new WalkGenerator.Spec("D:\\p", "C:\\e", "py", "w1", " ", "", "", "j", "u.jar"));
        check("generate: blank purpose/depth/plan with the default prompt -> defaults and its own plan",
                blankDefault.contains(WalkGenerator.DEFAULT_PURPOSE) && blankDefault.contains(WalkGenerator.DEFAULT_DEPTH) && blankDefault.contains("1. A\n2. B"));
        String mine = WalkGenerator.prompt("Walk the payment flow of <project path>.", false, "", new WalkGenerator.Spec("D:\\p", "C:\\e", "py", "w1", "QA engineers", "", "", "j", "u.jar"));
        String mineBlank = WalkGenerator.prompt("Walk it.", false, "", new WalkGenerator.Spec("D:\\p", "C:\\e", "py", "w1", "", "", "", "j", "u.jar"));
        String mineSlot = WalkGenerator.prompt("For <purpose>; length <depth>.", false, "", new WalkGenerator.Spec("D:\\p", "C:\\e", "py", "w1", "", "10 min", "", "j", "u.jar"));
        check("generate: own prompt gets purpose/depth (slot or added), nothing when blank",
                mine.contains("- Purpose and audience: QA engineers") && !mine.contains("Depth and length:")
                && !mineBlank.contains("From the person who asked") && mineSlot.contains("For " + WalkGenerator.DEFAULT_PURPOSE + "; length 10 min."));

        // Path resolution
        check("path: relative under project base", "D:/work/x/project/codewalk.py".equals(PathResolver.resolve("", "D:/work/x/project", "codewalk.py", true)));
        check("path: override wins, backslashes", "D:/w/walks/a.py".equals(PathResolver.resolve("D:\\w\\", "C:/other", ".\\walks\\a.py", true)));
        check("path: WSL root mapped on Windows", "D:/work/cw/x.py".equals(PathResolver.resolve("/mnt/d/work/cw", null, "x.py", true)));
        check("path: WSL root kept off Windows", "/mnt/d/work/cw/x.py".equals(PathResolver.resolve("/mnt/d/work/cw", null, "x.py", false)));
        check("path: absolute WSL file mapped", "C:/a/b.py".equals(PathResolver.resolve(null, "D:/p", "/mnt/c/a/b.py", true)));
        check("path: no root -> null", PathResolver.resolve("", null, "a.py", true) == null && PathResolver.resolve("r", "b", "", true) == null);

        // Live HTTP: a stand-in player that streams two events and accepts one command (header required)
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<String> cmdBody = new AtomicReference<>();
        server.createContext("/api/events", ex -> {
            ex.getResponseHeaders().add("Content-Type", "text/event-stream");
            ex.sendResponseHeaders(200, 0);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(("data: {\"type\":\"hello\",\"current\":{\"phrase\":{\"id\":\"p0\",\"code\":{\"file\":\"f.py\",\"start\":1,\"end\":2}}},\"state\":{\"status\":\"paused\"}}\n\n").getBytes(StandardCharsets.UTF_8));
                out.write(("data: {\"type\":\"phrase\",\"phrase\":{\"id\":\"p1\",\"code\":{\"file\":\"f.py\",\"start\":3,\"end\":4}},\"state\":{\"status\":\"playing\"}}\n\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
                Thread.sleep(300);
            } catch (InterruptedException ignored) {}
        });
        server.createContext("/api/cmd", ex -> {
            boolean ok = "1".equals(ex.getRequestHeaders().getFirst("X-Codewalk")) && "POST".equals(ex.getRequestMethod());
            cmdBody.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            ex.sendResponseHeaders(ok ? 200 : 403, -1);
            ex.close();
        });
        server.start();
        int port = server.getAddress().getPort();
        List<PlayerEvent> got = new CopyOnWriteArrayList<>();
        CountDownLatch two = new CountDownLatch(2);
        PlayerClient client = PlayerClient.forTest(port, ev -> { got.add(ev); two.countDown(); });
        client.start();
        boolean arrived = two.await(5, TimeUnit.SECONDS);
        check("live: hello and phrase events received in order", arrived && "p0".equals(got.get(0).phrase.id) && "p1".equals(got.get(1).phrase.id));
        int code = client.command("play").get(5, TimeUnit.SECONDS);
        check("live: command sent with X-Codewalk header and JSON body", code == 200 && "{\"cmd\":\"play\",\"source\":\"idea-plugin\"}".equals(cmdBody.get()));
        com.google.gson.JsonObject askArgs = new com.google.gson.JsonObject(); askArgs.addProperty("text", "what is \"Player\"?");
        check("live: command with args is proper JSON", client.command("ask", askArgs).get(5, TimeUnit.SECONDS) == 200
                && "{\"cmd\":\"ask\",\"args\":{\"text\":\"what is \\\"Player\\\"?\"},\"source\":\"idea-plugin\"}".equals(cmdBody.get()));
        cmdBody.set(null);
        check("live: unknown command refused, nothing sent", client.command("pl\"ay; rm").get(5, TimeUnit.SECONDS) == -2
                && client.command("stop").get(5, TimeUnit.SECONDS) == -2 && cmdBody.get() == null);
        check("live: every allowed command goes through", PlayerClient.COMMANDS.stream().allMatch(c -> {
            try { return client.command(c).get(5, TimeUnit.SECONDS) == 200 && cmdBody.get().equals("{\"cmd\":\"" + c + "\",\"source\":\"idea-plugin\"}"); }
            catch (Exception e) { return false; }
        }));
        client.stop();
        server.stop(0);
        int dead = PlayerClient.forTest(port, ev -> {}).command("play").get(5, TimeUnit.SECONDS);
        check("live: command to a stopped player reports -1", dead == -1);

        plantUmlChecks();
        ChangeChecks.run(PY, WIN);
        ShareChecks.run(PY);
        licenseFileChecks();

        System.out.println(passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    /**
     * PlantUML as the plugin ships it (codewalk/plantuml/, the MIT edition 1.2026.9). The real path:
     * ＋ New walk's own render call with the shipped jar and this JVM's Java, then the shipped engine reads the parts as
     * validation does. plantuml-mit-1.2026.8 (PlantUML Integration's) names no sequence participant.
     */
    /** B5 D3 + B6: the walk player's code license ships whole (LICENSE plus the additional permission), with no email. */
    private static void licenseFileChecks() throws Exception {
        java.nio.file.Path eng = java.nio.file.Path.of(System.getProperty("codewalk.engine", "engine-not-set")).toAbsolutePath();
        java.nio.file.Path kit = java.nio.file.Path.of(System.getProperty("codewalk.starter", "starter-not-set")).toAbsolutePath();
        if (!java.nio.file.Files.isRegularFile(eng.resolve("codewalk.py")) || !java.nio.file.Files.isDirectory(kit.resolve("sample-source"))) {
            skip("license files: no shipped engine and starter kit here");
            return;
        }
        List<String> parts = List.of(   // REVIEW-B5-01: the whole permission, not only its first words
                "In addition to the rights granted by the PolyForm Strict License 1.0.0, the licensor permits you to make changes "
                        + "to your own copy of the software for your own noncommercial use.",
                "This permission does not allow you to distribute the software, changed or unchanged, or to make your changes "
                        + "available to anyone else.",
                "Publishing changes in a fork is not permitted.");
        List<String> perms = new java.util.ArrayList<>();
        for (java.nio.file.Path d : List.of(eng, kit.resolve("sample-source"))) {
            java.nio.file.Path f = d.resolve("ADDITIONAL-PERMISSION.md");
            String perm = java.nio.file.Files.isRegularFile(f) ? java.nio.file.Files.readString(f) : "";
            String flat = perm.trim().replaceAll("\\s+", " ");
            perms.add(perm);
            check("license files: " + d.getFileName() + "/ has LICENSE (PolyForm Strict) and the whole ADDITIONAL-PERMISSION.md, no email address",
                    java.nio.file.Files.readString(d.resolve("LICENSE")).startsWith("# PolyForm Strict License 1.0.0")
                            && perm.startsWith("# Additional permission") && parts.stream().allMatch(flat::contains) && !perm.contains("@"));
        }
        check("license files: engine/ and sample-source/ carry the same permission text", perms.get(0).equals(perms.get(1)));
    }

    private static void plantUmlChecks() throws Exception {
        java.nio.file.Path dir = java.nio.file.Path.of(System.getProperty("codewalk.plantuml", "plantuml-not-set"));
        java.nio.file.Path eng = java.nio.file.Path.of(System.getProperty("codewalk.engine", "engine-not-set")).toAbsolutePath();
        if (!java.nio.file.Files.isDirectory(dir) || !java.nio.file.Files.isRegularFile(eng.resolve("codewalk.py"))) {
            skip("plantuml: no shipped PlantUML folder or engine here");
            return;
        }
        java.nio.file.Path jar;
        try (var s = java.nio.file.Files.list(dir)) { jar = s.filter(f -> f.getFileName().toString().matches("plantuml.*\\.jar")).sorted().findFirst().orElse(null); }
        java.nio.file.Path noticeFile = dir.resolve("NOTICE.txt");
        String notice = java.nio.file.Files.isRegularFile(noticeFile) ? java.nio.file.Files.readString(noticeFile) : "";
        String sha = jar == null ? "" : java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(java.nio.file.Files.readAllBytes(jar)));
        check("plantuml: the plugin ships PlantUML's jar, the very file its NOTICE.txt names (SHA-256)",
                jar != null && notice.contains("File     " + jar.getFileName()) && notice.contains("SHA-256  " + sha));
        check("plantuml: its notices and license texts ship with it (MIT; ditaa LGPL-3.0+; Smetana EPL-1.0; not under the Codewalk license)",
                notice.contains("under the terms of the MIT License") && notice.contains("Efstathios Sideris") && notice.contains("AT&T Intellectual Property")
                        && notice.contains("NOT covered by the Codewalk license") && notice.contains("plantuml-mit-1.2026.9-sources.jar")
                        && List.of("LGPL-3.0.txt", "GPL-3.0.txt", "EPL-1.0.txt").stream().allMatch(f -> java.nio.file.Files.isRegularFile(dir.resolve(f))));
        if (jar == null) return;

        java.nio.file.Path wd = java.nio.file.Files.createTempDirectory("cw-plantuml-");
        try {
            java.nio.file.Path assets = java.nio.file.Files.createDirectories(wd.resolve("assets"));
            java.nio.file.Files.writeString(assets.resolve("seq.puml"), "@startuml\nbox \"Server\"\nparticipant \"Player\" as player\nend box\n"
                    + "participant \"Page\" as page\nplayer -> page : event\npage -> player : command\n@enduml\n");
            java.nio.file.Files.writeString(assets.resolve("parts.puml"), "@startuml\npackage server {\n  component \"Player\" as player\n}\n"
                    + "component \"Page\" as page\nplayer --> page\n@enduml\n");
            String javaExe = java.nio.file.Path.of(System.getProperty("java.home"), "bin", WIN ? "java.exe" : "java").toString();
            WalkGenerator.Rendered note = WalkGenerator.render(javaExe, jar.toString(), wd);
            // the same two diagrams again, with Graphviz out of reach: PlantUML then lays them out itself (Smetana)
            java.nio.file.Path bare = java.nio.file.Files.createDirectories(wd.resolve("bare"));
            ProcessBuilder pb = new ProcessBuilder(javaExe, "-Xms64m", "-Xmx512m", "-Djava.awt.headless=true", "-jar", jar.toString(), "-tsvg", "-o", bare.toString(),
                    assets.resolve("seq.puml").toString(), assets.resolve("parts.puml").toString()).redirectErrorStream(true);
            pb.environment().put("GRAPHVIZ_DOT", wd.resolve("no-graphviz").resolve(WIN ? "dot.exe" : "dot").toString());
            Process p = pb.start();
            p.getOutputStream().close();
            String bareOut = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            boolean bareDone = p.waitFor(3, TimeUnit.MINUTES) && p.exitValue() == 0;
            Process py = new ProcessBuilder(PY, "-X", "utf8", "-E", "-s", "-B", "-c", String.join("\n",
                    "import sys, json, pathlib; sys.path.insert(0, sys.argv[1]); import codewalk",
                    "out = {}",
                    "for where in sys.argv[2:]:",
                    "    for n in ('seq', 'parts'):",
                    "        comps = codewalk.diagram_components({'svg': n + '.svg'}, pathlib.Path(where))",
                    "        out[pathlib.Path(where).name + '/' + n] = {r: comps.get(codewalk.resolve_component(r, comps)[0]) if comps is not None else None",
                    "                                       for r in ('player', 'page', 'server')}",
                    "print(json.dumps(out, sort_keys=True))"),
                    eng.toString(), assets.resolve("svg").toString(), bare.toString()).redirectErrorStream(true).start();
            String parts = new String(py.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
            py.waitFor(1, TimeUnit.MINUTES);
            String seq = "{\"page\": \"participant\", \"player\": \"participant\", \"server\": null}";
            String comp = "{\"page\": \"entity\", \"player\": \"entity\", \"server\": \"cluster\"}";
            check("plantuml: New walk's render draws both diagrams with the shipped jar (" + note.text() + ")", note.ok() && note.text().equals("rendered 2 diagram(s)"));
            check("plantuml: the shipped engine finds every part: sequence participants (older jars named none), components, packages",
                    parts.contains("\"svg/seq\": " + seq) && parts.contains("\"svg/parts\": " + comp));
            check("plantuml: without Graphviz the same parts are drawn (PlantUML's own layout)",
                    bareDone && parts.contains("\"bare/seq\": " + seq) && parts.contains("\"bare/parts\": " + comp));
            if (!parts.contains("\"bare/parts\": " + comp) || !parts.contains("\"svg/seq\": " + seq)) System.out.println("  parts: " + parts + "\n  plantuml: " + bareOut.strip());
            // an agent-written diagram may not pull a file in (PlantUML's SANDBOX profile): the secret must not be drawn
            java.nio.file.Files.writeString(wd.resolve("secret.iuml"), "Alice -> Bob : SECRET-7e57\n");
            java.nio.file.Files.writeString(assets.resolve("inc.puml"), "@startuml\n!include ../secret.iuml\nAlice -> Bob : ok\n@enduml\n");
            WalkGenerator.Rendered inc = WalkGenerator.render(javaExe, jar.toString(), wd);
            java.nio.file.Path incSvg = assets.resolve("svg").resolve("inc.svg");
            check("plantuml: New walk's render refuses !include of a local file (SANDBOX)", java.nio.file.Files.isRegularFile(incSvg)
                    && !java.nio.file.Files.readString(incSvg, StandardCharsets.UTF_8).contains("SECRET-7e57"));
            check("plantuml: the refused include is reported as a diagram error naming the file (" + inc.text() + ")",
                    !inc.ok() && inc.text().equals("PlantUML found errors in inc.puml (line 2)"));
            // a broken diagram whose SVG the agent already drew (newer than its source): PlantUML's error picture would
            // validate, so New walk renders every diagram and reports it
            java.nio.file.Files.delete(assets.resolve("inc.puml"));
            java.nio.file.Files.writeString(assets.resolve("bad.puml"), "@startuml\nAlice -> : broken ((\nthis is not plantuml\n@enduml\n");
            java.nio.file.Path badSvg = assets.resolve("svg").resolve("bad.svg");
            java.nio.file.Files.writeString(badSvg, "<svg>the agent's</svg>");
            java.nio.file.Files.setLastModifiedTime(badSvg, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 3_600_000));
            WalkGenerator.Rendered bad = WalkGenerator.render(javaExe, jar.toString(), wd);
            check("plantuml: a broken diagram fails New walk's render, also one the agent drew itself (" + bad.text() + ")",
                    !bad.ok() && bad.text().startsWith("PlantUML found errors in bad.puml (line ") && !bad.text().contains("seq.puml")
                            && !java.nio.file.Files.readString(badSvg, StandardCharsets.UTF_8).contains("the agent's"));
        } finally {
            try (var w = java.nio.file.Files.walk(wd)) { w.sorted(java.util.Comparator.reverseOrder()).forEach(f -> f.toFile().delete()); }
        }
    }
}
