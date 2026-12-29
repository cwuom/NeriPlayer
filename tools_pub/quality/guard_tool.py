"""Run the version of NeriGuard that change_guard.yml pins, for the CI job Old and new behavior and before a push.

    python3 -B tools_pub/quality/guard_tool.py check --title "fix: the planned pull request title"
    python3 -B tools_pub/quality/guard_tool.py verify --title "fix: the planned pull request title"

The arguments are those of NeriGuard: https://github.com/cwuom/NeriGuard. The first run downloads it into build/.
"""

import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import time


SOURCE = "https://github.com/cwuom/NeriGuard"
WORKFLOW = Path(".github/workflows/change_guard.yml")
PIN = re.compile(r'^\s*(?:-\s+)?uses:\s*cwuom/NeriGuard@([0-9a-f]{40})\b', re.MULTILINE)
# git 钩子里带着这些变量，不去掉的话下面的命令会改到正在用的仓库
OF_A_REPOSITORY = {"GIT_DIR", "GIT_WORK_TREE", "GIT_INDEX_FILE", "GIT_COMMON_DIR", "GIT_OBJECT_DIRECTORY", "GIT_PREFIX"}
# 一次抖动不该让整个作业变红；一直连不上还是算失败
DOWNLOAD_PAUSES = (5, 20)
DOWNLOAD_SECONDS = 120
# NeriGuard 记下的退出码
UNFINISHED = {124: "ran out of time", 127: "could not be started"}
# -P：工作区里碰巧同名的文件不能顶替它的模块；路径不放进环境变量，不然 verify 启动的测试也会找到这些模块
START = "import sys; sys.path.insert(0, sys.argv.pop(1)); from neriguard.cli import main; sys.exit(main())"


def pinned(root):
    """Return the commit that the workflow runs. A tag could be moved by whoever can push to NeriGuard, so only a full hash counts."""
    found = set(PIN.findall((root / WORKFLOW).read_text(encoding="utf-8")))
    if len(found) != 1:
        raise RuntimeError(f"{WORKFLOW.as_posix()} has to name one full commit of cwuom/NeriGuard")
    return found.pop()


def download(commit, source, folder):
    """Put one commit of a repository into an empty folder. Return what went wrong, or ""."""
    environment = {**{name: value for name, value in os.environ.items() if name not in OF_A_REPOSITORY}, "GIT_TERMINAL_PROMPT": "0"}
    for command in (["init", "-q"], ["fetch", "-q", "--depth=1", source, commit], ["checkout", "-q", "--detach", "FETCH_HEAD"]):
        try:
            done = subprocess.run(["git", "-C", str(folder), *command], env=environment, capture_output=True, text=True,
                                  encoding="utf-8", errors="replace", timeout=DOWNLOAD_SECONDS)
        except subprocess.TimeoutExpired:
            return f"git {command[0]} took more than {DOWNLOAD_SECONDS} seconds"
        if done.returncode:
            return done.stderr.strip()[-300:] or f"git {command[0]} ended with {done.returncode}"
    return ""


def fetched(root, source=SOURCE):
    """Return the folder with the pinned version, and download it if it is not there yet."""
    commit = pinned(root)
    folder = root / "build/neriguard" / commit
    if not (folder / "neriguard/cli.py").is_file():
        # 先放在旁边，拿全了再改名：中途断网不能留下半份。同时有几个在下载时各用各的文件夹
        folder.parent.mkdir(parents=True, exist_ok=True)
        partial = Path(tempfile.mkdtemp(prefix=f"{commit}.", dir=folder.parent))
        try:
            problem = download(commit, source, partial)
            for pause in DOWNLOAD_PAUSES:
                if not problem:
                    break
                print(f"guard_tool: NeriGuard could not be downloaded, trying again in {pause} seconds: {problem}", file=sys.stderr, flush=True)
                time.sleep(pause)
                problem = download(commit, source, partial)
            if problem:
                raise RuntimeError(f"NeriGuard could not be downloaded in {len(DOWNLOAD_PAUSES) + 1} attempts: {problem}")
            try:
                partial.rename(folder)
            except OSError:
                # 别人刚好先放好了
                if not (folder / "neriguard/cli.py").is_file():
                    raise
        finally:
            shutil.rmtree(partial, ignore_errors=True)
    return folder


def interpreter():
    """Return a Python that NeriGuard runs on; the one of macOS is too old."""
    if sys.version_info >= (3, 11):
        return sys.executable
    for name in ("python3.14", "python3.13", "python3.12", "python3.11"):
        if shutil.which(name):
            return shutil.which(name)
    raise RuntimeError("NeriGuard needs Python 3.11 or newer")


def unfinished(report):
    """Return the runs of a comparison that never started or were stopped. NeriGuard calls that not provable, which would look like a pass."""
    runs = json.loads(report.read_text(encoding="utf-8"))["runs"] if report.is_file() else []
    return [f"{run['experiment']}: {run['tool']} {UNFINISHED[run['exit_code']]}" for run in runs if run["exit_code"] in UNFINISHED]


def command(root, arguments):
    return [interpreter(), "-B", "-P", "-c", START, str(fetched(root)), *arguments]


def main(arguments=None):
    root = Path(__file__).resolve().parents[2]
    arguments = sys.argv[1:] if arguments is None else arguments
    try:
        start = command(root, arguments)
    except (OSError, RuntimeError) as error:
        print(f"guard_tool: {error}", file=sys.stderr)
        return 2
    options = argparse.ArgumentParser(add_help=False, allow_abbrev=False)
    options.add_argument("--json", type=Path)
    report = options.parse_known_args(arguments)[0].json
    compares = arguments[:1] == ["verify"]
    with tempfile.TemporaryDirectory() as folder:
        if compares and report is None:
            report = Path(folder) / "report.json"
            start += ["--json", str(report)]
        code = subprocess.run(start, cwd=root, env={"NERIGUARD_BASE": "origin/master", **os.environ}).returncode
        if compares and code == 0:
            for problem in unfinished(root / report):
                print(f"guard_tool: {problem}", file=sys.stderr)
                code = 2
    return code


if __name__ == "__main__":
    sys.exit(main())
