package dev.arahet.idea.core;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;

/** Walks as files through the shipped engine (WalkShare), and the voice switch of a running player. Part of CoreChecks. */
final class ShareChecks {
    static final String VOICE = "en-US-AvaNeural";

    static void run(String python) throws Exception {
        check("share: the file's name says walk and version", WalkShare.fileName(Path.of("walks/air/air.v5.walk.json")).equals("air-v5.codewalk.zip")
                && WalkShare.fileName(Path.of("tour.walk.json")).equals("tour.codewalk.zip"));
        words();
        Path engine = Path.of(System.getProperty("codewalk.engine", "build/pkg/codewalk/engine")), fx = Path.of(System.getProperty("codewalk.fixture", "fixture-not-set"));
        if (!Files.isRegularFile(engine.resolve("codewalk.py")) || !Files.isDirectory(fx)) return;
        Path t = Files.createTempDirectory("share checks "), state = t.resolve("state"), listener = Files.createDirectories(t.resolve("listener's project"));
        try {
            Path author = Files.createDirectories(t.resolve("author")), walk = Files.createDirectories(author.resolve("walks/tour")).resolve("tour.v2.walk.json");
            Files.writeString(author.resolve("a.py"), "def a():\n    return 1\n");
            Files.writeString(walk, ("{'schema':'codewalk-script-v1','id':'tour','version':2,'title':'Tour ✋','project':{'name':'demo','root':'../..'},'chapters':[{'id':'c1','title':'One','items':[{'id':'i1','title':'One',"
                    + "'phrases':[{'id':'p1','text':'First – phrase.','code':{'file':'a.py','start':1,'end':2}},{'id':'p2','text':'Second.'}]}]}]}").replace('\'', '"'));
            String key = key("First – phrase.");
            Path cache = Files.createDirectories(NativePlayer.audioCache(state));
            Files.write(cache.resolve(key + ".mp3"), "ID3 a clip".getBytes(StandardCharsets.UTF_8));
            Files.writeString(cache.resolve(key + ".json"), "{\"durationSec\": 2.0}");
            WalkShare.Tools tools = new WalkShare.Tools(python, engine, state, null, null);
            WalkShare.Plan plan = WalkShare.plan(tools, walk, author, VOICE, null);
            check("share: the plan counts phrases, recordings and code files", plan.ok() && plan.phrases() == 2 && plan.recorded() == 1 && plan.missingChars() == 7 && plan.chars() == 22 && plan.codeFiles() == 1
                    && plan.codeBytes() > 0 && plan.title().equals("Tour ✋"), String.valueOf(plan));
            Path file = t.resolve("out files").resolve("tour ✋.codewalk.zip");
            WalkShare.Packed p = WalkShare.pack(tools, walk, author, VOICE, file, true, WalkShare.Record.NONE, true, null);
            check("share: export writes one file with the recording and the code", p.ok() && p.audio() == 1 && p.code() && p.bytes() == Files.size(file), String.valueOf(p));
            WalkShare.Packed noKey = WalkShare.pack(tools, walk, author, VOICE, t.resolve("c.zip"), true, WalkShare.Record.ALL, false, null);
            check("share: recording without an allowed key is refused, and no file is left", !noKey.ok() && !Files.exists(t.resolve("c.zip")), noKey.error());
            WalkShare.Tools other = new WalkShare.Tools(python, engine, t.resolve("listener state"), null, null);
            WalkShare.Imported look = WalkShare.add(other, file, listener, true, null, null);
            check("share: looking at a file changes nothing in the project", look.ok() && look.folder().equals("walks/tour") && look.code().equals("file") && empty(listener), String.valueOf(look));
            WalkShare.Imported swapped = WalkShare.add(other, file, listener, false, "0".repeat(64), null);
            check("share: a file that was replaced after the question is refused", !swapped.ok() && swapped.error().startsWith("The file has changed") && empty(listener), swapped.error());
            WalkShare.Imported in = WalkShare.add(other, file, listener, false, look.sha256(), null);
            List<WalkCatalog.Entry> list = WalkCatalog.list(listener);
            check("share: the imported walk is in the project's walk list and playable", in.ok() && in.audio() == 1 && list.size() == 1 && list.get(0).playable() && list.get(0).file().equals(in.walk())
                    && WalkShare.recorded(in.walk()), in + " " + list);
            check("share: the same file again is recognized", WalkShare.add(other, file, listener, false, null, null).already());
            Files.writeString(t.resolve("no.zip"), "no zip");
            WalkShare.Imported bad = WalkShare.add(other, t.resolve("no.zip"), listener, false, null, null);
            check("share: a file that is no walk is refused with a reason", !bad.ok() && bad.error().contains("not a valid walk file"), bad.error());
            WalkShare.Packed noCode = WalkShare.pack(tools, walk, author, VOICE, t.resolve("b.zip"), false, WalkShare.Record.NONE, false, null);
            Path stranger = Files.createDirectories(t.resolve("stranger"));
            WalkShare.Imported refused = WalkShare.add(other, t.resolve("b.zip"), stranger, false, null, null);
            check("share: without the code, a project that doesn't have it is told what to do", noCode.ok() && !refused.ok() && refused.error().contains("doesn't have a.py") && empty(stranger), refused.error());
            check("share: the plan has the time that recording takes", plan.estimateMissingSec() > 0 && plan.estimateAllSec() >= plan.estimateMissingSec() && plan.estimateAllSec() < 60, String.valueOf(plan));
            // a walk of the same name: the check says what is there; Replace moves it whole to walks/.replaced/ and nothing is deleted
            Files.writeString(walk, Files.readString(walk, StandardCharsets.UTF_8).replace("Tour ✋", "Tour ✋ again"), StandardCharsets.UTF_8);
            Path again = t.resolve("again.codewalk.zip");
            check("share: the second file is made", WalkShare.pack(tools, walk, author, VOICE, again, true, WalkShare.Record.NONE, true, null).ok());
            WalkShare.Imported second = WalkShare.add(other, again, listener, true, null, null);
            check("share: a walk of the same name that is not the same one is reported, with its versions and a token", second.ok() && !second.already() && second.existing() != null
                    && second.existing().folder().equals("walks/tour") && second.existing().version() == 2 && second.existing().versions().equals(List.of(2)) && second.existing().token().length() == 32 && second.replacedTo() == null, String.valueOf(second));
            check("share: the same file again has no such question", WalkShare.add(other, file, listener, true, null, null).existing() == null);
            WalkShare.Imported stale = WalkShare.add(other, again, listener, false, second.sha256(), "0".repeat(32), null);
            check("share: a replace with an old token is refused and changes nothing", !stale.ok() && stale.error().contains("has changed since you were asked") && WalkCatalog.list(listener).size() == 1
                    && Files.isRegularFile(in.walk()), stale.error());
            WalkShare.Imported replaced = WalkShare.add(other, again, listener, false, second.sha256(), second.existing().token(), null);
            Path kept = listener.resolve(String.valueOf(replaced.replacedTo()));
            List<WalkCatalog.Entry> after = WalkCatalog.list(listener);
            check("share: Replace puts the new walk in place and moves the old one whole to walks/.replaced/", replaced.ok() && replaced.replacedTo().startsWith("walks/.replaced/tour-") && replaced.folder().equals("walks/tour")
                    && Files.readString(kept.resolve("tour.v2.walk.json"), StandardCharsets.UTF_8).contains("\"Tour ✋\"") && Files.isDirectory(kept.resolve("audio")) && Files.readString(replaced.walk(), StandardCharsets.UTF_8).contains("Tour ✋ again"), String.valueOf(replaced));
            check("share: the walk list shows the new walk once and ignores .replaced", after.size() == 1 && after.get(0).title().equals("Tour ✋ again") && WalkIndex.find(listener, "tour") != null, String.valueOf(after));
            check("share: canceling ends the engine", "canceled".equals(WalkShare.add(other, file, listener, false, null, () -> true).error()));

            // a player with neither key nor consent: the recording plays, the voice switch works
            for (boolean sound : new boolean[]{true, false}) {
                NativePlayer.Running np = NativePlayer.start(new NativePlayer.Config(python, engine, in.walk(), list.get(0).walkRoot(), t.resolve("listener state"), 60890, 60899, null, null, sound), Duration.ofSeconds(40));
                try {
                    PlayerClient c = PlayerClient.forTest(np.port, ev -> {});
                    JsonObject first = state(c);
                    c.commandReply("play", new JsonObject(), null).get();
                    String trace = "";
                    for (int i = 0; i < 50 && !trace.contains("\"type\": \"phrase\""); i++) { Thread.sleep(100); trace = Files.readString(np.runDir.resolve("player").resolve("trace.jsonl")); }
                    boolean clip = trace.contains("/audio/" + key + ".mp3");
                    if (sound) {
                        check("voice: a recording that came with the walk plays without a key, in its own voice", clip && first.get("voice").getAsString().equals(VOICE) && first.get("sound").getAsBoolean(), first.toString());
                        JsonObject a = new JsonObject(); a.addProperty("value", "off");
                        boolean ok = c.commandReply("sound", a, null).get().get("ok").getAsBoolean();
                        check("voice: it can be switched off while a phrase plays, and the phrase goes on", ok && !state(c).get("sound").getAsBoolean() && "playing".equals(state(c).get("status").getAsString()));
                    } else check("voice: a player started with the voice off plays captions only", !clip && !first.get("sound").getAsBoolean() && "playing".equals(state(c).get("status").getAsString()), trace);
                } finally { NativePlayer.stop(np); }
            }
        } finally {
            try (Stream<Path> s = Files.walk(t)) { for (Path f : s.sorted(java.util.Comparator.reverseOrder()).toList()) try { Files.deleteIfExists(f); } catch (java.io.IOException ignored) {} }
        }
    }

