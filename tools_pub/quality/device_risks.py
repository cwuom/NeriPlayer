"""List what a change touches that no emulator can prove, with the step to try on a real phone.

Compares two commits by path only, so nobody has to remember or declare it. Run it before a release:

    python3 -B tools_pub/quality/device_risks.py

It starts from the last published release and asks GitHub for it with gh; --base chooses another commit.
With --title everything between the two commits counts as one change, such as a pull request.
"""

import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import sys


CONFIG = Path(__file__).resolve().parents[2] / "config/quality/device-risks.json"
# 真机上跑的代码；测试、文档和构建脚本不用拿手机试
SHIPPED = re.compile(r'/src/main/|^ios/app/NeriPlayer(?:Widgets)?/|^ios/core/src/\w+Main/')
PULL_REQUEST = re.compile(r'\(#(\d+)\)$')
REPOSITORY = "cwuom/NeriPlayer"
SOURCE = f"https://github.com/{REPOSITORY}.git"
# 模型也用正式版发布，按标签名排除
RELEASE_TAG = "NeriPlayer-"
# android_ci.yml 里做升级检查的作业和步骤，改名时这里要一起改
UPDATE_JOB = "Release package starts"
PICK_STEP = "Download the last published release"
UPDATE_STEP = "Start the release package, then update the last release to it"


def git(root, *arguments):
    return subprocess.run(["git", "-C", str(root), *arguments], check=True, capture_output=True, text=True,
                          encoding="utf-8", errors="replace").stdout


def ask_github(*words):
    return subprocess.run(["gh", *words], check=True, capture_output=True, text=True, encoding="utf-8", errors="replace").stdout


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


def whole(root, base, head, title):
    """Return the same for everything between two commits at once; their history may be missing."""
    return [(title, git(root, "diff", "--no-renames", "--name-only", "-z", base, head).strip("\0").split("\0"))]


def risks(areas, changes):
    """Return [(area, what to try, [titles])] in the order of the configuration."""
    found = []
    for name, pattern, attempt in areas:
        titles = [title for title, paths in changes
                  if any(pattern.search(path) and SHIPPED.search(path) for path in paths)]
        if titles:
            found.append((name, attempt, titles))
    return found


def report(found, base, changes, missing=(), update=None):
    if not (changes or missing or update):
        return f"There are no changes since `{base}`. Choose the release before with --base.\n"
    note = []
    if missing:
        note = [f"{len(missing)} change{'s' if len(missing) > 1 else ''} of `{base}` {'are' if len(missing) > 1 else 'is'} missing in this "
                "build, so an update takes them away again. They are part of this list.", ""]
    if not found and not update:
        return "\n".join([*note, f"Nothing since `{base}` needs a real phone.", ""])
    lines = [f"## Try on a real phone (since `{base}`)", "", *note]
    if update:
        lines.append(f"- [ ] **Update from {base}** — Install {base}, add a few playlists, install this build over it and look at the "
                     f"playlists. {update}")
    for name, attempt, titles in found:
        numbers = [f"#{match[1]}" if (match := PULL_REQUEST.search(title)) else title for title in titles]
        lines.append(f"- [ ] **{name}** — {attempt} ({len(titles)}: {', '.join(numbers[:12])}{' …' if len(numbers) > 12 else ''})")
    return "\n".join(lines) + "\n"


def report_one(found):
    """Return the list for one pull request; its title stands above it already."""
    if not found:
        return "## Try on a real phone\n\nThis change touches none of the parts that only a phone can prove (config/quality/device-risks.json).\n"
    return "\n".join(["## Try on a real phone", "", *(f"- [ ] **{name}** — {attempt}" for name, attempt, _ in found), ""])


def last_release(github):
    """Return {tagName, publishedAt} of the newest published release; tags alone also count drafts and tests."""
    releases = json.loads(github("release", "list", "--repo", REPOSITORY, "--exclude-drafts", "--exclude-pre-releases",
                                 "--limit", "50", "--json", "tagName,publishedAt"))
    release = next((release for release in releases if release["tagName"].startswith(RELEASE_TAG)), None)
    if release is None:
        raise ValueError("no published release was found")
    return release


