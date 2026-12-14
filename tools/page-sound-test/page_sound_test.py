#!/usr/bin/env python3
"""Who plays a phrase's sound when a page connects late: page.html against the real player, in headless Chrome.

The bug this guards: Play (or a goto) that reaches the player before its page has connected left the phrase "playing"
with no sound, for good: the page that connected next only loaded the clip and waited for a click, and the player
waited for that clip's end. The page now plays such an orphaned phrase itself, unless another page has the sound.

Everything runs in a new temp folder: the real engine (codewalk.py serve) with its own consent file, positions and a
TTS cache of 2-second silent clips written here (named the way the engine names clips), so no Azure key, network or
real clip is used. Chrome runs headless and muted with its own profile; it and the player are stopped by PID.

  1 a goto before any page: the page that connects plays it, and the walk moves on
  2 a second page while the first one plays: it stays silent, the sound stays where it was
  3 a page where the browser refuses sound without a click: it says so (audio-blocked), nothing else plays
  4 Play pressed in that page does the rest (the click case the old behavior was made for): not automated

The second bug this guards (found live 11 Dec 2026, in 0.1.0): a spoken answer takes the page's only audio element, so
Play after it found no phrase to resume: "playing", no sound, for good. The page now loads the phrase again and goes on
from where it was paused.

  5 a question while the walk is paused, the answer spoken to its end, Play: the phrase goes on from its place, then the next one
  6 a question while a phrase plays, the answer stopped with Stop answer, Play: the same
  7 a second answer before the first one ends, Play: the phrase still goes on from its own place, not from the answer's
  8 the phrase had already been heard to its end before the question: Play moves on and does not repeat it
  9 the page is opened again during the answer, then Play from outside the page: the phrase plays and the walk moves on
 10 a second, silent page is open: Play after the answer sounds in one page only

The voice switch (sound on/off, M):

 11 off while a phrase plays: the clip stops, the walk goes on as text with no sound; on again: the phrase on screen is said from its start
 12 off and on while paused: nothing sounds until Play, which says the phrase from its start; off while paused, Play: text only

Usage (Windows Python): page_sound_test.py --page <page.html> [--engine <folder with codewalk.py>] [--walk <walk.json>]
          [--chrome <chrome.exe>] [--out <results.txt>] [--keep]
"""
import argparse, hashlib, json, os, shutil, socket, subprocess, sys, tempfile, time, urllib.request, wave
from pathlib import Path

HERE = Path(__file__).resolve().parent
PLUGIN = HERE.parents[1]
REPO = next((d for d in (PLUGIN / "codewalk", PLUGIN.parent) if (d / "codewalk.py").is_file()), PLUGIN / "codewalk")   # Codewalk's source
VOICE = "en-US-AndrewNeural"

ap = argparse.ArgumentParser()
ap.add_argument("--page", default=str(REPO / "page.html"))
ap.add_argument("--engine", default=str(REPO))
ap.add_argument("--walk", default=str(REPO / "walks" / "codewalk-design" / "codewalk-design.walk.json"))
ap.add_argument("--chrome", default=r"C:\Program Files\Google\Chrome\Application\chrome.exe")
ap.add_argument("--out")
ap.add_argument("--keep", action="store_true")
a = ap.parse_args()

T = Path(tempfile.mkdtemp(prefix="cw-page-sound-"))
lines, passed, failed = [], 0, 0
procs, outs = [], []


def say(s):
    print(s, flush=True); lines.append(s)


def check(name, ok, detail=""):
    global passed, failed
    if ok: passed += 1
    else: failed += 1
    say(("PASS " if ok else "FAIL ") + name + ("" if ok or not detail else "  -- " + str(detail)[:400]))


def silent_clip(path, seconds=2.0):
    with wave.open(str(path), "wb") as w:                     # a WAV under the .mp3 name: Chrome sniffs the bytes
        w.setnchannels(1); w.setsampwidth(2); w.setframerate(8000); w.writeframes(b"\0\0" * int(8000 * seconds))


def phrases(walk):
    d = json.loads(Path(walk).read_text(encoding="utf-8"))
    return [ph for c in d["chapters"] for it in c["items"] for ph in it["phrases"]]


