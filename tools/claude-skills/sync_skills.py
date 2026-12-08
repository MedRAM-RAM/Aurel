#!/usr/bin/env python3
"""Install or check the third-party Claude Code skills pinned in skills.lock.json.

    python3 tools/claude-skills/sync_skills.py          # install/refresh .claude/skills/<name>
    python3 tools/claude-skills/sync_skills.py --check  # exit 1 if an installed skill differs from its pin

Every entry names a GitHub repository, a full commit SHA, the skill's folder in that repository and the
name it is installed under. The upstream licence is copied next to the skill as LICENSE.upstream.
Files matching an entry's "git_ignored" globs are installed locally but kept out of git (.gitignore),
because their licence does not allow redistribution in a public repository.

Skills listed under "local" in the lock file are written in this repository and are never touched.
Only the Python standard library and git are needed.
"""
import argparse
import filecmp
import fnmatch
import json
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent
LOCK = HERE / "skills.lock.json"
SKILLS = ROOT / ".claude" / "skills"
LICENSE_NAMES = ("LICENSE", "LICENSE.txt", "LICENSE.md", "LICENCE")


def fetch(repo: str, commit: str, dest: Path) -> None:
    dest.mkdir(parents=True)
    run = lambda *a: subprocess.run(["git", "-C", str(dest), *a], check=True, capture_output=True)
    run("init", "-q")
    run("remote", "add", "origin", f"https://github.com/{repo}.git")
    run("fetch", "-q", "--depth", "1", "origin", commit)
    run("checkout", "-q", "FETCH_HEAD")


def find_license(checkout: Path, skill_dir: Path):
    for folder in (skill_dir, checkout):
        for name in LICENSE_NAMES:
            if (folder / name).is_file():
                return folder / name
    return None


def build(entry: dict, checkout: Path, out: Path) -> None:
    src = checkout / entry["path"]
    if not (src / "SKILL.md").is_file():
        raise SystemExit(f"{entry['name']}: no SKILL.md at {entry['repo']}/{entry['path']}")
    shutil.copytree(src, out, ignore=shutil.ignore_patterns(".git"))
    lic = find_license(checkout, src)
    if lic is None:
        raise SystemExit(f"{entry['name']}: no licence found upstream; refusing to vendor it")
    if lic.parent != src:
        shutil.copyfile(lic, out / "LICENSE.upstream")


def same_tree(a: Path, b: Path) -> bool:
    cmp = filecmp.dircmp(a, b)
    if cmp.left_only or cmp.right_only or cmp.diff_files or cmp.funny_files:
        return False
    _, mismatch, errors = filecmp.cmpfiles(a, b, cmp.common_files, shallow=False)
    if mismatch or errors:
        return False
    return all(same_tree(a / d, b / d) for d in cmp.common_dirs)


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--check", action="store_true", help="only report drift, change nothing")
    parser.add_argument("--only", nargs="*", help="skill names to process")
    args = parser.parse_args()

    lock = json.loads(LOCK.read_text())
    entries = [e for e in lock["skills"] if not args.only or e["name"] in args.only]
    drift = []
    with tempfile.TemporaryDirectory() as tmp:
        checkouts = {}
        for e in entries:
            key = (e["repo"], e["commit"])
            if key not in checkouts:
                checkouts[key] = Path(tmp) / f"src{len(checkouts)}"
                fetch(e["repo"], e["commit"], checkouts[key])
            staged = Path(tmp) / "staged" / e["name"]
            build(e, checkouts[key], staged)
            target = SKILLS / e["name"]
            if args.check:
                ignored = e.get("git_ignored", [])
                if ignored:
                    for f in staged.rglob("*"):
                        rel = f.relative_to(staged).as_posix()
                        if any(fnmatch.fnmatch(rel, g) for g in ignored) and not (target / rel).exists():
                            f.unlink()
                if not target.is_dir() or not same_tree(staged, target):
                    drift.append(e["name"])
                continue
            if target.exists():
                shutil.rmtree(target)
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copytree(staged, target)
            print(f"installed {e['name']}  ({e['repo']}@{e['commit'][:7]}:{e['path']})")

    for name in lock.get("local", []):
        if not (SKILLS / name / "SKILL.md").is_file():
            drift.append(f"{name} (local skill missing)")
    if args.check:
        if drift:
            print("out of date: " + ", ".join(drift))
            print("run: python3 tools/claude-skills/sync_skills.py")
            return 1
        print(f"{len(entries)} pinned skills match skills.lock.json")
    return 0


if __name__ == "__main__":
    sys.exit(main())
