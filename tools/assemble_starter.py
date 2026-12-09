#!/usr/bin/env python3
"""Assembles the Codewalk starter kit: a small project with docs and a sample walk that plays at once.

    python3 tools/assemble_starter.py [--repo <Codewalk source>] --out <dir> [--force] [--writable]

Result: <dir>/codewalk-starter/
    README.md, AGENTS.md, CLAUDE.md, get/, generate/   from starter/ (the docs)
    sample-source/                                    the code the sample walk narrates: a read-only copy of
                                                      codewalk's own source, with a note on top of its README
    walks/codewalk-design/                            the sample walk + diagrams, project.root -> ../../sample-source,
                                                      plus a quick-start chapter on the panel and its settings
                                                      (starter-chapter/, kit only: the browser player has neither)

The narrated code sits in sample-source/, not at the kit root, so it is not mistaken for the engine.
The kit is checked before it is accepted: the sample walk validates against sample-source/ with no findings, and no
file carries an email address (the plugin ships this kit; the author's private address must never be in it).
Standard library only.
"""
from __future__ import annotations

import argparse
import json
import os
import re
import shutil
import stat
import subprocess
import sys
import tempfile
from pathlib import Path

PLUGIN = Path(__file__).resolve().parents[1]


def find_repo() -> Path:
    """Codewalk's own source (github.com/Will-Mld/arahet): the git submodule codewalk/, else the folder one up."""
    for d in (PLUGIN / "codewalk", PLUGIN.parent):
        if (d / "codewalk.py").is_file():
            return d
    return PLUGIN / "codewalk"


REPO = find_repo()          # --repo overrides
WALK = "codewalk-design"
EXTRA = Path(__file__).resolve().parent / "starter-chapter"     # the quick-start chapter and its wireframes
NOTE = ("> **About this folder.** A read-only copy of codewalk's own source, here only so the sample walk has code to "
        "show. Nothing runs it: the Codewalk plugin uses its own engine. The project itself: "
        "https://github.com/Will-Mld/arahet\n\n")
ISSUES = "https://github.com/Will-Mld/idea-codewalk/issues"
EMAIL = re.compile(r"[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*\.[A-Za-z]{2,}")
PERMISSION_PARTS = [   # REVIEW-B5-01: the whole permission must ship, not only its first words (whitespace-normalized)
    "In addition to the rights granted by the PolyForm Strict License 1.0.0, the licensor permits you to make changes "
    "to your own copy of the software for your own noncommercial use.",
    "This permission does not allow you to distribute the software, changed or unchanged, or to make your changes "
    "available to anyone else.",
    "Publishing changes in a fork is not permitted.",
]
ALLOWED_EMAILS: set[str] = set()   # the public contact address goes here once it exists
DOCS_REQUIRED = ("README.md", "AGENTS.md", "CLAUDE.md")


def walk_files(walk: dict) -> list[str]:
    """The code files a walk points at, in first-use order."""
    seen: list[str] = []

    def visit(o):
        if isinstance(o, dict):
            c = o.get("code")
            if isinstance(c, dict) and isinstance(c.get("file"), str) and c["file"] not in seen:
                seen.append(c["file"])
            for v in o.values():
                visit(v)
        elif isinstance(o, list):
            for v in o:
                visit(v)

    visit(walk.get("chapters", []))
    return seen


def safe_rel(p: str, base: Path) -> Path:
    """A relative path that really stays inside base, links resolved."""
    r = Path(p)
    if r.is_absolute() or ".." in r.parts:
        raise SystemExit(f"refusing a path outside the project: {p}")
    real = (base / r).resolve()
    if not real.is_relative_to(base.resolve()) or not real.is_file():
        raise SystemExit(f"refusing {p}: not a file inside {base}")
    return r


def remove_tree(p: Path) -> None:
    if p.exists():
        for f in p.rglob("*"):
            if f.is_file():
                f.chmod(f.stat().st_mode | stat.S_IWUSR)
        shutil.rmtree(p)


def read_only(root: Path) -> None:
    for p in root.rglob("*"):
        if p.is_file():
            p.chmod(p.stat().st_mode & ~(stat.S_IWUSR | stat.S_IWGRP | stat.S_IWOTH))


def emails_in(root: Path) -> list[str]:
    """Every file that is text, whatever its extension."""
    found = []
    for p in sorted(root.rglob("*")):
        if p.is_file():
            data = p.read_bytes()
            if b"\0" in data[:8192]:
                continue                                    # binary
            for m in EMAIL.findall(data.decode("utf-8", errors="replace")):
                if m.lower() not in ALLOWED_EMAILS:
                    found.append(f"{p.relative_to(root)}: an email address")
    return found


def assemble(out: Path, force: bool = False, python: str = sys.executable, writable: bool = False) -> Path:
    """Builds the kit in a staging folder, checks it, then puts it in place: a failed build never replaces a good kit."""
    kit = out / "codewalk-starter"
    if kit.exists() and not force:
        raise SystemExit(f"{kit} exists (use --force to replace it)")
    docs = REPO / "starter"
    missing = [d for d in DOCS_REQUIRED if not (docs / d).is_file()]
    if missing:
        raise SystemExit(f"the starter docs are missing in {docs}: {', '.join(missing)}")
    out.mkdir(parents=True, exist_ok=True)
    stage = Path(tempfile.mkdtemp(prefix=".codewalk-starter-", dir=out))
    try:
        build(stage, docs, python)
        if not writable:
            read_only(stage / "sample-source")
        if kit.exists():
            remove_tree(kit)
        stage.rename(kit)
    finally:
        remove_tree(stage)
    return kit