def commit_of(root, tag):
    """Return the commit of a release tag; a fork or an old copy may not have it yet."""
    known = subprocess.run(["git", "-C", str(root), "rev-parse", "--verify", "--quiet", f"refs/tags/{tag}^{{commit}}"],
                           capture_output=True, text=True).stdout.strip()
    if known:
        return known
    git(root, "fetch", "--quiet", "--no-tags", SOURCE, f"refs/tags/{tag}")
    return git(root, "rev-parse", "FETCH_HEAD^{commit}").strip()


def update_not_tried(release, commit, github):
    """Return why the update from this release still has to be tried, or None.

    Android CI picks the last release while it runs. One that is published later was never updated to this build.
    """
    # 在 fork 里发测试版时，检查也是在 fork 里跑的
    actions = f"repos/{os.environ.get('GITHUB_REPOSITORY') or REPOSITORY}/actions"
    runs = json.loads(github("api", f"{actions}/workflows/android_ci.yml/runs?head_sha={commit}&per_page=20"))["workflow_runs"]
    picked = []
    for run in runs:
        jobs = [job for job in json.loads(github("api", f"{actions}/runs/{run['id']}/jobs?per_page=100"))["jobs"]
                if job["name"] == UPDATE_JOB]
        if run["status"] != "completed" and not jobs:
            return None
        for job in jobs:
            steps = {step["name"]: step for step in job.get("steps") or ()}
            pick, tried, running = steps.get(PICK_STEP, {}), steps.get(UPDATE_STEP, {}), job["status"] != "completed"
            # 还没选正式版的检查会用当时最新的；已经选好的，之后再发布的它就试不到了
            if running and not pick.get("started_at"):
                return None
            # 还在跑的步骤没有结论；跑完还没有结论就是没试过
            fine = (None, "success") if running else ("success",)
            if pick.get("conclusion") in fine and tried.get("conclusion") in fine:
                picked.append(pick["started_at"])
    if not picked:
        return "The checks of this commit did not try it."
    # 都是 UTC 的同一种写法，按文字就能比先后
    return f"It was published after the checks of this commit chose the last release ({max(picked)}); running Android CI again for this commit does the same." \
        if max(picked) < release["publishedAt"] else None


def main(argv=None, github=ask_github):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument("--config", type=Path, default=CONFIG)
    parser.add_argument("--base", help="commit or tag to start from; default: the last published release")
    parser.add_argument("--head", default="HEAD")
    parser.add_argument("--title", help="take everything since --base as one change with this title")
    parser.add_argument("--update-check", action="store_true",
                        help="also list the update from the last release when Android CI did not try it for this commit")
    arguments = parser.parse_args(argv)
    if arguments.title and not arguments.base:
        parser.error("--title needs --base")
    root, update = arguments.root, None
    try:
        if arguments.title:
            return publish(report_one(risks(load(arguments.config), whole(root, arguments.base, arguments.head, arguments.title))))
        release = None if arguments.base else last_release(github)
        base = arguments.base or release["tagName"]
        start = arguments.base or commit_of(root, base)
        # 两边分叉时，只有正式版才有的改动更新后就没了，也要试
        changes, missing = commits(root, start, arguments.head), commits(root, arguments.head, start)
        if arguments.update_check and release:
            update = update_not_tried(release, git(root, "rev-parse", arguments.head).strip(), github)
    except (subprocess.CalledProcessError, OSError, ValueError) as error:
        print(f"Cannot list the changes: {(getattr(error, 'stderr', None) or str(error)).strip()}\n"
              "Without GitHub, choose the release with --base.", file=sys.stderr)
        return 2
    return publish(report(risks(load(arguments.config), [*changes, *missing]), base, changes, missing, update))


def publish(text):
    print(text)
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with Path(os.environ["GITHUB_STEP_SUMMARY"]).open("a", encoding="utf-8") as summary:
            summary.write(text)
    return 0


if __name__ == "__main__":
    sys.exit(main())
