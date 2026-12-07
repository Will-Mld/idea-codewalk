#!/usr/bin/env bash
# Builds the plugin without Gradle or downloads (the quick local route; Gradle is the repository's build).
# Takes the engine, its prompts and the sample walk from Codewalk's source (the codewalk/ submodule, or ../), assembles the starter kit
# (tools/assemble_starter.py) and runs the IDE-free core checks against what the ZIP ships.
# This machine's paths come from build.local.sh (not in the repository): JDK, IDE, IDEW, STAGEW, optional WJ and DIST.
# IDEA 2026.2's classes are Java 25 (class version 69), so the plugin is compiled by the JDK 25 inside IDEA's own
# runtime (jbr\bin\javac.exe), on the Windows side, inside the 2 CPU / 2 GB Windows Job (wj.sh). Output classes
# target Java 21 (--release 21). The IDE-free core checks run on the WSL JDK 21 against the engine the ZIP ships.
#
# Usage: ./build.sh <spike-number>          → dist/codewalk-idea-spike-<n>.zip, version 0.0.1-spike<n>
#        ./build.sh release <version>       → dist/codewalk-<version>.zip, version <version> (semantic versioning)
set -euo pipefail
cd "$(dirname "$0")"
HERE="$PWD"
[ -f build.local.sh ] && . ./build.local.sh
# Codewalk itself (github.com/Will-Mld/arahet): CODEWALK_REPO, else the git submodule codewalk/, else the folder one up
if [ -n "${CODEWALK_REPO:-}" ]; then REPO="$(cd "$CODEWALK_REPO" && pwd)"
elif [ -f codewalk/codewalk.py ]; then REPO="$HERE/codewalk"
elif [ -f ../codewalk.py ]; then REPO="$(cd .. && pwd)"
else echo "Codewalk's source is missing: git submodule update --init (or CODEWALK_REPO=<arahet folder>)" >&2; exit 2; fi
if [ "${1:-}" = "release" ]; then
  VERSION="${2:?usage: ./build.sh release <version>}"; NAME="codewalk-$VERSION"
  [[ "$VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "release version must be MAJOR.MINOR.PATCH" >&2; exit 2; }
else
  N="${1:-01}"; VERSION="0.0.1-spike$N"; NAME="codewalk-idea-spike-$N"
fi
JDK="${JDK:?set JDK (a JDK 21 for the core checks) in build.local.sh}"
IDE="${IDE:?set IDE (IDEA 2026.2 install folder, WSL path) in build.local.sh}"
IDEW="${IDEW:?set IDEW (the same folder, Windows path) in build.local.sh}"
STAGEW="${STAGEW:?set STAGEW (a Windows temp folder for compiling) in build.local.sh}"
WJ="${WJ:-}"                                             # optional: runs Windows commands in a CPU/memory-capped job
STAGE="$(wslpath -u "$STAGEW")"
case "$(basename "$STAGE")" in                          # it is deleted at every build: never a shared folder
  *codewalk*) ;;
  *) echo "STAGEW must be a folder for this build only, with 'codewalk' in its name (it is deleted at each build): $STAGEW" >&2; exit 2;;
esac
B=build/sh                                               # build.sh's own folder; Gradle owns the rest of build/
DIST="${DIST:-$HERE/$B/dist}"
DOCS="$HERE"                                             # LICENSE.md, PRIVACY.md, THIRD-PARTY-NOTICES.md
ENGINE_SRC="$REPO"                                       # the engine: the repository root
FX="$REPO"                                               # the core checks play the repository's own sample walk
IDEB=$(grep -o '"buildNumber": "[0-9]*' "$IDE/product-info.json" 2>/dev/null | grep -o '[0-9]*$' || true)     # the plugin's sinceBuild is 262
[ -n "$IDEB" ] && [ "$IDEB" -ge 262 ] || { echo "expected IDEA build 262 or newer in $IDE (found ${IDEB:-none})" >&2; exit 2; }
[ -x "$IDE/jbr/bin/javac.exe" ] || { echo "no javac.exe in IDEA's runtime" >&2; exit 2; }
GSON="$IDE/lib/intellij.libraries.gson.jar"
PKG=$B/pkg/codewalk

chmod -R u+w "$B" 2>/dev/null || true
rm -rf "$B" "$STAGE" && mkdir -p $B/test-classes "$PKG/lib" "$DIST" "$STAGE/classes"

