"""List what a change touches that no emulator can prove, with the step to try on a real phone.

Compares two commits by path only, so nobody has to remember or declare it. Run it before a release:

    python3 -B tools_pub/quality/device_risks.py --base <tag of the last release>
"""

import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import sys


CONFIG = Path(__file__).resolve().parents[2] / "config/quality/device-risks.json"
PULL_REQUEST = re.compile(r'\(#(\d+)\)$')
RELEASE_TAG = "NeriPlayer-*"


def git(root, *arguments):
    return subprocess.run(["git", "-C", str(root), *arguments], check=True, capture_output=True, text=True,
                          encoding="utf-8", errors="replace").stdout


def load(config):
    areas = json.loads(config.read_text(encoding="utf-8"))
    return [(area["area"], re.compile("|".join(area["paths"])), area["try"]) for area in areas]


def commits(root, base, head):
    """Return [(title, [changed paths])], newest first."""
    # 不认重命名：文件搬出某个目录时，原来的路径也要算上
    raw = git(root, "log", "--first-parent", "-m", "--no-renames", "--name-only", "-z", "--format=%x01%s%x02", f"{base}..{head}")
    found = []
    for entry in raw.split("\x01")[1:]:
        title, _, paths = entry.partition("\x02")
        found.append((title.strip(), [path.strip() for path in paths.split("\0") if path.strip()]))
    return found


def risks(areas, changes):
    """Return [(area, what to try, [titles])] in the order of the configuration."""
    found = []
    for name, pattern, attempt in areas:
        titles = [title for title, paths in changes
                  if any(pattern.search(path) and "/src/main/" in path for path in paths)]
        if titles:
            found.append((name, attempt, titles))
    return found


def report(found, base, changes):
    if not changes:
        return f"There are no changes since `{base}`. Choose the release before with --base.\n"
    if not found:
        return f"Nothing since `{base}` needs a real phone.\n"
    lines = [f"## Try on a real phone (since `{base}`)", ""]
    for name, attempt, titles in found:
        numbers = [f"#{match[1]}" if (match := PULL_REQUEST.search(title)) else title for title in titles]
        lines.append(f"- [ ] **{name}** — {attempt} ({len(titles)}: {', '.join(numbers[:12])}{' …' if len(numbers) > 12 else ''})")
    return "\n".join(lines) + "\n"


def last_release(root, head):
    return git(root, "describe", "--tags", "--abbrev=0", "--match", RELEASE_TAG, head).strip()


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument("--config", type=Path, default=CONFIG)
    parser.add_argument("--base", help="commit or tag to start from; default: the last release")
    parser.add_argument("--head", default="HEAD")
    arguments = parser.parse_args(argv)
    try:
        base = arguments.base or last_release(arguments.root, arguments.head)
        changes = commits(arguments.root, base, arguments.head)
    except subprocess.CalledProcessError as error:
        print(f"Cannot list the changes: {error.stderr.strip()}", file=sys.stderr)
        return 2
    text = report(risks(load(arguments.config), changes), base, changes)
    print(text)
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with Path(os.environ["GITHUB_STEP_SUMMARY"]).open("a", encoding="utf-8") as summary:
            summary.write(text)
    return 0


if __name__ == "__main__":
    sys.exit(main())
