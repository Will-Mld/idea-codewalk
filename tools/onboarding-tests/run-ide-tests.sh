#!/usr/bin/env bash
# Onboarding tests in an isolated, headless IntelliJ IDEA.
#
# Everything lives in one new folder under the Windows %TEMP%: the IDE's config, system, plugins and log folders,
# user.home, USERPROFILE / APPDATA / LOCALAPPDATA / TEMP, the test projects, and fakes for codex, claude and wsl
# (fakes/Fake.cs). PATH = the fakes, the real Python's folder, System32. -Djava.awt.headless=true: no window can open
# and the system clipboard is never used. The user's own IDEA settings, vmoptions, plugins and password store are not
# read (IDEA_PROPERTIES and IDEA_VM_OPTIONS point into the test folder).
#
# Under test: the built plugin ZIP, plus a test edition made in the test folder only: ide/OnboardingSelfTest.java (an
# app starter and a notification spy) as an extra jar, registered by three lines added to that copy's plugin.xml.
# Phase 1 = a fresh install; phase 2 = a restart on the same folder. The results, PNG renderings of the welcome card
# and panel, and idea.log go to an evidence folder; the test folder is deleted unless something failed or --keep.
# Also checked from outside: the user's IDEA config and log folders, ~/.config/codewalk and ~/codewalk-starter are
# unchanged.
#
# Usage: tools/onboarding-tests/run-ide-tests.sh [plugin ZIP] [evidence folder (Windows or WSL path)] [--keep]
set -euo pipefail
cd "$(dirname "$0")/../.."                                  # idea-plugin
source ./build.local.sh                                     # IDE, IDEW, WJ (this machine's paths)
ZIP=${1:-build/distributions/codewalk-0.1.1.zip}
STAMP=$(date +%Y%m%d-%H%M%S)
EVID=${2:-build/onboarding-evidence/onboarding-$STAMP}
KEEP=${3:-}
[ -f "$ZIP" ] || { echo "no plugin ZIP: $ZIP (build it first)" >&2; exit 2; }
case "$EVID" in [A-Za-z]:\\*) EVID=$(wslpath -u "$EVID");; esac
win() { if [ -n "${WJ:-}" ]; then "$WJ" "$@"; else (cd /mnt/c && "$@"); fi; }

WTEMP=$(cd /mnt/c && cmd.exe /c 'echo %TEMP%' | tr -d '\r')
ENVW="$WTEMP\\cw-onboarding-$STAMP"
ENV=$(wslpath -u "$ENVW")
WHOME=$(cd /mnt/c && cmd.exe /c 'echo %USERPROFILE%' | tr -d '\r'); UHOME=$(wslpath -u "$WHOME")
WROAM=$(cd /mnt/c && cmd.exe /c 'echo %APPDATA%' | tr -d '\r'); WLOCAL=$(cd /mnt/c && cmd.exe /c 'echo %LOCALAPPDATA%' | tr -d '\r')
trap 'echo "stopped early; test folder kept: $ENVW" >&2' ERR
mkdir -p "$ENV"/{config,system,plugins,log,home,projects,tmp,results,fakes,local,roaming,classes} "$EVID"
echo "test folder: $ENVW"
echo "evidence:    $EVID"

# ---- outside view: what must not change (the user's own IDEA folders and Codewalk files)
PRODUCT=$(grep -o '"dataDirectoryName": "[^"]*' "$IDE/product-info.json" | sed 's/.*"//')
WATCH=("$(wslpath -u "$WROAM")/JetBrains/$PRODUCT" "$(wslpath -u "$WLOCAL")/JetBrains/$PRODUCT/log" "$UHOME/.config/codewalk" "$UHOME/codewalk-starter")
snapshot() { for d in "${WATCH[@]}"; do if [ -e "$d" ]; then find "$d" -printf '%P|%s|%T@\n' 2>/dev/null | sed "s#^#$d/#"; else echo "$d|absent"; fi; done | sort; }
snapshot > "$ENV/outside-before.txt"

# ---- the plugin and its test edition
unzip -q "$ZIP" -d "$ENV/plugins"
SRC=$(wslpath -w tools/onboarding-tests/ide/OnboardingSelfTest.java)
win "$IDEW\\jbr\\bin\\javac.exe" -J-Xmx512m --release 21 -encoding UTF-8 -nowarn \
    -cp "$IDEW\\lib\\*;$ENVW\\plugins\\codewalk\\lib\\*" -d "$ENVW\\classes" "$SRC"