echo "== engine (trimmed copy of $ENGINE_SRC)"
python3 -I tools/patch_engine.py "$ENGINE_SRC" "$PKG/engine"
mkdir -p "$PKG/engine/prompts" "$PKG/engine/examples"
cp "$REPO"/prompts/*.md "$PKG/engine/prompts/"                     # the walk-writing prompts
cp "$REPO"/walks/codewalk-design/codewalk-design.walk.json "$PKG/engine/examples/"
chmod -R u+w "$PKG/engine"

echo "== starter kit (docs + sample walk; the walk must validate, no email addresses)"
python3 -I tools/assemble_starter.py --repo "$REPO" --out "$PKG/starter" --force --writable

echo "== PlantUML (the release jar from third-party/plantuml, unchanged; SHA-256 pinned in plantuml.sha256)"
( cd third-party/plantuml && sha256sum -c --quiet plantuml.sha256 ) || {
  echo "third-party/plantuml needs PlantUML's release jar: https://github.com/plantuml/plantuml/releases/tag/v1.2026.9" >&2; exit 2; }
mkdir -p "$PKG/plantuml"
cp third-party/plantuml/plantuml-mit-*.jar third-party/plantuml/NOTICE.txt third-party/plantuml/*-*.txt "$PKG/plantuml/"

cp -r src "$STAGE/src"
# javac @argfiles treat backslashes as escapes: list the sources with forward slashes (valid on Windows).
STAGEF="${STAGEW//\\//}"
( cd "$STAGE" && find src/main/java -name '*.java' | sed "s#^#\"$STAGEF/#; s#\$#\"#" > sources.txt )   # quoted: STAGEW may contain spaces

echo "== compile plugin (IDEA's JDK 25, Windows Job 2 CPU / 2 GB)"
MCPDIR=mcpserver-plugin; [ -d "$IDE/plugins/$MCPDIR/lib" ] || MCPDIR=mcpserver     # 2026.3 renamed the bundled MCP Server folder
javac_win() { if [ -n "$WJ" ]; then "$WJ" "$IDEW\\jbr\\bin\\javac.exe" "$@"; else "$IDE/jbr/bin/javac.exe" "$@"; fi; }
javac_win -J-Xmx768m --release 21 -Xlint:deprecation,removal -encoding UTF-8 \
  -cp "$IDEW\\lib\\*;$IDEW\\plugins\\jcef-plugin\\lib\\*;$IDEW\\plugins\\jcef-plugin\\lib\\modules\\*;$IDEW\\plugins\\$MCPDIR\\lib\\*" \
  -d "$STAGEW\\classes" -sourcepath "$STAGEW\\src\\main\\java" "@$STAGEW\\sources.txt"
cp -r "$STAGE/classes" $B/classes
cp -r src/main/resources/. $B/classes/
sed -i "s#<version>[^<]*</version>#<version>$VERSION</version>#" $B/classes/META-INF/plugin.xml

echo "== core checks (IDE-free, WSL JDK 21, the shipped engine)"
"$JDK/bin/javac" -J-Xmx512m --release 21 -encoding UTF-8 -cp "$GSON" -d $B/test-classes \
  $(find src/main/java/dev/arahet/idea/core -name '*.java') $(find src/test/java -name '*.java')
"$JDK/bin/java" -Xmx256m -Dcodewalk.strict=true -Dcodewalk.engine="$PWD/$PKG/engine" -Dcodewalk.fixture="$FX" -Dcodewalk.starter="$PWD/$PKG/starter/codewalk-starter" -Dcodewalk.setup="$PWD/src/main/resources/setup" -Dcodewalk.plantuml="$PWD/$PKG/plantuml" -cp "$B/test-classes:$GSON" dev.arahet.idea.core.CoreChecks

echo "== package"
"$JDK/bin/jar" cf "$PKG/lib/codewalk.jar" -C $B/classes .
for f in LICENSE.md PRIVACY.md THIRD-PARTY-NOTICES.md; do
  if [ -f "$DOCS/$f" ]; then cp "$DOCS/$f" "$PKG/"; elif [ "${1:-}" = "release" ]; then echo "release needs $DOCS/$f" >&2; exit 2; fi
done
find "$PKG" -name '__pycache__' -prune -exec rm -rf {} +
ZIP="$DIST/$NAME.zip"
( cd $B/pkg && python3 -I -c "
import sys, zipfile, os
with zipfile.ZipFile(sys.argv[1], 'w', zipfile.ZIP_DEFLATED) as z:
    for root, _, files in os.walk('codewalk'):
        for f in sorted(files): z.write(os.path.join(root, f))
" "$ZIP" )
rm -rf "$STAGE"
sha256sum "$ZIP" | tee "$ZIP.sha256"
unzip -l "$ZIP"