def add_quick_start(walk: dict, dst_walk: Path) -> None:
    """Inserts the quick-start chapter after its `after` chapter and copies its wireframes (kit copy only)."""
    extra = json.loads((EXTRA / "quick-start.json").read_text(encoding="utf-8"))
    ids = [c["id"] for c in walk["chapters"]]
    if extra["after"] not in ids:
        raise SystemExit(f"quick-start chapter: chapter {extra['after']!r} is not in the walk")
    if extra["chapter"]["id"] in ids:
        raise SystemExit(f"quick-start chapter: id {extra['chapter']['id']!r} is already in the walk")
    clash = set(extra["diagrams"]) & set(walk.get("diagrams", {}))
    if clash:
        raise SystemExit(f"quick-start chapter: diagram ids already in the walk: {sorted(clash)}")
    walk["chapters"].insert(ids.index(extra["after"]) + 1, extra["chapter"])
    walk.setdefault("diagrams", {}).update(extra["diagrams"])
    for d in extra["diagrams"].values():
        for key in ("source", "svg"):
            rel = safe_rel(d[key], EXTRA)
            (dst_walk / rel).parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(EXTRA / rel, dst_walk / rel)


def build(kit: Path, docs: Path, python: str) -> None:
    # 1. the docs
    for p in docs.iterdir():
        if p.name.startswith(".") or p.is_symlink():
            continue
        (shutil.copytree if p.is_dir() else shutil.copy2)(p, kit / p.name)

    # 2. the sample walk, pointed at sample-source/
    src_walk = REPO / "walks" / WALK
    walk = json.loads((src_walk / f"{WALK}.walk.json").read_text(encoding="utf-8"))
    dst_walk = kit / "walks" / WALK
    dst_walk.mkdir(parents=True)
    walk["project"] = {**walk.get("project", {}), "root": "../../sample-source"}
    for d in walk.get("diagrams", {}).values():
        for key in ("source", "svg"):
            if isinstance(d.get(key), str):
                rel = safe_rel(d[key], src_walk)
                (dst_walk / rel).parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(src_walk / rel, dst_walk / rel)
    add_quick_start(walk, dst_walk)
    (dst_walk / f"{WALK}.walk.json").write_text(json.dumps(walk, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")

    # 3. the code it narrates, plus codewalk's README (note on top, no email) and license
    sample = kit / "sample-source"
    sample.mkdir()
    for f in walk_files(walk):
        rel = safe_rel(f, REPO)
        (sample / rel).parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(REPO / rel, sample / rel)
    readme = (REPO / "README.md").read_text(encoding="utf-8")
    readme = re.sub(r"\s*\(" + EMAIL.pattern + r"\)", "", readme)          # "Copyright … (address)" -> "Copyright …"
    readme = re.sub(r"contact: " + EMAIL.pattern, "contact: " + ISSUES, readme)  # B6: the plugin points to GitHub, not the address
    (sample / "README.md").write_text(NOTE + readme, encoding="utf-8", newline="\n")
    shutil.copy2(REPO / "LICENSE", sample / "LICENSE")
    permission = (REPO / "ADDITIONAL-PERMISSION.md").read_text(encoding="utf-8")
    permission, n = re.subn(r"\s*\(" + EMAIL.pattern + r"\)", "", permission)     # B5 D3 + B6: the permission, no address
    flat = " ".join(permission.split())
    if n != 1 or not permission.startswith("# Additional permission") or any(p not in flat for p in PERMISSION_PARTS):
        raise SystemExit("assemble_starter: ADDITIONAL-PERMISSION.md changed shape (expected one licensor address, "
                         "the grant, its limits and the closing sentence)")
    (sample / "ADDITIONAL-PERMISSION.md").write_text(permission, encoding="utf-8", newline="\n")

    # 4. checks: the walk validates against the copy; no email address anywhere in the kit
    r = subprocess.run([python, "-X", "utf8", "-E", "-s", "-B", str(REPO / "codewalk.py"), "validate",
                        "--script", str(dst_walk / f"{WALK}.walk.json")],
                       capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=300,
                       env={**os.environ, "PYTHONDONTWRITEBYTECODE": "1"})
    try:
        findings = json.loads(r.stdout[r.stdout.index("{"):]).get("findings", [None])
    except ValueError:
        findings = [r.stdout[-400:] + r.stderr[-400:]]
    if r.returncode != 0 or findings:
        raise SystemExit(f"the sample walk does not validate against sample-source/: {findings[:5]}")
    leaked = emails_in(kit)
    if leaked:
        raise SystemExit("email addresses in the kit: " + "; ".join(leaked))


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--repo", type=Path, help="Codewalk's source (default: the codewalk/ submodule, else the folder one up)")
    ap.add_argument("--out", required=True, type=Path)
    ap.add_argument("--force", action="store_true")
    ap.add_argument("--writable", action="store_true",
                    help="leave sample-source/ writable (plugin builds: the plugin makes it read-only when it copies the kit)")
    a = ap.parse_args()
    global REPO
    if a.repo:
        REPO = a.repo.resolve()
    if not (REPO / "codewalk.py").is_file():
        sys.exit(f"Codewalk's source is missing at {REPO}: git submodule update --init, or --repo <arahet folder>")
    kit = assemble(a.out.resolve(), a.force, writable=a.writable)
    files = sum(1 for p in kit.rglob("*") if p.is_file())
    size = sum(p.stat().st_size for p in kit.rglob("*") if p.is_file())
    print(f"starter kit: {kit} ({files} files, {size // 1024} KB); sample walk validates; no email addresses")
    return 0


if __name__ == "__main__":
    sys.exit(main())