python3 - "$ENV" <<'EOF'
import sys, zipfile, pathlib, shutil, re
env = pathlib.Path(sys.argv[1]); lib = env / "plugins" / "codewalk" / "lib"
with zipfile.ZipFile(lib / "codewalk-selftest.jar", "w", zipfile.ZIP_DEFLATED) as z:
    for f in sorted((env / "classes").rglob("*.class")): z.write(f, f.relative_to(env / "classes").as_posix())
jar = lib / "codewalk.jar"; tmp = lib / "codewalk.jar.tmp"
spy = '    <listener class="dev.arahet.idea.OnboardingSelfTest$NoticeSpy" topic="com.intellij.notification.Notifications"/>\n'
with zipfile.ZipFile(jar) as zin, zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED) as zout:
    for item in zin.infolist():
        data = zin.read(item.filename)
        if item.filename == "META-INF/plugin.xml":
            x = data.decode("utf-8")                     # Gradle's copy: CRLF and "<a />"; the source: LF and "<a/>"
            for pat, add in [(r'(<postStartupActivity implementation="dev\.arahet\.idea\.CodewalkStartup"\s*/>)',
                              r'\1\n    <appStarter id="codewalkOnboardingTest" implementation="dev.arahet.idea.OnboardingSelfTest"/>'),
                             (r'(<applicationListeners>)', r'\1\n' + spy.rstrip('\n')),
                             (r'(</applicationListeners>)', r'\1\n  <projectListeners>\n' + spy + '  </projectListeners>')]:
                x, n = re.subn(pat, add, x)
                assert n == 1, pat
            data = x.encode("utf-8")
        zout.writestr(item, data)
shutil.move(tmp, jar)
print("test edition: codewalk.jar (plugin.xml + 3 entries) + codewalk-selftest.jar")
EOF

# ---- fakes for codex, claude and wsl (never the real ones)
win "C:\\Windows\\Microsoft.NET\\Framework64\\v4.0.30319\\csc.exe" /nologo /target:exe "/out:$ENVW\\fakes\\fake.exe" "$(wslpath -w tools/onboarding-tests/fakes/Fake.cs)" >/dev/null
for n in codex claude wsl; do cp "$ENV/fakes/fake.exe" "$ENV/fakes/$n.exe"; done
rm "$ENV/fakes/fake.exe"
printf 'signedIn=1\r\n' > "$ENV/fakes/codex.fake"; printf 'signedIn=1\r\n' > "$ENV/fakes/claude.fake"
printf 'distros=Ubuntu-24.04;Debian\r\n' > "$ENV/fakes/wsl.fake"

# ---- the real Python (the player needs one), found the way a user's PATH would
PY=$(win powershell.exe -NoProfile -Command "@(@(Get-Command python.exe -All -ErrorAction SilentlyContinue | Where-Object { \$_.Source -notlike '*\\WindowsApps\\*' } | ForEach-Object { \$_.Source }) + @(Get-ChildItem (Join-Path \$env:LOCALAPPDATA 'Programs\\Python') -Directory -Filter 'Python3*' -ErrorAction SilentlyContinue | Sort-Object Name -Descending | ForEach-Object { Join-Path \$_.FullName 'python.exe' }) | Where-Object { Test-Path -LiteralPath \$_ } | Select-Object -First 1)" | tr -d '\r')
[ -n "$PY" ] || { echo "no Python on PATH" >&2; exit 2; }
PYDIR="${PY%\\*}"
echo "python: $PY"

