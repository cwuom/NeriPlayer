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
ALWAYS = re.compile(r"^(?:ios/|np-submodule/|\.gitmodules$|modules/mod/src/main/cpp/|"
                    r"\.github/(?:workflows/ios_|actions/ios-ipa/|scripts/(?:ios_\w+|release_artifacts|retry_on_network_failure)\.py$|"
                    r"scripts/maven-central-mirror\.init\.gradle$))")
# 上面这些目录里两个工作流都用不到的：只在苹果平台上跑的测试、说明、开发工具，还有只给安卓和联调用的子模块
UNUSED = re.compile(r"^(?:ios/(?:README\w*\.md$|tools/|app/NeriPlayerTests/|[^/]+/(?:shared-tests\.txt$|src/(?:apple|macos|ios)\w*Test/))|"
                    r"np-submodule/(?:NeriPlayer-LTW|accompanist-lyrics-ui|miuix)(?:/|$))")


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
        if UNUSED.search(path):
            continue
        if ALWAYS.search(path) or any(any(one.fullmatch(path) for one in included)
                                      and not any(one.fullmatch(path) for one in excluded) for included, excluded in lists):
            return path
    return None


def changed_files(root, base):
    # 不跟踪改名：从共用清单里移走的文件要按旧路径算
    output = subprocess.run(["git", "diff", "--name-only", "--no-renames", "-z", base, "HEAD", "--"], cwd=root,
                            check=True, capture_output=True, text=True).stdout
    return [path for path in output.split("\0") if path]


def main(argv=None, root=Path(".")):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base", default="", help="commit to compare with; without one the answer is yes")
    base = parser.parse_args(argv).base
    try:
        reason = first_used(root, changed_files(root, base)) if base.strip("0") else "no commit to compare with"
    except (OSError, ValueError, subprocess.CalledProcessError) as failure:
        reason = f"could not compare ({failure})"
    print(f"needed={'true' if reason else 'false'}")
    print(f"iOS build needed: {reason}" if reason else "Nothing the iOS app is built from has changed", file=sys.stderr)
    return 0


if __name__ == "__main__":
    sys.exit(main())
