#!/usr/bin/env python3
"""检查模组文档指向 NeriPlayer-Core 的链接，--write 把它们移到子模块当前的提交。

文档承诺示例都跑过自动测试，测试用的是子模块锁定的那一份，链接也必须给出同样的内容。
子模块升级时没有动到的文件，旧链接仍然有效，不用跟着改。
"""

import argparse
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
DOCS = ROOT / "docs/mod"
CORE = ROOT / "np-submodule/NeriPlayer-Core"
COMMIT = re.compile(r"[0-9a-f]{40}")
LINK = re.compile(rb"(https://github\.com/cwuom/NeriPlayer-Core/(?:blob|tree)/)([^/\s)>]+)/([^\s)#>]+)")


def git(core, *arguments):
    # 子模块没有检出时 git 会找到外层仓库，那里的提交不能拿来比较
    if not (core / ".git").exists():
        raise SystemExit("NeriPlayer-Core is missing, run: git submodule update --init --recursive")
    return subprocess.run(["git", "-C", str(core), *arguments], capture_output=True, text=True)


def problem(core, revision, path):
    if not COMMIT.fullmatch(revision):
        return "is not tied to a commit"
    if git(core, "merge-base", "--is-ancestor", revision, "HEAD").returncode:
        return "uses a commit the submodule does not contain"
    objects = git(core, "rev-parse", "--verify", f"{revision}:{path}"), git(core, "rev-parse", "--verify", f"HEAD:{path}")
    if any(result.returncode for result in objects):
        return "points to a file that does not exist"
    return None if objects[0].stdout == objects[1].stdout else "differs from the file in the submodule"


def check(docs=DOCS, core=CORE):
    known, problems = {}, []
    for file in sorted(docs.rglob("*.md")):
        for match in LINK.finditer(file.read_bytes()):
            target = match[2].decode(), match[3].decode()
            if target not in known:
                known[target] = problem(core, *target)
            if known[target]:
                problems.append(f"{file.relative_to(docs)}: {target[1]} {known[target]}")
    return problems


def write(docs=DOCS, core=CORE):
    head = git(core, "rev-parse", "--verify", "HEAD")
    revision = head.stdout.strip()
    # 拿不到提交号就不能动文档，写进空的提交号以后连检查也认不出这些链接
    if head.returncode or not COMMIT.fullmatch(revision):
        raise SystemExit(f"Cannot read the commit of NeriPlayer-Core: {head.stderr.strip()}")
    for file in sorted(docs.rglob("*.md")):
        old = file.read_bytes()
        new = LINK.sub(lambda match: match[1] + revision.encode() + b"/" + match[3], old)
        if new != old:
            file.write_bytes(new)


def main():
    parser = argparse.ArgumentParser(description="Check the links from the mod documents to NeriPlayer-Core")
    parser.add_argument("--write", action="store_true", help="move the links to the commit of the submodule")
    if parser.parse_args().write:
        write()
    problems = check()
    if problems:
        print("\n".join(problems), file=sys.stderr)
        print("Run python3 -B docs/mod/tools/core_links.py --write", file=sys.stderr)
    return bool(problems)


if __name__ == "__main__":
    sys.exit(main())
