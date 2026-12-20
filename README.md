# Codewalk for IntelliJ IDEA

Narrated, step-by-step walks through code, inside the IDE. A walk is a guided tour of a project: short spoken
phrases, each pointing at the lines it talks about, in chapters and topics, with diagrams. As it plays, the editor
opens and highlights the code being narrated, and a floating window shows the matching part of a diagram.

This repository (https://github.com/Will-Mld/idea-codewalk) is the plugin's source. The engine it ships
(`codewalk.py` and friends) is Codewalk itself, https://github.com/Will-Mld/arahet: the plugin and the command-line
player are the same Codewalk. It is included here as the git submodule `codewalk/`, pinned to the Codewalk version
this plugin ships (see Building).

## Install

IntelliJ IDEA 2026.2 or newer. **Settings › Plugins › ⚙ › Install Plugin from Disk…** and pick
`codewalk-<version>.zip` (or [install it from JetBrains Marketplace](https://plugins.jetbrains.com/plugin/37210-codewalk)).

Needed: Python 3.10 or newer (detected on first use; **⚙ › Python** if it is somewhere unusual).
Optional:
- an Azure Speech key for narration (the free F0 tier is enough). Without one, walks play as captions;
- the Codex CLI or Claude Code, signed in, for answers, changes to a walk (Discuss) and new walks.

New walks' diagrams are drawn with PlantUML, which comes with the plugin (MIT edition, run with the IDE's own Java; see
THIRD-PARTY-NOTICES.md). Graphviz is not needed; if it is installed, PlantUML uses it.

## Set up

After installing, open the **Codewalk** tool window (a notice points at it once). Its welcome card shows what is set
up and what is not, and offers three ways:

- **By hand**, with the **Setup Guide** (the same steps as below) and **Open Settings**.
- **Setup Script (PowerShell)…** (Windows): saved to `~/.config/codewalk/setup-codewalk.ps1` and opened for you to
  read; run it in a terminal.
- **Copy Setup Prompt…** (any system): a prompt for Codex or Claude Code; paste it into an agent session on this computer.

The script and the prompt find Python, the Codex CLI and Claude Code (and whether they are signed in), ask which one
answers questions, whether walks are narrated and which session Go deeper asks, and write
`~/.config/codewalk/codewalk-setup.json`. They install nothing (they print the install commands for what is missing)
and never ask for keys. **Import the Result…** lists every change before it applies it; settings the file leaves out
stay as they are. The Azure Speech key you paste yourself in **⚙ › Voice**.

By hand:
1. To play a walk nothing more is needed: Python is found by itself; without a voice key walks play as captions.
2. Voice: tick *Narrate*, paste the Azure Speech key and its region, **Apply**. The next Start asks your consent once.
3. Quick answers: **Detect Python, Claude and Codex**, then choose which one answers (signed in already). The first
   question asks your consent once.
4. Go deeper: *Go deeper session for this project*: Claude or Codex and the session id (a Claude Code session id, or a Codex
   session id or thread name); for a Claude session in WSL, its distribution, chosen from those installed.

The **?** in the tool window's title bar brings the welcome card back.

## First walk in one minute

Open the **Codewalk** tool window (View › Tool Windows › Codewalk), then the folder icon in its title bar:
**Open Sample Walk…**. It copies a small project, `codewalk-starter`, to a folder you choose and opens it. Pick
**codewalk: the design…**, press **Start**, then **Play**. It is a walk of Codewalk's own code; its second chapter is
a short tour of this panel and its settings. The code it narrates is a read-only copy in `sample-source/`.

The starter also explains how to get Apache Ignite and MarketStore with their walks, and how to write walks for
your own projects. It has an `AGENTS.md`: point a Codex or Claude Code session at it and say "set up Codewalk".
The session asks before every download. The same files are in Codewalk's [`starter/`](https://github.com/Will-Mld/arahet/tree/main/starter).

## Playing a walk

The panel lists the walks of the open project: `*.walk.json` files at the project root, in `walks/` and in
`walks/<name>/`. A walk's `project.root` is relative to the walk file, so a walk can narrate a subfolder of the
project, for example `walks/ignite-thin-client/` narrating `demo/ignite-2.17.0/`.

- **Start** runs the walk player (the bundled engine, with your Python) on a local port; **Play / Pause**, phrase,
  topic and chapter steps, the contents tree, speed and voice. The **Voice** tick box (or **M**) switches the voice off and
  on at any moment; without it the text shows and moves on by itself, and no text goes to Azure Speech.
- The **Script** text (the phrase being spoken) folds and unfolds with the arrow above it, and so does **Contents** with the Q&A; the walk goes on, and the setting is kept for all projects.
  An answer opens a folded Q&A until the walk goes on. **Chapters only** folds the contents to the chapter titles; the chapter that is playing stays open.
  A long walk name shows in full, with its version, as a tooltip on the walk list.
- If you ask for a change while an older version is open and the folder has a newer one, Codewalk asks first: switch to the newer version, change the older one anyway, or cancel.
- The editor follows the narration and highlights the lines, without taking focus while you type.
- **Diagram**: a floating, semi-transparent window with the current diagram. Click a box to open its code.
- **Ask**: type a question at any moment. A quick answer comes from the Codex CLI or Claude Code (one read-only
  turn, with the current phrase and its lines) and is read aloud. Asking opens the **Q&A** tab; Play goes back to the
  contents.
- **Go deeper**: sends the question to a longer-running session you chose for this project (the Go deeper session:
  a Codex app thread, a Claude Code session, or Claude Code in WSL). The button next to **Ask** sends a new question
  there at once, without a quick answer; the link under a question sends that one, also while its quick answer is on its way.
- **Discuss**: pause and say what should change in this walk ("add a phrase about the error case", "explain this more
  simply"). If no coding session is listening to the walk, the agent set for new walks (⚙ › Walk generation) makes the
  change: it reads the walk and the project with read-only tools, and Codewalk writes and checks the new version beside
  the old one, loads it, and you go on from the same place. Contents and the Q&A tab show what changed. It asks you before
  it creates any other file. Works for walks started from the panel. You can also type the request into **Ask** or
  **Go deeper**: if it asks for a change instead of an answer, it is passed on in the same way, with what Go deeper found
  out. **✋ Make this change** under an answer does it by hand.
- **Attach to a Running Player…** (lightning icon): connect to a player started outside the IDE
  (`python3 codewalk.py serve …` or `bootstrap.py run …`) by its port.

## Exchanging walks

**⇅** next to the walk list puts a walk into one file (`<name>-v<version>.codewalk.zip`) or adds a walk that someone sent you.

- **Export This Walk…** The file always holds the walk, its diagrams and the project's name and Git address. You choose
  what else goes in:
  - *Voice recordings*: listeners then need no Azure key. Codewalk takes the recordings you already have, and can record the
    missing phrases, or all of them again, with your key. Share recordings only if they were made with a paid Azure Speech key:
    Microsoft doesn't allow it for the free tier. If you listened with a free key, set your paid key and record all again. The file says that the voice is synthetic.
  - *The code files it shows*: for listeners who don't have the project. Include them only if you may share them. If the project
    has no public Git address and you leave them out, Codewalk asks first, because nobody else could import the walk.

  The dialog says how long recording will take (Azure Speech allows 18 phrases a minute), and the progress bar shows
  "Recording phrase 23 of 75, about 3 minutes left".

  Your questions and answers, your requests to agents, keys and other files never go in.
- **Import a Walk…** (also on the welcome card) checks the file, shows what will be added and where, and asks. The walk then
  stands in the list: press Start. If the project has the same code, the walk shows that code; if not, the code files that came with it.
  Nothing in the project is overwritten. If the project already has a walk of that name, Codewalk asks **Replace**, **Keep both**
  or **Cancel**. Replace moves the old walk, whole, to `walks/.replaced/` (never deleted) and says where it is. Import walks only from people you trust.

From a terminal: `python3 codewalk.py pack` and `python3 codewalk.py import`
([README of the engine](https://github.com/Will-Mld/arahet#exchange-walks)).

## Writing a new walk

**＋ New walk** in the panel: the Codex CLI or Claude Code writes a walk of the open project from Codewalk's built-in
prompt (purpose, audience, depth and plan are yours to fill in), or from your own prompts in `.codewalk/prompts/`.
It takes 10–40 minutes. The walk lands in `walks/<name>/` and is validated when it is done.

The same from a terminal, in the `arahet` checkout (the prompt is identical, a build check compares them):

```sh
python3 codewalk.py generate --project <dir> --request <request.md> [--with codex|claude] [--model M] [--effort E] [--name N]
python3 codewalk.py generate --project <dir> --request <request.md> --print-prompt     # look first, no model call
```

A request file has `Name:`, `Purpose:`, `Depth:` and a numbered `Plan:`. Examples: `starter/generate/`.

## Settings

**⚙** in the tool window title, or Settings › Tools › Codewalk.

| Section | What it sets |
|---|---|
| Runtime | Python; the port range for players |
| Voice | Narration on/off; Azure Speech key and region (kept in IDEA's password store) or a key file |
| Quick answers | Claude Code or Codex CLI, their paths, model and effort |
| Go deeper session | Per project: which session Go deeper uses (Codex app, Codex direct, Claude, Claude in WSL) |
| Walk generation | Which CLI writes new walks and makes the changes you ask for in Discuss, model and effort, your prompts folder |
| MCP | Allow control through IDEA's MCP server (off by default) |

**Import / Export** copies the setup to another machine; program paths that don't exist there are detected again.

## Agents and automated tests (MCP)

With IDEA's MCP server on (Settings › Tools › MCP Server), Codewalk adds tools to it:
`codewalk_status`, `codewalk_walks`, `codewalk_start`, `codewalk_stop`, `codewalk_attach`, `codewalk_command`,
`codewalk_ask`, `codewalk_go_deeper`, `codewalk_discuss`, `codewalk_click_part`, `codewalk_diagram`.

- Only `codewalk_status` and `codewalk_walks` answer until you tick **⚙ › Allow control through IDEA's MCP server**.
- A tool never opens a dialog and never grants a consent: anything that would send data somewhere new needs your
  click in the panel first (Ask there once, or Go deeper once).
- In IDEA's router-only mode, call them through `execute_tool`, for example
  `{"command": "codewalk_start --walk \"codewalk-design\""}`.

## Privacy

Nothing leaves your computer until you allow it, once per destination:
- narration sends phrase texts, and the answers it reads aloud, to Azure Speech under your key;
- questions, with the lines they point at, changes to a walk (your note, the walk and the files the agent reads) and new
  walks go to OpenAI or Anthropic through their CLI, under your own account.

No telemetry. Details: [PRIVACY.md](PRIVACY.md).

## Building

Gradle (IntelliJ Platform Gradle Plugin), run with JDK 25. IDEA 2026.2's own runtime works:
`JAVA_HOME=<IDEA>/jbr` (on macOS `<IntelliJ IDEA.app>/Contents/jbr/Contents/Home`).

```sh
git clone --recursive https://github.com/Will-Mld/idea-codewalk.git     # with Codewalk in codewalk/
cd idea-codewalk
# PlantUML's release jar (17.9 MB, not kept in git); the build checks it against third-party/plantuml/plantuml.sha256
curl -L -o third-party/plantuml/plantuml-mit-1.2026.9.jar \
  https://github.com/plantuml/plantuml/releases/download/v1.2026.9/plantuml-mit-1.2026.9.jar
./gradlew buildPlugin            # build/distributions/codewalk-<version>.zip
./gradlew coreChecks             # the checks only (they need the IDE download or -PlocalIde, and the jar)
./gradlew runIde                 # a sandbox IDEA with the plugin
```

On Windows (PowerShell or cmd), the same with `curl.exe` and `gradlew.bat`:

```bat
git clone --recursive https://github.com/Will-Mld/idea-codewalk.git
cd idea-codewalk
curl.exe -L -o third-party/plantuml/plantuml-mit-1.2026.9.jar https://github.com/plantuml/plantuml/releases/download/v1.2026.9/plantuml-mit-1.2026.9.jar
gradlew.bat buildPlugin
```

- By default Gradle downloads IntelliJ IDEA 2026.2 once (about 1 GB). `-PlocalIde=<IDEA folder>` builds against
  an installed one instead.
- Python (3.10+) prepares the engine and the starter kit: `-Ppython=<path>` if `python` (Windows) or `python3`
  isn't the right one.
- Codewalk's source comes from the `codewalk/` submodule (`git submodule update --init` if the clone was not
  recursive). `-PcodewalkRepo=<folder>` builds from another Codewalk checkout instead, e.g. one you are changing; a
  checkout of this repository placed as the `idea-plugin/` folder of an arahet checkout also works without it.
- The signed ZIP for JetBrains Marketplace is made from the build's ZIP with JetBrains' zip signer and your own
  certificate and key, which are never kept in the repository.

Every build:
- copies the engine from Codewalk's source (`tools/patch_engine.py`);
- assembles the starter kit (`tools/assemble_starter.py`);
- runs the IDE-free checks against what the ZIP ships. The sample walk must validate against its code, and no file
  in the kit may carry an email address.

`build.sh` is a quicker route without Gradle (WSL, javac from IDEA's runtime). It needs a `build.local.sh` with
this machine's paths (copy `build.local.sh.example`) and gives the same ZIP layout:

```
codewalk/lib/codewalk.jar
codewalk/engine/            codewalk.py, walk_schema.py, walk_generator.py, consent.py, page.html, prompts/, examples/
codewalk/starter/codewalk-starter/
codewalk/plantuml/          plantuml-mit-1.2026.9.jar, NOTICE.txt, license texts
codewalk/LICENSE.md  PRIVACY.md  THIRD-PARTY-NOTICES.md
```

`build.sh` takes Codewalk's source from `CODEWALK_REPO`, else the `codewalk/` submodule, else the folder one up.


## Contact

William Molodchenko, molodchw@gmail.com. Bug reports and questions about the plugin are also welcome as
GitHub issues: https://github.com/Will-Mld/idea-codewalk/issues

## License

Free to use for any purpose, commercial included. The source is available under the same terms as Codewalk
(PolyForm Strict 1.0.0 with an additional permission, noncommercial). See [LICENSE.md](LICENSE.md).

The free use in section 1 of LICENSE.md covers the plugin as the licensor distributes it (JetBrains Marketplace or
this repository's releases). A plugin you build yourself from this source falls under the code license instead
(Appendix A of LICENSE.md): noncommercial use only.

Copyright 2026 William Molodchenko (molodchw@gmail.com)
