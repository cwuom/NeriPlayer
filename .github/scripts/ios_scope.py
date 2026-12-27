"""Tell whether a change touches anything the iOS app is built from.

The iOS app compiles a listed part of the Android sources (ios/*/shared-*.txt), so a workflow that only
filters by folder also starts for Android code no iPhone ever runs. When in doubt the answer is yes.
"""

import argparse
from pathlib import Path
import re
import subprocess
import sys


# 清单以外，iOS 构建还会直接读这些地方
ALWAYS = re.compile(r"^(?:ios/|np-submodule/(?!(?:accompanist-lyrics-ui|miuix)(?:/|$))|\.gitmodules$|modules/mod/src/main/cpp/|"
                    r"\.github/(?:workflows/ios_|actions/ios-ipa/|scripts/(?:ios_\w+|release_artifacts|retry_on_network_failure)\.py$|"
                    r"scripts/maven-central-mirror\.init\.gradle$))")


def pattern(text):
    """An Ant pattern as Gradle reads it: ** crosses folders, * and ? do not."""
    parts = {"**/": "(?:.*/)?", "/**": "(?:/.*)?", "**": ".*", "*": "[^/]*", "?": "[^/]"}
    return re.compile("".join(parts.get(part) or re.escape(part) for part in re.split(r"(\*\*/|/\*\*$|\*\*|\*|\?)", text)))


def shared_lists(root):
    lists = []
    for path in sorted(root.glob("ios/*/shared-*.txt")):
        # 这些测试只在苹果平台上跑，这两个工作流都不编译它们
        if path.name == "shared-tests.txt":
            continue
        lines = [line.strip() for line in path.read_text(encoding="utf-8").splitlines()]
        lines = [line for line in lines if line and not line.startswith("#")]
        lists.append(([pattern(line) for line in lines if not line.startswith("!")],
                      [pattern(line[1:]) for line in lines if line.startswith("!")]))
    if not lists:
        raise ValueError("no list of shared sources found in ios/")
    return lists


def first_used(root, changed):
    """The first changed file the iOS build reads, or None."""
    lists = shared_lists(root)
    for path in changed:
        if ALWAYS.search(path) or any(any(one.fullmatch(path) for one in included)
                                      and not any(one.fullmatch(path) for one in excluded) for included, excluded in lists):
            return path
    return None


def changed_files(root, base, head="HEAD"):
    # 不跟踪改名：从共用清单里移走的文件要按旧路径算
    output = subprocess.run(["git", "diff", "--name-only", "--no-renames", "-z", base, head, "--"], cwd=root,
                            check=True, capture_output=True, text=True).stdout
    return [path for path in output.split("\0") if path]


def overtaken(root, branch):
    """Tell whether a newer push already brings the iOS changes along.

    Its build runs in the same group, so this one would only cancel it if it started later.
    """
    git = ["git", "-c", "gc.auto=0"]
    subprocess.run([*git, "fetch", "--quiet", "--no-tags", "origin", branch], cwd=root, check=True, capture_output=True)
    tips = subprocess.run([*git, "rev-parse", "FETCH_HEAD", "HEAD^2" if branch.startswith("refs/pull/") else "HEAD"],
                          cwd=root, check=True, capture_output=True, text=True).stdout.split()
    # PR 每次都和目标分支整体比较，只要有新提交，新的那次就会自己判断
    return tips[0] != tips[1] and (branch.startswith("refs/pull/") or bool(first_used(root, changed_files(root, "HEAD", tips[0]))))


def main(argv=None, root=Path(".")):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base", default="", help="commit to compare with; without one the answer is yes")
    parser.add_argument("--branch", help="ref to look at for newer commits that will build the app anyway")
    arguments = parser.parse_args(argv)
    base = arguments.base
    try:
        reason = first_used(root, changed_files(root, base)) if base.strip("0") else "no commit to compare with"
    except (OSError, ValueError, subprocess.CalledProcessError) as failure:
        reason = f"could not compare ({failure})"
    try:
        if reason and arguments.branch and overtaken(root, arguments.branch):
            print("needed=false")
            print("A newer commit already builds these iOS changes", file=sys.stderr)
            return 0
    except (OSError, ValueError, IndexError, subprocess.CalledProcessError) as failure:
        print(f"could not look for newer commits ({failure})", file=sys.stderr)
    print(f"needed={'true' if reason else 'false'}")
    print(f"iOS build needed: {reason}" if reason else "Nothing the iOS app is built from has changed", file=sys.stderr)
    return 0


if __name__ == "__main__":
    sys.exit(main())