    /** The words of the dialogs and the walk list, and the progress that the engine reports: no engine of the project needed. */
    static void words() throws Exception {
        check("share words: times", WalkShare.duration(0).equals("less than a minute") && WalkShare.duration(44).equals("less than a minute") && WalkShare.duration(45).equals("about 1 minute")
                && WalkShare.duration(96).equals("about 2 minutes") && WalkShare.duration(246).equals("about 4 minutes") && WalkShare.duration(5400).equals("about 2 hours") && WalkShare.duration(3600).equals("about 1 hour"),
                WalkShare.duration(0) + " / " + WalkShare.duration(45) + " / " + WalkShare.duration(246) + " / " + WalkShare.duration(5400));
        check("share words: the progress line", WalkShare.progressText(new WalkShare.Progress(22, 75, 154)).equals("Recording phrase 23 of 75, about 3 minutes left")
                && WalkShare.progressText(new WalkShare.Progress(0, 2, 36)).equals("Recording phrase 1 of 2, less than a minute left")
                && WalkShare.progressText(new WalkShare.Progress(2, 2, 0)).equals("Recording phrase 2 of 2, less than a minute left"), WalkShare.progressText(new WalkShare.Progress(22, 75, 154)));
        check("share words: the versions that are there", WalkShare.versionsText(List.of(5)).equals("version 5") && WalkShare.versionsText(List.of(6, 5)).equals("versions 6 and 5")
                && WalkShare.versionsText(List.of(7, 6, 5)).equals("versions 7, 6 and 5")
                && WalkShare.versionsText(List.of(8, 7, 6, 5, 4, 3, 2, 1)).equals("versions 1 to 8") && WalkShare.versionsText(List.of(8, 6, 5, 1)).equals("versions 8, 6, 5 and 1"));
        Path t = Files.createTempDirectory("share words ");
        try {
            String hostile = "<img src=\"http://example.invalid/x.png\"> & <b>bold</b> " + "long ".repeat(20) + "end";
            Path walks = Files.createDirectories(t.resolve("walks"));
            Files.writeString(walks.resolve("a.walk.json"), "{\"id\":\"a\",\"version\":5,\"title\":" + new com.google.gson.Gson().toJson(hostile) + ",\"project\":{\"root\":\"..\"},\"chapters\":[]}");
            Files.createDirectories(walks.resolve(".replaced/a-20261214T120000Z"));
            Files.writeString(walks.resolve(".replaced/a-20261214T120000Z/a.walk.json"), "{\"id\":\"a\",\"version\":4,\"title\":\"old\",\"project\":{\"root\":\"../../..\"},\"chapters\":[]}");
            List<WalkCatalog.Entry> list = WalkCatalog.list(t);
            String tip = list.isEmpty() ? "" : list.get(0).tooltip();
            check("catalog: walks/.replaced is not scanned", list.size() == 1 && list.get(0).version() == 5, String.valueOf(list));
            check("catalog: the tooltip has the whole name and the version, and a name from a file is never HTML", tip.startsWith("<html>") && tip.contains("(version 5)") && tip.contains("end (version 5)") && tip.contains("&lt;img src=&quot;http://example.invalid/x.png&quot;&gt; &amp; &lt;b&gt;bold&lt;/b&gt;")
                    && !tip.contains("<img") && !tip.contains("<b>") && tip.indexOf('<', 1) == tip.indexOf("<body"), tip);
            Files.writeString(walks.resolve("a.walk.json"), "{\"id\":\"a\",\"title\":\"Short\",\"project\":{\"root\":\"..\"},\"chapters\":[]}");
            check("catalog: a short name has its version in the tooltip too", WalkCatalog.list(t).get(0).tooltip().equals("<html><body>Short (version 1) (no code)</body></html>"), WalkCatalog.list(t).get(0).tooltip());
            // a change to an older version: is a newer one in the same folder?
            Path vd = Files.createDirectories(t.resolve("versions")), other = Files.createDirectories(vd.resolve("elsewhere"));
            java.util.function.BiConsumer<Path, String> put = (f, js) -> { try { Files.writeString(f, js); } catch (java.io.IOException e) { throw new RuntimeException(e); } };
            java.util.function.BiFunction<String, Integer, String> w = (id, v) -> "{\"id\":\"" + id + "\",\"version\":" + v + ",\"title\":\"T\",\"project\":{\"root\":\"..\"},\"chapters\":[]}";
            put.accept(vd.resolve("x.v5.walk.json"), w.apply("x", 5)); put.accept(vd.resolve("x.v6.walk.json"), w.apply("x", 6));
            put.accept(vd.resolve("y.v9.walk.json"), w.apply("y", 9)); put.accept(other.resolve("x.v8.walk.json"), w.apply("x", 8)); put.accept(vd.resolve("broken.walk.json"), "{ not json");
            WalkCatalog.Newer n5 = WalkCatalog.newer(vd.resolve("x.v5.walk.json"));
            check("newer: an older version open: the newer one in the same folder is found, other walks and other folders are not", n5 != null && n5.open() == 5 && n5.newest() == 6 && n5.file().getFileName().toString().equals("x.v6.walk.json"), String.valueOf(n5));
            check("newer: the newest version open: no question", WalkCatalog.newer(vd.resolve("x.v6.walk.json")) == null);
            check("newer: an unreadable or missing file: no question", WalkCatalog.newer(vd.resolve("broken.walk.json")) == null && WalkCatalog.newer(vd.resolve("none.walk.json")) == null && WalkCatalog.newer(null) == null);
            check("newer: the message", n5 != null && n5.message().equals("You are on version 5, but version 6 is newer. A change to version 5 won't contain what version 6 changed."), n5 == null ? "" : n5.message());
            put.accept(vd.resolve("x.v7.walk.json"), w.apply("x", 7));
            check("newer: with several, the highest", WalkCatalog.newer(vd.resolve("x.v5.walk.json")).newest() == 7 && WalkCatalog.newer(vd.resolve("x.v6.walk.json")).newest() == 7);
            // the engine's progress file, read while it works: a stand-in engine writes it three times
            Path engine = Files.createDirectories(t.resolve("fake engine"));
            Files.writeString(engine.resolve("codewalk.py"), String.join("\n", "import sys, json, time",
                    "a = sys.argv[1:]",
                    "f = a[a.index('--progress-file') + 1]",
                    "for d in range(3):",
                    "    open(f, 'w').write(json.dumps({'done': d, 'total': 3, 'leftSec': (3 - d) * 40}))",
                    "    time.sleep(0.7)",
                    "print(json.dumps({'status': 'PASS', 'bytes': 10, 'audio': 3, 'phrases': 3, 'code': False, 'codeFiles': 0}))", ""));
            List<WalkShare.Progress> seen = new java.util.concurrent.CopyOnWriteArrayList<>();
            WalkShare.Packed p = WalkShare.pack(new WalkShare.Tools(CoreChecks.PY, engine, t.resolve("state"), null, null), walks.resolve("a.walk.json"), t, VOICE, t.resolve("o.zip"), true, WalkShare.Record.ALL, false, null, seen::add);
            check("share: the progress the engine writes reaches the dialog while it works", p.ok() && seen.size() >= 2 && seen.get(0).total() == 3 && seen.get(seen.size() - 1).done() >= 1 && WalkShare.progressText(seen.get(0)).startsWith("Recording phrase 1 of 3"), seen + " " + p.error());
            seen.clear();
            WalkShare.pack(new WalkShare.Tools(CoreChecks.PY, engine, t.resolve("state"), null, null), walks.resolve("a.walk.json"), t, VOICE, t.resolve("o.zip"), true, WalkShare.Record.NONE, false, null, seen::add);
            check("share: no progress is asked for when nothing is recorded", seen.isEmpty());
        } finally {
            try (Stream<Path> s = Files.walk(t)) { for (Path f : s.sorted(java.util.Comparator.reverseOrder()).toList()) try { Files.deleteIfExists(f); } catch (java.io.IOException ignored) {} }
        }
    }

    private static void check(String name, boolean ok) { CoreChecks.check(name, ok); }
    private static void check(String name, boolean ok, String detail) { CoreChecks.check(ok ? name : name + ": " + detail, ok); }
    private static JsonObject state(PlayerClient c) { return JsonParser.parseString(c.getText("/api/state")).getAsJsonObject().getAsJsonObject("state"); }
    private static boolean empty(Path dir) throws Exception { try (Stream<Path> s = Files.list(dir)) { return s.findAny().isEmpty(); } }
    private static String key(String text) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest((VOICE + "\n" + text).getBytes(StandardCharsets.UTF_8))).substring(0, 24);
    }
}
