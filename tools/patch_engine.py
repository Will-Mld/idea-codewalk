"""Prepares the Codewalk engine copy that ships inside the plugin (release 0.1.0).

Usage: python3 -I patch_engine.py <engine-src> <engine-out>

- Copies only what the player, `generate`, `pack` and `import` need: codewalk.py, walk_schema.py, walk_generator.py,
  walk_share.py and bundles.py (walks as files; its checks of untrusted files), consent.py,
  page.html, LICENSE, and ADDITIONAL-PERMISSION.md (B5 D3: the code license is LICENSE plus that permission) with the
  licensor's email address taken out (B6: nothing in the plugin carries an email address).
  Left out: bootstrap.py (it downloads demo sources and sets up WSL/IDEA), mcp_server.py, process_identity.py,
  the demo walks' third-party notices (no demo walk ships).
- The Azure key comes from the environment (CODEWALK_SPEECH_KEY / CODEWALK_SPEECH_REGION, set by the plugin for the
  player process only), so it is never written to a file. The region must be a plain region name.
- Checks that the engine refuses requests whose Host is not 127.0.0.1:<port> or localhost:<port> (DNS rebinding).
- With CODEWALK_EXIT_ON_STDIN_EOF=1 the player exits when its stdin closes, i.e. when the IDE that started it dies.
- Messages that point at bootstrap.py point at the plugin's settings instead; no machine-specific IDEA path.
Every replacement must match exactly once, so an engine update that moves the code fails the build loudly.
"""
import re
import shutil
import sys
from pathlib import Path

src, out = Path(sys.argv[1]), Path(sys.argv[2])
KEEP = ["codewalk.py", "walk_schema.py", "walk_generator.py", "walk_share.py", "bundles.py", "consent.py", "page.html", "LICENSE"]
if out.exists():
    shutil.rmtree(out)
out.mkdir(parents=True)
for name in KEEP:
    shutil.copyfile(src / name, out / name)   # not copy2: the archived engine is read-only
EMAIL = r"[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*\.[A-Za-z]{2,}"
permission = (src / "ADDITIONAL-PERMISSION.md").read_text(encoding="utf-8")
permission, n = re.subn(r"\s*\(" + EMAIL + r"\)", "", permission)   # "Licensor: Name (address)." -> "Licensor: Name."
PERMISSION_PARTS = [   # REVIEW-B5-01: the whole permission must ship, not only its first words (whitespace-normalized)
    "In addition to the rights granted by the PolyForm Strict License 1.0.0, the licensor permits you to make changes "
    "to your own copy of the software for your own noncommercial use.",
    "This permission does not allow you to distribute the software, changed or unchanged, or to make your changes "
    "available to anyone else.",
    "Publishing changes in a fork is not permitted.",
]
flat = " ".join(permission.split())
if n != 1 or re.search(EMAIL, permission) or not permission.startswith("# Additional permission") \
        or any(part not in flat for part in PERMISSION_PARTS):
    sys.exit("patch_engine: ADDITIONAL-PERMISSION.md changed shape (expected one licensor address, the grant, its "
             "limits and the closing sentence)")
(out / "ADDITIONAL-PERMISSION.md").write_text(permission, encoding="utf-8", newline="\n")

SETTINGS = "Settings > Tools > Codewalk"


def patch(name, pairs):
    p = out / name
    s = p.read_text(encoding="utf-8")
    for old, new in pairs:
        n = s.count(old)
        if n != 1:
            sys.exit(f"patch_engine: {name}: expected 1 match, found {n}: {old[:70]!r}")
        s = s.replace(old, new)
    p.write_text(s, encoding="utf-8", newline="\n")


# DNS rebinding: Codewalk's own engine refuses a foreign Host header (since arahet 2026-12-08); never ship one without
engine_src = (out / "codewalk.py").read_text(encoding="utf-8")
if "def host_ok(self)" not in engine_src or engine_src.count("if not self.host_ok():") != 2:
    sys.exit("patch_engine: this Codewalk engine has no Host-header check: update the codewalk/ submodule")

patch("codewalk.py", [
    ('def speech_creds() -> tuple[str, str]:\n    if not KEY_FILE.exists():\n'
     '        raise RuntimeError(f"no Azure Speech key file at {KEY_FILE}; run: python3 bootstrap.py azure")',
     'def speech_creds() -> tuple[str, str]:\n'
     '    if os.environ.get("CODEWALK_SPEECH_KEY", "").strip():   # arahet plugin: the key lives only in this environment\n'
     '        return os.environ["CODEWALK_SPEECH_KEY"].strip(), (os.environ.get("CODEWALK_SPEECH_REGION") or "westus2").strip()\n'
     '    if not KEY_FILE.exists():\n'
     f'        raise RuntimeError("no Azure Speech key: set one in {SETTINGS}")'),
    ('        raise RuntimeError(f"the key file {KEY_FILE} has no SPEECH_KEY yet; run: python3 bootstrap.py azure")',
     f'        raise RuntimeError("the Azure Speech key is empty: set one in {SETTINGS}")'),
    ('                 or "/mnt/c/Program Files/JetBrains/IntelliJ IDEA 2025.2/bin/idea64.exe")',
     '                 or "")'),
    # the region goes into the Azure host name: only plain region names, or the key could be sent elsewhere
    ('        return os.environ["CODEWALK_SPEECH_KEY"].strip(), (os.environ.get("CODEWALK_SPEECH_REGION") or "westus2").strip()',
     '        return os.environ["CODEWALK_SPEECH_KEY"].strip(), checked_region(os.environ.get("CODEWALK_SPEECH_REGION") or "westus2")'),
    ('    return vals["SPEECH_KEY"], vals.get("SPEECH_REGION") or "westus2"\n',
     '    return vals["SPEECH_KEY"], checked_region(vals.get("SPEECH_REGION") or "westus2")\n\n\n'
     'def checked_region(region: str) -> str:\n'
     '    region = region.strip()\n'
     '    if not re.fullmatch(r"[a-z0-9]{2,30}", region):\n'
     '        raise RuntimeError("the Azure region must be a plain region name such as westus2")\n'
     '    return region\n'),
    # the player ends when the IDE that started it dies: the IDE holds our stdin open (CODEWALK_EXIT_ON_STDIN_EOF=1)
    ('import ipaddress\n',
     'import ipaddress\n\n'
     'if os.environ.get("CODEWALK_EXIT_ON_STDIN_EOF") == "1":\n'
     '    def _exit_on_stdin_eof():\n'
     '        try:\n'
     '            while sys.stdin.buffer.read(4096):\n'
     '                pass\n'
     '        except (OSError, ValueError, AttributeError):\n'
     '            pass\n'
     '        os._exit(0)\n'
     '    threading.Thread(target=_exit_on_stdin_eof, name="stdin-watch", daemon=True).start()\n'),
])
patch("consent.py", [
    ('"Run bootstrap.py azure or bootstrap.py consent --azure yes|no."',
     f'"Allow narration in {SETTINGS}."'),
])
patch("page.html", [
    ("To turn narration on: bootstrap.py consent --azure yes.",
     f"To turn narration on, allow it and set an Azure Speech key in {SETTINGS}."),
])
print(f"engine prepared in {out}: {', '.join(KEEP)}, ADDITIONAL-PERMISSION.md")
