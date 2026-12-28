"""Run the quality ratchets; on a pull request, fail only for violations the pull request introduces.

When the base branch already breaks a ratchet (for example after two pull requests merged in parallel),
every other pull request would otherwise stay red until someone fixes the base branch. With --base-ref,
a failing ratchet is rerun on the base commit, and the pull request passes it only if each of its
violations is already reported there unchanged. Invalid inputs (exit code 2) always fail. When a dimension
of the maintainability score is below its floor on both sides, the base is scored again with the pull
request's quality tools and scoring parameters, and a lower pull request score of that dimension fails.
"""

import argparse
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile

SCORE_CHECK = "tools_pub/quality/maintainability_score.py"
CHECKS = (
    "tools_pub/quality/function_length.py",
    "tools_pub/quality/domain_dependency_budget.py",
    "tools_pub/quality/god_objects.py",
    "tools_pub/quality/module_graph.py",
    "tools_pub/quality/reflection_budget.py",
    SCORE_CHECK,
)
# 行号随无关改动漂移，比较时只看文件、符号和数值
LINE_NUMBER = re.compile(r"(\.\w+):\d+:")
# 分数门禁的报错不带当前分数，基线和 PR 都跌破下限时报错相同，要另比 stdout 里的分数，防止继续下降
SCORE = re.compile(r"^(?P<name>[A-Z][\w ]* score): (?P<value>-?\d+(?:\.\d+)?)\b", re.MULTILINE)
# 只有两侧都已跌破下限时才比分数；分数仍在下限之上的小幅波动由分数门禁自己的容差决定
BELOW_FLOOR = re.compile(r"^(?P<name>[A-Z][\w ]* score) fell more than \d+(?:\.\d+)? below the floor ", re.MULTILINE)
QUALITY_TOOLS = Path("tools_pub/quality")
SCORING_PARAMETERS = Path("config/quality/maintainability.json")


def run_check(root: Path, check: str, *options: str) -> tuple[int, str, str]:
    result = subprocess.run([sys.executable, "-B", str(root / check), "--root", str(root), *options],
                            cwd=root, capture_output=True, text=True)
    return result.returncode, result.stdout, result.stderr


def violations(stderr: str) -> set[str]:
    return {LINE_NUMBER.sub(r"\1:", line.strip()) for line in stderr.splitlines() if line.strip()}


def introduced(head_stderr: str, base_stderr: str) -> set[str]:
    return violations(head_stderr) - violations(base_stderr)


def scores(stdout: str) -> dict[str, float]:
    return {match["name"]: float(match["value"]) for match in SCORE.finditer(stdout)}


def below_floor(stderr: str) -> set[str]:
    return {match["name"] for match in BELOW_FLOOR.finditer(stderr)}


def score_drops(head_stdout: str, base_stdout: str, names: set[str]) -> set[str]:
    head, base = scores(head_stdout), scores(base_stdout)
    return {f"{name} fell from {base[name]:.2f} to {head[name]:.2f}"
            for name in names if name in head and name in base and head[name] < base[name]}


def use_pull_request_scale(root: Path, base: Path) -> None:
    """Make the base checkout score with the pull request's quality tools and scoring parameters.

    Each side's own scanner may count differently; comparing those scores would blame a scanner fix on the
    pull request or let a scanner change hide a real drop. The base keeps its own sources and registrations.
    """
    shutil.rmtree(base / QUALITY_TOOLS, ignore_errors=True)
    shutil.copytree(root / QUALITY_TOOLS, base / QUALITY_TOOLS)
    if (root / SCORING_PARAMETERS).is_file():
        shutil.copyfile(root / SCORING_PARAMETERS, base / SCORING_PARAMETERS)


def report(check: str, new: set[str]) -> int:
    if new:
        print(f"::error::{check} fails because of this pull request:", flush=True)
        for line in sorted(new):
            print(f"  {line}", flush=True)
        return 1
    print(f"::warning title=Base branch breaks a quality ratchet::{check} already fails on the base "
          "branch with the same violations; this pull request does not make it worse. "
          "Fix the base branch separately.", flush=True)
    return 0


def base_checkout(root: Path, base_ref: str, directory: Path) -> Path:
    subprocess.run(["git", "-C", str(root), "worktree", "add", "--detach", "--quiet", str(directory), base_ref],
                   check=True)
    return directory


def main(argv=None, run=run_check) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument("--base-ref", help="commit the pull request merges into; omit to require every ratchet")
    parser.add_argument("--summary", help="file that receives the maintainability scores as Markdown")
    args = parser.parse_args(argv)
    failed = {}
    options = {SCORE_CHECK: ("--markdown", args.summary)} if args.summary else {}
    # 每个检查都是独立的只读进程，一起跑；输出仍按固定顺序打印
    with ThreadPoolExecutor(max_workers=len(CHECKS)) as pool:
        results = list(pool.map(lambda check: run(args.root, check, *options.get(check, ())), CHECKS))
    for check, (code, stdout, stderr) in zip(CHECKS, results):
        sys.stdout.write(stdout)
        sys.stderr.write(stderr)
        if code:
            failed[check] = code, stdout, stderr
    if not failed:
        return 0
    if not args.base_ref or any(code != 1 for code, _, _ in failed.values()):
        return 1
    result = 0
    with tempfile.TemporaryDirectory() as temporary:
        base = Path(temporary) / "base"
        try:
            base_checkout(args.root, args.base_ref, base)
            rescored = []
            for check, (_, head_stdout, head_stderr) in failed.items():
                if not (base / check).is_file():
                    print(f"::error::{check} is new in this pull request and fails", flush=True)
                    result = 1
                    continue
                base_code, _, base_stderr = run(base, check)
                if base_code != 1:
                    result |= report(check, violations(head_stderr))
                elif below_floor(head_stderr) & below_floor(base_stderr):
                    rescored.append((check, head_stdout, introduced(head_stderr, base_stderr),
                                     below_floor(head_stderr) & below_floor(base_stderr)))
                else:
                    result |= report(check, introduced(head_stderr, base_stderr))
            if rescored:
                # 换工具会影响后续检查，所以放在所有基线检查之后
                use_pull_request_scale(args.root, base)
                for check, head_stdout, new, low in rescored:
                    code, base_stdout, base_stderr = run(base, check)
                    # 重算失败就拿不到可比的分数，不能当成“分数没有下降”
                    if code not in (0, 1) or not low <= set(scores(base_stdout)):
                        print(f"::error::{check} could not score the base branch with this pull request's "
                              f"quality tools (exit code {code}):", flush=True)
                        for line in base_stderr.splitlines():
                            print(f"  {line}", flush=True)
                        result = 1
                        continue
                    result |= report(check, new | score_drops(head_stdout, base_stdout, low))
        finally:
            subprocess.run(["git", "-C", str(args.root), "worktree", "remove", "--force", str(base)],
                           capture_output=True)
    return result


if __name__ == "__main__":
    sys.exit(main())
