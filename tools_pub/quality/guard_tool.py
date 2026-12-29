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

sys.path.append(str(Path(__file__).resolve().parents[2] / ".github/scripts"))
from retry_on_network_failure import FAILURE_START, NETWORK_FAILURE  # noqa: E402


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
# 被信号结束：Popen 记成负数，经过 shell 脚本的记成 128 以上
KILLED = {134, 137, 139, 143}
LOST_PROCESS = re.compile(r"[Dd]aemon (?:has )?disappeared|OutOfMemoryError|No space left on device|"
                          r"finished with non-zero exit value (?:134|137|139|143)\b")
# 作业限 90 分钟，准备环境用掉 2 分钟左右，结束后还要上传日志
COMPARISONS = 3
COMPARISON_SECONDS = 80 * 60
# 正常的一次对比通常 5 分钟，最长 14 分钟；剩下的时间比这还少就不再开始
ONE_COMPARISON_SECONDS = 15 * 60
NEW_TESTS = "new tests on the old code"
OLD_TESTS = "old tests on the new code"
CONTROL = "old tests on the old code"
# NeriGuard 把没有答案的旧测试列在一起：“标识: 失败原因”是在旧代码上没能核对的；文件名、单独的标识和借用另一版辅助代码的，是和新代码对不上
UNCONFIRMED = re.compile(rf"(?!{CONTROL}: )([^:]+): (?!ran with the (?:old|new) version of )")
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


def discard(folder):
    # git 的对象都是只读的，Windows 不肯删只读文件
    for path in list(folder.rglob("*")) if folder.is_dir() else ():
        if path.is_file():
            path.chmod(0o600)
    shutil.rmtree(folder, ignore_errors=True)


def fetch_beside(folder, commit, source):
    """Download next to a folder and rename it when everything is there. Return what went wrong, or ""."""
    # 中途断网不能留下半份。每次都用新的文件夹：同时下载的互不影响，被强行结束的 git 留下的锁也不会挡住下一次
    partial = Path(tempfile.mkdtemp(prefix=f"{commit}.", dir=folder.parent))
    try:
        problem = download(commit, source, partial)
        if problem:
            return problem
        try:
            partial.rename(folder)
        except OSError:
            # 别人刚好先放好了
            if not (folder / "neriguard/cli.py").is_file():
                raise
        return ""
    finally:
        discard(partial)


def fetched(root, source=SOURCE):
    """Return the folder with the pinned version, and download it if it is not there yet."""
    commit = pinned(root)
    folder = root / "build/neriguard" / commit
    folder.parent.mkdir(parents=True, exist_ok=True)
    for pause in (*DOWNLOAD_PAUSES, 0):
        problem = "" if (folder / "neriguard/cli.py").is_file() else fetch_beside(folder, commit, source)
        if not problem:
            return folder
        if pause:
            print(f"guard_tool: NeriGuard could not be downloaded, trying again in {pause} seconds: {problem}", file=sys.stderr, flush=True)
            time.sleep(pause)
    raise RuntimeError(f"NeriGuard could not be downloaded in {len(DOWNLOAD_PAUSES) + 1} attempts: {problem}")


def interpreter():
    """Return a Python that NeriGuard runs on; the one of macOS is too old."""
    if sys.version_info >= (3, 11):
        return sys.executable
    for name in ("python3.14", "python3.13", "python3.12", "python3.11"):
        if shutil.which(name):
            return shutil.which(name)
    raise RuntimeError("NeriGuard needs Python 3.11 or newer")


def interruption(run):
    """Return why a run broke off, when the reason lies outside the code, or ""."""
    code = run["exit_code"]
    if code in UNFINISHED:
        return UNFINISHED[code]
    if code < 0 or code in KILLED:
        return "was killed"
    if not code or not run["problem"]:
        return ""
    log = Path(run["log"])
    lines = (log.read_text(encoding="utf-8", errors="replace") if log.is_file() else run["problem"]).splitlines()
    # 测试自己的输出里也会有网络错误，只看 Gradle 最后的说明；没有说明就是 Gradle 自己都没能启动
    explanation = "\n".join(lines[next((index for index, line in enumerate(lines) if FAILURE_START.search(line)), 0):])
    if NETWORK_FAILURE.search(explanation):
        return "lost the network"
    return "lost its process" if LOST_PROCESS.search(explanation) else ""


def unfinished(report):
    """Return what a comparison could not find out for reasons that are not in the code.

    NeriGuard only calls that not provable or not comparable, which looks like a pass.
    """
    if not report.is_file():
        return ["there is no report"]
    done = json.loads(report.read_text(encoding="utf-8"))
    refactoring = done["intent"] == "refactor"
    found = []
    for run in done["runs"]:
        reason = interruption(run) or (unanswered(run) if refactoring else "")
        if reason:
            found.append(f"{run['experiment']}: {run['tool']} {reason} (see {Path(run['log']).name})")
    if refactoring and not found:
        lists = (one["tests"] for one in done.get("evidence", ()) if one["kind"] == "incomparable")
        found = [f"{test[1]} failed and gave no result on the old code, so nobody knows whether the refactoring broke it"
                 for tests in lists for test in map(UNCONFIRMED.match, tests) if test]
    return found


