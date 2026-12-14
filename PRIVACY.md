# Codewalk plugin: Privacy notice

Version 0.2.3. Developer: William Molodchenko.

**Summary:** the developer collects nothing. The plugin has no telemetry, no analytics and no account. Data leaves your
computer only for the services you set up and allow, under your own accounts.

## What is sent, when, and where

| Feature | Sent | To | When |
|---|---|---|---|
| Narration | The text of each phrase you play and the chosen voice; when answers are on, the text of each answer too (it is read aloud) | Microsoft Azure Speech, in the region you set, with your key (from the password store or a key file you named) | Only when a key is set, you chose "Allow Narration" and Voice is on. A phrase that came with a recording (an imported walk) is not sent, unless you pick another voice for it. Exporting a walk sends phrase texts only if you choose to record them there |
| Voice questions | A recorded spoken question | Microsoft Azure Speech (speech to text), with your key | Only if you open the player's local page in a web browser yourself and record a question; uses the narration consent. Inside the IDE the microphone is always refused. |
| Quick answers | Your question, the narrated phrase, the code lines it points at with up to 5 lines around them (at most about 120 lines); the CLI may read project files to answer, with read-only tools | OpenAI (Codex CLI) or Anthropic (Claude Code), signed in with your account | When a question arrives (typed in the panel, or asked on the player page) and quick answers are allowed for that provider |
| Go deeper | Your question, the narrated phrase, the code lines it points at with up to 5 lines around them; the session may read project files, read-only | Your chosen session at OpenAI or Anthropic, through their CLI | Only when you press Go deeper, after you allowed it for that provider |
| Changing a walk (Discuss, or a request for a change in Ask or Go deeper) | Your request and, if Ask or Go deeper answered it, that answer; the narrated phrase and the place you stopped at; the walk and the project files the CLI reads, with read-only tools | OpenAI (Codex CLI) or Anthropic (Claude Code), with your account | Only when you ask for a change, after you allowed it for that provider; not when a coding session listens to the walk (the note then stays with the local player, where that session reads it) |
| New walk | Project files the CLI reads while writing the walk | OpenAI (Codex CLI) or Anthropic (Claude Code), with your account | Only when you start a new walk and tick the consent box |

Each of these asks once per service and provider. Your answer is kept in the IDE's settings and is never part of a
settings export or import. "Reset to defaults" in Settings > Tools > Codewalk asks again.

Nothing is sent while you are not using these features. The plugin does not contact the developer or JetBrains.

**Attach to a running player** (⚡ in the panel) joins a player you started yourself outside the IDE. Such a player uses
its own settings and consent file, not the plugin's: if you allowed narration there, it narrates through Azure without
the plugin's dialog.

**Agents through IDEA's MCP server.** If you turn on IDEA's MCP server, programs connected to it (for example an AI
agent) can read the panel's status and its list of walks: the walk, phrase and caption shown, your questions and
their answers. Only if you also tick **Allow control through IDEA's MCP server** in Settings > Tools > Codewalk (off by
default) can they start and steer walks and ask questions or Go deeper; those questions are then sent as in the table
above. A tool never opens a consent dialog and never grants a consent: a feature that sends data needs your own
consent in the panel first.

## What stays on your computer

- **Settings:** in the IDE's configuration (`codewalk.xml`; not synced between machines). The Azure key is kept in the
  IDE's password store, or in a key file you name, and the player receives it only through its own process
  environment. A settings export contains the key only if you choose "With key".
- **Player data:** in the IDE's system folder under `arahet-codewalk/`. Run folders (logs, the questions and answers of
  that run) are pruned to the newest 20. The narration audio cache (audio plus the narrated text, answers included)
  and playback positions are kept until you delete them.
- **An exported walk** is a file on your disk; Codewalk doesn't send it anywhere. It holds the walk's text, its diagrams, the
  project's name, Git address and commit, and, if you tick them, the voice recordings and the code files the walk shows.
  It doesn't hold your questions and answers, your requests to agents, keys or other files.
- **New walk logs:** the prompt sent and the agent's output, under `arahet-codewalk/generate/`, kept until you delete
  them.
- **Walks:** in your project's `walks/` folder. A changed walk is a new version beside the old one, with a line in
  `changelog.jsonl` that holds your note.

## Your choices

Leave the Azure key empty, or untick Voice, to play walks as captions; choose "none" for answers, and don't use New walk or ask for a change in Discuss: then nothing
leaves your computer. Delete the folders above to remove local data.

## Contact

Questions: open an issue at https://github.com/Will-Mld/idea-codewalk/issues.