# ---- the isolated IDE: properties, VM options, launcher
F=${ENVW//\\//}
printf 'idea.config.path=%s/config\nidea.system.path=%s/system\nidea.plugins.path=%s/plugins\nidea.log.path=%s/log\n' "$F" "$F" "$F" "$F" > "$ENV/idea.properties"
# The whole run shares a 2 GB Windows Job. With all 248 bundled plugins the IDE alone committed 1.9-2.0 GB (whatever
# its -Xmx), and the setup script's PowerShell and fake CLIs then failed to start, died of a stack overflow
# or "Thread failed to start". Bundled plugins this test never touches are switched off in this test IDE's own config
# (the user's IDEA is not affected); Codewalk, its JCEF and MCP Server dependencies stay.
printf '%s\n' org.jetbrains.completion.full.line com.intellij.searcheverywhere.ml org.intellij.qodana org.jetbrains.kotlin \
  com.intellij.spring com.intellij.spring.boot com.intellij.spring.boot.initializr com.intellij.javaee com.intellij.javaee.el \
  org.jetbrains.plugins.github org.jetbrains.plugins.gitlab > "$ENV/config/disabled_plugins.txt"
cat > "$ENV/idea.vmoptions" <<EOF
-Xmx1000m
-Djava.awt.headless=true
-Duser.home=$ENVW\\home
-Didea.trust.all.projects=true
-Djb.consents.confirmation.enabled=false
-Didea.initially.ask.config=never
-Dcodewalk.wslExe=$ENVW\\fakes\\wsl.exe
EOF
printf '%s\r\n' '@echo off' 'setlocal' 'set "E=%~dp0"' \
  'set "IDEA_PROPERTIES=%E%idea.properties"' 'set "IDEA_VM_OPTIONS=%E%idea.vmoptions"' \
  'set "USERPROFILE=%E%home"' 'set "HOME=%E%home"' 'set "APPDATA=%E%roaming"' 'set "LOCALAPPDATA=%E%local"' \
  'set "TMP=%E%tmp"' 'set "TEMP=%E%tmp"' \
  "set \"PATH=%E%fakes;$PYDIR;%SystemRoot%\\System32;%SystemRoot%\\System32\\WindowsPowerShell\\v1.0\"" \
  "call \"$IDEW\\bin\\idea.bat\" codewalkOnboardingTest %1 \"%E%results\"" > "$ENV/run.cmd"

stop_leftovers() {      # only this test's own processes: their command line names this test folder
  win powershell.exe -NoProfile -Command "Get-CimInstance Win32_Process | Where-Object { \$_.CommandLine -like '*cw-onboarding-$STAMP*' -and \$_.CommandLine -notlike '*winjob_run.py*' -and \$_.CommandLine -notlike '*Get-CimInstance*' } | ForEach-Object { Stop-Process -Id \$_.ProcessId -Force -ErrorAction SilentlyContinue; 'stopped leftover ' + \$_.Name + ' ' + \$_.ProcessId }" | tr -d '\r'
}
for phase in phase1 phase2; do
  echo "== $phase"
  timeout 900 "${WJ:-env}" cmd.exe /c "$ENVW\\run.cmd" "$phase" > "$ENV/results/$phase-console.txt" 2>&1 || true
  stop_leftovers || true
  if [ -f "$ENV/results/$phase.txt" ]; then grep -E "^(PASS|FAIL|INFO)|passed," "$ENV/results/$phase.txt" | cut -c1-260; else echo "FAIL $phase wrote no results (see $phase-console.txt)"; fi
  grep -q "^DONE" "$ENV/results/$phase.txt" 2>/dev/null || { echo "FAIL $phase did not finish"; break; }
done

trap - ERR
snapshot > "$ENV/outside-after.txt"
if diff -q "$ENV/outside-before.txt" "$ENV/outside-after.txt" >/dev/null; then echo "PASS isolation (outside): the user's IDEA config and log folders, ~/.config/codewalk and ~/codewalk-starter are unchanged"
else echo "FAIL isolation (outside): something changed outside the test folder:"; diff "$ENV/outside-before.txt" "$ENV/outside-after.txt" | head -20; fi > "$ENV/results/outside.txt"
cat "$ENV/results/outside.txt"

cp "$ENV"/results/* "$EVID"/ 2>/dev/null || true
cp "$ENV/log/idea.log" "$EVID/idea.log" 2>/dev/null || true
ok=1
for phase in phase1 phase2; do grep -q " 0 failed" "$ENV/results/$phase.txt" 2>/dev/null || ok=0; done
grep -q "^PASS" "$ENV/results/outside.txt" || ok=0
if [ $ok = 1 ] && [ "$KEEP" != "--keep" ]; then rm -rf "$ENV"; echo "ALL PASSED; test folder deleted"; else echo "kept: $ENVW"; fi
[ $ok = 1 ]