def free_port():
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0)); return s.getsockname()[1]


class Player:
    def __init__(self, name, seconds=2.0, answers=(), walk=None):
        self.walk = walk = str(walk or a.walk)
        self.dir = T / name
        (self.dir / "player").mkdir(parents=True)
        cache = self.dir / "tts-cache"; cache.mkdir()
        for text, sec in [(ph["text"], seconds) for ph in phrases(walk)] + list(answers):   # silent clips, named like the engine's
            key = hashlib.sha256(f"{VOICE}\n{text}".encode("utf-8")).hexdigest()[:24]
            silent_clip(cache / f"{key}.mp3", sec)
            (cache / f"{key}.json").write_text(json.dumps({"voice": VOICE, "text": text, "durationSec": sec}), encoding="utf-8")
        (self.dir / "consent.json").write_text('{"azure": true, "claude": false}\n', encoding="utf-8")
        self.port = free_port()
        env = {k: v for k, v in os.environ.items() if not k.startswith("CODEWALK_")}
        env.update(CODEWALK_KEY_FILE=str(self.dir / "no-key.env"), CODEWALK_CONSENT_FILE=str(self.dir / "consent.json"),
                   CODEWALK_CACHE_DIR=str(cache), CODEWALK_IDEA_LAUNCHER="disabled", CODEWALK_PAGE=str(Path(a.page).resolve()),
                   PYTHONIOENCODING="utf-8")
        cmd = [sys.executable, "-X", "utf8", "-E", "-s", "-B", str(Path(a.engine) / "codewalk.py"), "serve", "--script", walk,
               "--port", str(self.port), "--run-dir", str(self.dir / "player"), "--positions", str(self.dir / "positions"),
               "--voice", VOICE, "--no-ide", "--ide-start", "never", "--answerer", "off"]
        self.out = open(self.dir / "player.out", "wb")
        self.p = subprocess.Popen(cmd, env=env, stdout=self.out, stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL,
                                  creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        procs.append(self.p); outs.append(self.out)
        self.url = f"http://127.0.0.1:{self.port}/"
        for _ in range(100):
            if (self.dir / "player" / "server.json").exists(): break
            time.sleep(0.1)
        else: raise SystemExit("the player did not start: " + (self.dir / "player.out").read_text(errors="replace")[-800:])

    def cmd(self, c, **args):
        req = urllib.request.Request(self.url + "api/cmd", data=json.dumps({"cmd": c, "args": args, "source": "test"}).encode(),
                                     headers={"Content-Type": "application/json", "X-Codewalk": "1"}, method="POST")
        with urllib.request.urlopen(req, timeout=10) as r: return json.loads(r.read())

    def trace(self):
        f = self.dir / "player" / "trace.jsonl"
        return [json.loads(l) for l in f.read_text(encoding="utf-8").splitlines() if l.strip()] if f.exists() else []

    def wait(self, pred, seconds):
        end = time.time() + seconds
        while time.time() < end:
            hit = pred(self.trace())
            if hit: return hit
            time.sleep(0.25)
        return None


def page(player, name, autoplay=True):
    prof = player.dir / ("chrome-" + name)
    cmd = [a.chrome, "--headless=new", "--mute-audio", "--disable-gpu", "--no-first-run", "--no-default-browser-check",
           "--disable-extensions", "--disable-background-networking", "--user-data-dir=" + str(prof),
           "--autoplay-policy=" + ("no-user-gesture-required" if autoplay else "user-gesture-required"), player.url]
    p = subprocess.Popen(cmd, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
    procs.append(p)
    return p


def stop(p):
    if p.poll() is None:
        subprocess.run(["taskkill", "/PID", str(p.pid), "/T", "/F"], capture_output=True)   # our own PID and its children only


def pages_ready(t): return [e.get("pageId") for e in t if e.get("kind") == "page" and e.get("event") == "page-ready"]
def started(t, pid=None): return [e for e in t if e.get("kind") == "page" and e.get("event") == "audio-started" and (pid is None or e.get("pageId") == pid)]
def page_events(t, name, kind="phrase"): return [e for e in t if e.get("kind") == "page" and e.get("event") == name and e.get("audioKind") == kind]
def phrase_events(t): return [e for e in t if e.get("kind") == "event" and e.get("type") == "phrase"]


try:
    ids = [ph["id"] for ph in phrases(a.walk)]
    say(f"page: {a.page}\nwalk: {a.walk} ({len(ids)} phrases)\nfolder: {T}")

    # 1 ---------------------------------------------------------------------------------------------------------------
    P = Player("p1")
    r = P.cmd("goto", phrase=ids[0])
    first = P.wait(lambda t: [e for e in phrase_events(t) if e.get("phraseId") == ids[0]], 5)
    check("1 the goto is taken with no page connected (playing, with a clip)", bool(first) and first[-1].get("status") == "playing" and first[-1].get("audio"), first or r)
    time.sleep(1.0)
    A = page(P, "A")
    ready = P.wait(lambda t: pages_ready(t), 20)
    a_id = ready[0] if ready else None
    check("1 page A connects after the phrase began", bool(a_id))
    got = P.wait(lambda t: started(t, a_id), 8)
    check("1 page A plays the phrase that was waiting for a page", bool(got) and got[0].get("phraseId") == ids[0], got)
    moved = P.wait(lambda t: [e for e in phrase_events(t) if e.get("phraseId") == ids[1] and e.get("status") == "playing"], 12)
    check("1 the walk moves on to the next phrase", bool(moved))

    # 2 ---------------------------------------------------------------------------------------------------------------
    n_before = len(started(P.trace()))
    B = page(P, "B")
    ready2 = P.wait(lambda t: [p for p in pages_ready(t) if p != a_id], 20)
    b_id = ready2[0] if ready2 else None
    check("2 page B connects while page A plays", bool(b_id))
    time.sleep(5)
    t = P.trace()
    check("2 page B stays silent", not started(t, b_id), started(t, b_id))
    check("2 the sound stays with page A (it goes on playing the next phrases)", len(started(t)) > n_before
          and all(e.get("pageId") == a_id for e in started(t)), [(e.get("phraseId"), e.get("pageId")) for e in started(t)])
    stop(A); stop(B)

    # 3 ---------------------------------------------------------------------------------------------------------------
    Q = Player("p3")
    Q.cmd("goto", phrase=ids[0])
    Q.wait(lambda t: [e for e in phrase_events(t) if e.get("phraseId") == ids[0]], 5)
    time.sleep(1.0)
    C = page(Q, "C", autoplay=False)
    ready3 = Q.wait(lambda t: pages_ready(t), 20)
    c_id = ready3[0] if ready3 else None
    blocked = Q.wait(lambda t: [e for e in t if e.get("kind") == "page" and e.get("event") == "audio-blocked" and e.get("pageId") == c_id], 8)
    t = Q.trace()
    check("3 a browser that wants a click: the page reports the sound as blocked", bool(blocked), [e.get("event") for e in t if e.get("kind") == "page"])
    check("3 nothing plays there and the walk waits for Play", not started(t), started(t))
    stop(C)

    # 5-10: Play after a spoken answer ----------------------------------------------------------------------------------
    ONE, TWO = "The first answer.", "The second answer."

    def playing(pl, pid, after=0):
        return pl.wait(lambda t: [e for e in page_events(t[after:], "audio-started") if e.get("phraseId") == pid], 12)

    def begin(name, **kw):
        """A player with one page that plays the first phrase (6 s clips)."""
        pl = Player(name, seconds=6.0, answers=((ONE, 1.5), (TWO, 1.5)), **kw)
        pg = page(pl, "A")
        check(f"{name[1:]} (setup) the page connects", bool(pl.wait(lambda t: pages_ready(t), 20)))
        pl.cmd("goto", phrase=ids[0])
        check(f"{name[1:]} (setup) the first phrase plays", bool(playing(pl, ids[0])))
        return pl, pg

    def paused_at(pl):
        e = pl.wait(lambda t: page_events(t, "audio-paused"), 6)
        return e[-1]["currentTime"] if e else None

    def ask(pl, text="Why?"):
        pl.cmd("ask", text=text)
        return pl.wait(lambda t: [e for e in t if e.get("kind") == "event" and e.get("type") == "question"], 6)[-1]["question"]["id"]

    def answering(pl, n=1):
        return pl.wait(lambda t: len(page_events(t, "audio-started", "answer")) >= n, 8)

    def resumes(pl, n, at, play=True):
        """Play: the first phrase sounds again from `at`, plays to its end, and the next phrase follows."""
        mark = len(pl.trace())
        if play: pl.cmd("play")
        hit = pl.wait(lambda t: [e for e in t[mark:] if e.get("kind") == "page" and e.get("event") in ("audio-started", "audio-resumed")
                                 and e.get("audioKind") == "phrase" and e.get("phraseId") == ids[0]], 5)
        check(f"{n} Play after the answer: the phrase sounds again", bool(hit), [(e.get("kind"), e.get("type") or e.get("event")) for e in pl.trace()[mark:]])
        check(f"{n} it goes on from where it was paused ({at} s)", bool(hit) and at is not None and abs(hit[0]["currentTime"] - at) < 0.5, hit and hit[0].get("currentTime"))
        check(f"{n} the walk moves on to the next phrase", bool(pl.wait(lambda t: [e for e in phrase_events(t[mark:]) if e.get("phraseId") == ids[1]], 12)))

    P, A = begin("p5")
    time.sleep(1.5); P.cmd("pause"); at = paused_at(P)
    P.cmd("answer", qid=ask(P), text=ONE)
    check("5 the answer is spoken to its end", bool(answering(P)) and bool(P.wait(lambda t: page_events(t, "audio-ended", "answer"), 8)))
    P.wait(lambda t: [e for e in t if e.get("type") == "answer-done"], 5)
    resumes(P, 5, at); stop(A)

    P, A = begin("p6")
    time.sleep(1.5); q = ask(P); at = paused_at(P)
    check("6 a question pauses the phrase", at is not None and at > 0.8, at)
    P.cmd("answer", qid=q, text=ONE); answering(P); P.cmd("stop-answer")
    P.wait(lambda t: [e for e in t if e.get("type") == "answer-done"], 5)
    resumes(P, 6, at); stop(A)

    P, A = begin("p7")
    time.sleep(2.0); P.cmd("pause"); at = paused_at(P)
    q = ask(P); P.cmd("answer", qid=q, text=ONE); answering(P); P.cmd("answer", qid=q, text=TWO)
    check("7 the second answer is spoken", bool(answering(P, 2)) and bool(P.wait(lambda t: page_events(t, "audio-ended", "answer"), 8)))
    P.wait(lambda t: [e for e in t if e.get("type") == "answer-done"], 5)
    resumes(P, 7, at); stop(A)

    w = json.loads(Path(a.walk).read_text(encoding="utf-8"))                  # the same walk, waiting after its first phrase
    w["chapters"][0]["items"][0]["phrases"][0]["pauseAfter"] = True
    w2 = Path(a.walk).with_name(f"page-sound-test-{os.getpid()}.walk.json")   # beside the walk: its root and diagrams are relative
    w2.write_text(json.dumps(w), encoding="utf-8")
    try:
        P, A = begin("p8", walk=w2)
        check("8 (setup) the walk waits after the phrase", bool(P.wait(lambda t: [e for e in t if e.get("type") == "pause" and e.get("source") == "script"], 12)))
        P.cmd("answer", qid=ask(P), text=ONE)
        P.wait(lambda t: [e for e in t if e.get("type") == "answer-done"], 10)
        mark = len(P.trace()); P.cmd("play")
        check("8 Play moves on to the next phrase", bool(P.wait(lambda t: [e for e in page_events(t[mark:], "audio-started") if e.get("phraseId") == ids[1]], 10)))
        again = [e for e in page_events(P.trace()[mark:], "audio-started") if e.get("phraseId") == ids[0]]
        check("8 the phrase already heard is not repeated", not again, again); stop(A)
    finally:
        w2.unlink(missing_ok=True)

    P, A = begin("p9")
    time.sleep(1.5); P.cmd("pause"); paused_at(P)
    P.cmd("answer", qid=ask(P), text=ONE); answering(P); stop(A)
    n = len(pages_ready(P.trace())); B = page(P, "B")
    check("9 the page is open again", bool(P.wait(lambda t: len(pages_ready(t)) > n, 20)))
    time.sleep(0.5); P.cmd("stop-answer"); time.sleep(0.5)
    resumes(P, 9, 0.0); stop(B)                                               # a fresh page starts the phrase again, as it always did

    P, A = begin("p10")
    a_id = pages_ready(P.trace())[0]; B = page(P, "B")
    check("10 (setup) a second page connects", bool(P.wait(lambda t: len(pages_ready(t)) > 1, 20)))
    P.cmd("pause"); at = paused_at(P)
    P.cmd("answer", qid=ask(P), text=ONE); P.wait(lambda t: [e for e in t if e.get("type") == "answer-done"], 10)
    mark = len(P.trace()); resumes(P, 10, at)
    who = {e.get("pageId") for e in P.trace()[mark:] if e.get("event") in ("audio-started", "audio-resumed")}
    check("10 only one page has the sound", who == {a_id}, who); stop(A); stop(B)

    # 11-12: the voice switch --------------------------------------------------------------------------------------------
    def sounds(t): return [e for e in t if e.get("kind") == "page" and e.get("event") in ("audio-started", "audio-resumed")]

    P, A = begin("p11")
    time.sleep(1.5); mark = len(P.trace()); P.cmd("sound", value="off")
    check("11 off: the clip stops at once", bool(P.wait(lambda t: [e for e in t[mark:] if e.get("kind") == "page" and e.get("event") == "audio-paused"], 3)), [e.get("event") for e in P.trace()[mark:]])
    nxt = P.wait(lambda t: phrase_events(t[mark:]), 25)
    check("11 the walk goes on to the next phrase as text", bool(nxt) and nxt[0].get("phraseId") == ids[1] and not nxt[0].get("audio"), nxt)
    check("11 nothing sounds while the voice is off", not sounds(P.trace()[mark:]), sounds(P.trace()[mark:]))
    mark = len(P.trace()); P.cmd("sound", value="on")
    hit = P.wait(lambda t: sounds(t[mark:]), 8)
    check("11 on: the phrase on the screen is said from its start", bool(hit) and hit[0].get("phraseId") == ids[1] and hit[0]["currentTime"] < 0.5, hit)
    check("11 the walk goes on with the voice", bool(P.wait(lambda t: [e for e in page_events(t[mark:], "audio-started") if e.get("phraseId") == ids[2]], 14))); stop(A)

    P, A = begin("p12")
    time.sleep(1.5); P.cmd("pause"); paused_at(P)
    mark = len(P.trace()); P.cmd("sound", value="off"); P.cmd("sound", value="on"); time.sleep(2)
    check("12 switched off and on while paused: nothing sounds yet", not sounds(P.trace()[mark:]), sounds(P.trace()[mark:]))
    P.cmd("play"); hit = P.wait(lambda t: sounds(t[mark:]), 8)
    check("12 Play says the phrase", bool(hit) and hit[0].get("phraseId") == ids[0], hit)
    check("12 the walk moves on", bool(P.wait(lambda t: phrase_events(t[mark:]) and [e for e in phrase_events(t[mark:]) if e.get("phraseId") == ids[1]], 14)))
    P.cmd("pause"); time.sleep(0.5); P.cmd("sound", value="off"); mark = len(P.trace()); P.cmd("play")
    nxt = P.wait(lambda t: [e for e in phrase_events(t[mark:]) if e.get("phraseId") == ids[2]], 25)
    check("12 off while paused, then Play: the walk goes on as text, with no sound", bool(nxt) and not nxt[0].get("audio") and not sounds(P.trace()[mark:]), sounds(P.trace()[mark:])); stop(A)
finally:
    for p in procs: stop(p)
    say(f"{passed} passed, {failed} failed")
    if a.out: Path(a.out).write_text("\n".join(lines) + "\n", encoding="utf-8")
    for f in outs: f.close()
    for _ in range(10):                                       # Windows: Chrome lets go of its profile a moment later
        if a.keep or not T.exists(): break
        shutil.rmtree(T, ignore_errors=True); time.sleep(0.5)
    if T.exists() and not a.keep: say(f"could not remove {T}")
sys.exit(0 if failed == 0 else 1)
