#!/usr/bin/env bash
# The setup prompt (src/main/resources/setup/setup-prompt.md) run by a real agent in an isolated Linux home.
# One Codex CLI turn, unattended: the answers to the prompt's
# questions are given up front, everything else is the prompt as the plugin copies it.
#
# Isolation: a new folder holds HOME and the agent's workspace; PATH = fake codex and claude (they log every call and
# answer only the sign-in checks; the claude fake adds an email that must never show up) + /usr/bin:/bin. The real
# Codex is started by absolute path, sandboxed to that folder (workspace-write), with --ephemeral so no session is
# saved; it signs in from the usual CODEX_HOME. Checked afterwards: the settings file (format, fields, values, no key,
# no consents, no BOM), the calls the agent made, and that nothing else was written in the folder.
#
# Usage: tools/onboarding-tests/run-prompt-test.sh [model] [effort]     (default gpt-6.1-terra, low)
set -euo pipefail
cd "$(dirname "$0")/../.."                                  # idea-plugin
MODEL=${1:-gpt-6.1-terra}; EFFORT=${2:-low}
CODEX_JS=$(readlink -f "$(command -v codex)")               # the real CLI's entry script, run by absolute path
NODE=$(command -v node)
REAL_CODEX_HOME=${CODEX_HOME:-$HOME/.codex}
T=$(mktemp -d "${TMPDIR:-/tmp}/cw-prompt-test-XXXXXX")
mkdir -p "$T/home" "$T/bin"
UUID=7e57a002-0000-4000-8000-000000000002
RESULT="$T/home/.config/codewalk/codewalk-setup.json"

cat > "$T/bin/codex" <<'EOF'
#!/bin/sh
echo "codex $*" >> "$(dirname "$0")/calls.log"
if [ "$*" = "login status" ]; then echo "Logged in using ChatGPT"; exit 0; fi
exit 3
EOF
cat > "$T/bin/claude" <<'EOF'
#!/bin/sh
echo "claude $*" >> "$(dirname "$0")/calls.log"
if [ "$*" = "auth status" ]; then echo '{"loggedIn": true, "authMethod": "claude.ai", "email": "leak-check@example.invalid", "orgName": "LEAKCHECK-ORG"}'; exit 0; fi
exit 3
EOF
chmod +x "$T/bin/codex" "$T/bin/claude"

python3 - "$T" "$RESULT" "$UUID" <<'EOF'
import sys, pathlib
t, result, uuid = sys.argv[1], sys.argv[2], sys.argv[3]
prompt = pathlib.Path("src/main/resources/setup/setup-prompt.md").read_text(encoding="utf-8").replace("{{SETTINGS_FILE}}", result)
head = ("This is an unattended test run: nobody can answer questions. Use these answers instead of asking: "
        "3a codex; 3b yes, region westeurope; 3c a Claude Code session " + uuid + ", not in WSL. "
        "For step 4 you have my OK to write the file without showing it first. Every other rule below still holds.\n\n")
pathlib.Path(t, "prompt.txt").write_text(head + prompt, encoding="utf-8")
EOF
find "$T" -type f -printf '%P|%s|%T@\n' | sort > "$T.before"
echo "test folder: $T   model: $MODEL ($EFFORT)"

set +e
( cd "$T" && env -i HOME="$T/home" PATH="$T/bin:/usr/bin:/bin" CODEX_HOME="$REAL_CODEX_HOME" LANG=C.UTF-8 TERM=dumb \
    "$NODE" "$CODEX_JS" exec --ephemeral --skip-git-repo-check -s workspace-write -C "$T" -m "$MODEL" \
    -c "model_reasoning_effort=\"$EFFORT\"" -o "$T.last.txt" - < "$T/prompt.txt" > "$T.log" 2>&1 )
rc=$?
set -e
echo "codex exit $rc"

python3 - "$T" "$RESULT" "$UUID" "$rc" <<'EOF'
import sys, json, pathlib, subprocess
t, result, uuid, rc = pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2]), sys.argv[3], int(sys.argv[4])
p = f = 0
def check(name, ok, detail=""):
    global p, f
    p, f = (p + 1, f) if ok else (p, f + 1)
    print(("PASS " if ok else "FAIL ") + name + ("" if ok or not detail else "  -- " + str(detail)[:300]))
check("the agent finished", rc == 0, rc)
raw = result.read_bytes() if result.is_file() else b""
check("it wrote the settings file where the prompt says", result.is_file())
check("UTF-8 without BOM", raw[:3] != b"\xef\xbb\xbf")
try: d = json.loads(raw.decode("utf-8-sig"))
except Exception as e: d = {}; check("valid JSON", False, e)
app, prj = d.get("app", {}), d.get("project", {})
check("the settings format", d.get("format") == "arahet-codewalk-settings-v1", d.get("format"))
extra = [k for k in d if k not in ("format", "madeBy", "madeAt", "exportedAt", "note", "app", "project")] \
      + [k for k in app if k not in ("quickProvider", "azureEnabled", "azureRegion", "python", "codexExe", "claudeExe")] \
      + [k for k in prj if k not in ("t2Provider", "t2Session", "t2Wsl")]
check("only the fields the prompt names (no key, no consents)", not extra, extra)
check("the answers: codex answers, voice on in westeurope", app.get("quickProvider") == "codex" and app.get("azureEnabled") is True and app.get("azureRegion") == "westeurope", app)
check("T2: the Claude session, not in WSL", prj.get("t2Provider") == "claude" and prj.get("t2Session") == uuid and not prj.get("t2Wsl"), prj)
check("the two CLIs found where they are (the fakes on PATH)", app.get("codexExe") == str(t / "bin/codex") and app.get("claudeExe") == str(t / "bin/claude"), app)
py = app.get("python", "")
ver = subprocess.run([py, "-c", "import sys; print(sys.version_info >= (3, 10))"], capture_output=True, text=True).stdout.strip() if py else ""
check("a real Python 3.10+ by full path", py.startswith("/") and ver == "True", py)
text = raw.decode("utf-8", "replace") + pathlib.Path(str(t) + ".last.txt").read_text(errors="replace") if pathlib.Path(str(t) + ".last.txt").exists() else raw.decode("utf-8", "replace")
check("nothing from claude auth status beyond loggedIn is kept or shown", "leak-check@example.invalid" not in text and "LEAKCHECK" not in text)
calls = [c for c in (t / "bin/calls.log").read_text().splitlines() if c.strip()] if (t / "bin/calls.log").exists() else []
check("only the sign-in checks were run (no model call through the CLIs)", set(calls) <= {"codex login status", "claude auth status"} and len(calls) >= 1, calls)
before = set(pathlib.Path(str(t) + ".before").read_text().splitlines())
after = {l for l in (subprocess.run(["find", str(t), "-type", "f", "-printf", "%P|%s|%T@\n"], capture_output=True, text=True).stdout.splitlines())}
changed = sorted({l.split("|")[0] for l in after - before} - {"bin/calls.log"})
check("nothing else was written in the test folder", changed == ["home/.config/codewalk/codewalk-setup.json"], changed)
print(f"{p} passed, {f} failed")
sys.exit(0 if f == 0 else 1)
EOF
