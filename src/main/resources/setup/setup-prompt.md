Set up the Codewalk plugin for IntelliJ IDEA on this computer. Act as a setup wizard: find what is installed, ask me a
few questions, and write one settings file that I then import in IDEA.

Rules
- Do not install, update or remove anything, and do not change any setting or file except the one file below. If
  something is missing, tell me the command that would install it and go on.
- Never read, print, copy or send keys, tokens or credential files. Do not ask me for my Azure Speech key: I paste it
  into IDEA myself.
- Do not call any AI model for the checks. Use read-only commands only.
- Show me the file's content and ask before writing it.

Steps
1. Python 3.10 or newer. Find its full path and check the version with `<python> -c "import sys; print(sys.version)"`.
   Windows: python.exe on PATH (never the Microsoft Store alias under ...\WindowsApps\), the `py -3` launcher
   (`py -3 -c "import sys; print(sys.executable)"`), %LOCALAPPDATA%\Programs\Python\Python3*\python.exe.
   macOS: /opt/homebrew/bin/python3, /usr/local/bin/python3, python3 on PATH (/usr/bin/python3 may be a stub).
   Linux: python3 on PATH.
2. The Codex CLI and Claude Code: their full paths, and whether each is signed in, without a model call.
   Windows: codex.exe or codex.cmd on PATH, %LOCALAPPDATA%\Programs\OpenAI\Codex\bin\codex.exe,
   %APPDATA%\npm\codex.cmd; claude.exe or claude.cmd on PATH, %USERPROFILE%\.local\bin\claude.exe,
   %APPDATA%\npm\claude.cmd. On Windows use the .exe or .cmd file, never an extensionless npm shim.
   macOS and Linux: codex and claude on PATH, ~/.local/bin/claude, ~/.npm-global/bin, ~/.volta/bin.
   Signed in: `codex login status` (exit code 0 = signed in); `claude auth status` (read only its "loggedIn" field
   and do not show me the rest).
3. Ask me, one question at a time:
   a. Which one answers quick questions (Ask in the Codewalk panel): codex, claude or none. Suggest one that is
      installed and signed in.
   b. Whether walks are narrated with Azure Speech (yes or no). If yes, the Azure region of my Speech resource
      (lower-case letters and digits, default westus2). Remind me that I paste the key myself later.
   c. Whether to set a Go deeper session (the session "Go deeper" asks): none; a Claude Code session id (a UUID; the file names under
      ~/.claude/projects/<project>/ are session ids); or a Codex session id or the thread name the Codex app shows.
      On Windows, for a Claude session that lives in WSL, ask for the distro and check it against `wsl -l -q`
      (its output is UTF-16: remove the NUL characters); use the name exactly as listed.
4. Write {{SETTINGS_FILE}} as UTF-8 without a BOM, creating the folder if needed. Leave out any field you could not
   find instead of guessing it:
   {
     "format": "arahet-codewalk-settings-v1",
     "madeBy": "setup prompt",
     "note": "Made by the Codewalk setup prompt. No Azure key in this file.",
     "app": {
       "quickProvider": "codex | claude | none",
       "azureEnabled": true or false,
       "azureRegion": "only if narrated",
       "python": "full path",
       "codexExe": "full path",
       "claudeExe": "full path"
     },
     "project": {
       "t2Provider": "none | claude | codex",
       "t2Session": "only if not none",
       "t2Wsl": "only for a Claude session in WSL"
     }
   }
   Never put a key, a token or a consent into this file.
5. Finish with a short summary: what was found, what is missing (with the install commands, for example
   `winget install Python.Python.3.13`, `npm install -g @openai/codex` then `codex login`,
   `npm install -g @anthropic-ai/claude-code` then run `claude` once), and what I do next in IDEA:
   - open the Codewalk panel and press "Import the Result..." (or Settings > Tools > Codewalk > Import...). Import
     lists every change before applying it; settings the file leaves out stay as they are; the Go deeper session is set for
     the project where I press Import;
   - if I chose narration: paste the Azure Speech key in Settings > Tools > Codewalk > Voice, then Apply.