def unanswered(run):
    """Return why a run of the old tests says nothing about a refactoring, or "". They are its only proof that the behavior is the same."""
    if run["experiment"] not in (OLD_TESTS, CONTROL):
        return ""
    # 不看退出码：测试被跳过或者没有报告时，Gradle 照样以 0 结束
    if run["experiment"] == CONTROL and not run["passed"] + run["failed"]:
        return "could not repeat the failed tests, so nobody knows whether the refactoring broke them"
    if run["skipped"] and not run["passed"] + run["failed"] + run["unusable"]:
        return "skipped every test"
    return run["problem"].partition("\n")[0]


def only_untried_tests_are_left(report):
    """Return the changed emulator or iOS tests that are the only possible proof of a fix, because its unit tests all pass on the old code too."""
    done = json.loads(report.read_text(encoding="utf-8")) if report.is_file() else {}
    evidence = {one["kind"]: one["tests"] for one in done.get("evidence", ())}
    # 有这两类时 NeriGuard 自己已经说了无法证明
    if done.get("regression_proof") != "unprovable" or {"unprovable", "unstable"} & evidence.keys():
        return []
    # 带着旧依赖跑的那一次名字更长。旧测试在新代码上通过说明不了修复
    passed = any(run["passed"] for run in done["runs"] if run["experiment"].startswith(NEW_TESTS))
    return evidence.get("not-run", []) if passed else []


def keep_logs(report, attempt):
    """Rename the logs of an attempt, because the next one writes files with the same names."""
    for run in json.loads(report.read_text(encoding="utf-8"))["runs"] if report.is_file() else ():
        log = Path(run["log"])
        if log.is_file():
            log.replace(log.with_name(f"attempt-{attempt}-{log.name}"))


def compare(root, start, target=None):
    """Run a comparison, and again while it breaks off for reasons outside the code. Return its exit code."""
    with tempfile.TemporaryDirectory() as folder:
        report = Path(folder) / "report.json"
        # 给了两次 --json 时后一个算数
        return compared(root, [*start, "--json", str(report)], report, target)


def compared(root, start, report, target):
    environment = {"NERIGUARD_BASE": "origin/master", **os.environ}
    in_ci = environment.get("GITHUB_ACTIONS") == "true"
    deadline = time.monotonic() + COMPARISON_SECONDS
    for attempt in range(1, COMPARISONS + 1):
        report.unlink(missing_ok=True)
        try:
            # 本机没有时限，也不能硬停：工作区里换过的文件要由它自己换回来
            code = subprocess.run(start, cwd=root, env=environment, timeout=deadline - time.monotonic() if in_ci else None).returncode
        except subprocess.TimeoutExpired:
            print("::warning title=Comparison broke off::There is no time left in this job", file=sys.stderr, flush=True)
            break
        # 没比完就退出时，上一次的报告留着
        if target and code in (0, 1) and report.is_file():
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(report, target)
        problems = unfinished(report) if code == 0 else []
        if not problems:
            untried = only_untried_tests_are_left(report) if code == 0 else []
            if untried:
                print(f"{'::warning title=Nobody has seen a test of this fix fail::' if in_ci else 'guard_tool: '}The changed unit tests also pass without "
                      f"the fix, and this job cannot run {', '.join(untried[:5])}. Say in the pull request where they failed on the old code.", file=sys.stderr, flush=True)
            return code
        for problem in problems:
            print(f"{'::warning title=Comparison broke off::' if in_ci else 'guard_tool: '}{problem}", file=sys.stderr, flush=True)
        pause = 30 * attempt
        if attempt == COMPARISONS or time.monotonic() + pause + ONE_COMPARISON_SECONDS > deadline:
            break
        print(f"guard_tool: comparing again (attempt {attempt + 1}/{COMPARISONS})", file=sys.stderr, flush=True)
        keep_logs(report, attempt)
        time.sleep(pause)
    print(("::error title=Old and new behavior were not compared::" if in_ci else "guard_tool: ")
          + f"The comparison did not finish (attempts: {attempt}), so nobody knows its result. When the network, a killed process or the time was "
          + ("the reason, rerun this job; it needs no new commit. The logs are in the artifact old-and-new-behavior." if in_ci else "the reason, run it again."),
          file=sys.stderr, flush=True)
    return 2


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
    options.add_argument("--plan", action="store_true")
    options.add_argument("-h", "--help", action="store_true")
    known = options.parse_known_args(arguments)[0]
    if arguments[:1] != ["verify"] or known.plan or known.help:
        return subprocess.run(start, cwd=root, env={"NERIGUARD_BASE": "origin/master", **os.environ}).returncode
    return compare(root, start, root / known.json if known.json else None)


if __name__ == "__main__":
    sys.exit(main())
