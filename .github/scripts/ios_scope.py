"""Tell whether a change touches anything the iOS app is built from.

The iOS app compiles a listed part of the Android sources (ios/*/shared-*.txt), so a workflow that only
filters by folder also starts for Android code no iPhone ever runs. When in doubt the answer is yes.
"""

import argparse
import os
from pathlib import Path
import re
import subprocess
import sys


# 清单以外，iOS 构建还会直接读这些地方
ALWAYS = re.compile(r"^(?:ios/|np-submodule/|\.gitmodules$|modules/mod/src/main/cpp/|"
                    r"\.github/(?:workflows/ios_|actions/ios-ipa/|scripts/(?:ios_\w+|release_artifacts|retry_on_network_failure)\.py$|"
                    r"scripts/maven-central-mirror\.init\.gradle$))")
# 上面这些目录里只改了它们就不用构建的：核心以外只在苹果平台上跑的测试（下一次构建会顺带编译到）、说明、开发工具，还有只给安卓和联调用的子模块
UNUSED = re.compile(r"^(?:ios/(?:README\w*\.md$|tools/|app/NeriPlayerTests/|(?!core/)[^/]+/(?:shared-tests\.txt$|src/(?:apple|macos|ios)\w*Test/))|"
                    r"np-submodule/(?:NeriPlayer-LTW|accompanist-lyrics-ui|miuix)(?:/|$))")


def pattern(text):
    """An Ant pattern as Gradle reads it: ** crosses folders, * and ? do not."""
    parts = {"**/": "(?:.*/)?", "/**": "(?:/.*)?", "**": ".*", "*": "[^/]*", "?": "[^/]"}
    return re.compile("".join(parts.get(part) or re.escape(part) for part in re.split(r"(\*\*/|/\*\*$|\*\*|\*|\?)", text)))


def shared_lists(root):
    lists = []
    for path in sorted(root.glob("ios/*/shared-*.txt")):
        # 这些测试不进应用，只改了它们时不为此单独开一台 Mac；ios_ipa.yml 下一次构建时会编译到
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


def file_names(root, *command):
    # 不跟踪改名：从共用清单里移走的文件要按旧路径算
    output = subprocess.run(["git", *command[:1], "--name-only", "--no-renames", "-z", *command[1:], "--"], cwd=root,
                            check=True, capture_output=True, text=True).stdout
    return [path for path in output.split("\0") if path]


def later_files(root, newest):
    """The files of the commits after this one, up to newest."""
    # 只看两个工作流都会为它启动的文件，.github/ 里有的只启动其中一个
    return [path for path in file_names(root, "log", "--format=", "--first-parent", "-m", f"HEAD..{newest}")
            if not path.startswith(".github/")]


def main(argv=None, root=Path(".")):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base", default="", help="commit to compare with; without one the answer is yes")
    parser.add_argument("--newest", default="", help="tip of the branch; the answer is no when a commit after this one "
                                                     "changes the iOS app too, because that one is built")
    arguments = parser.parse_args(argv)
    base, later = arguments.base, None
    try:
        reason = first_used(root, file_names(root, "diff", base, "HEAD")) if base.strip("0") else "no commit to compare with"
        later = first_used(root, later_files(root, arguments.newest)) if reason and arguments.newest else None
    except (OSError, ValueError, subprocess.CalledProcessError) as failure:
        reason = f"could not compare ({failure})"
    needed = bool(reason) and not later
    print(f"needed={'true' if needed else 'false'}")
    said = (f"iOS build needed: {reason}" if needed
            else f"A later commit changes the iOS app too ({later}) and is built instead" if later
            else "Nothing the iOS app is built from has changed")
    print(said, file=sys.stderr)
    # 跳过构建的运行也显示成功，在摘要里写明这次没有产物
    if not needed and os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as summary:
            summary.write(f"{said}. **This run built and tested nothing and has no files to download.**\n")
    return 0


if __name__ == "__main__":
    sys.exit(main())
