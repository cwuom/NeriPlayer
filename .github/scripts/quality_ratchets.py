"""Run the quality ratchets; on a pull request, fail only for violations the pull request introduces.

When the base branch already breaks a ratchet (for example after two pull requests merged in parallel),
every other pull request would otherwise stay red until someone fixes the base branch. With --base-ref,
a failing ratchet is rerun on the base commit, and the pull request passes it only if each of its
violations is already reported there unchanged. Invalid inputs (exit code 2) always fail.
"""

import argparse
from pathlib import Path
import re
import subprocess
import sys
import tempfile

CHECKS = (
    "tools_pub/quality/function_length.py",
    "tools_pub/quality/domain_dependency_budget.py",
    "tools_pub/quality/god_objects.py",
    "tools_pub/quality/module_graph.py",
    "tools_pub/quality/reflection_budget.py",
    "tools_pub/quality/maintainability_score.py",
)
# 行号随无关改动漂移，比较时只看文件、符号和数值
LINE_NUMBER = re.compile(r"(\.\w+):\d+:")
# 分数门禁的报错不带当前分数，基线和 PR 都跌破下限时报错相同，要另比 stdout 里的分数，防止继续下降
SCORE = re.compile(r"^(?P<name>[A-Z][\w ]* score): (?P<value>-?\d+(?:\.\d+)?)\b", re.MULTILINE)
# 只有两侧都已跌破下限时才比分数；分数仍在下限之上的小幅波动由分数门禁自己的容差决定
BELOW_FLOOR = re.compile(r" score fell more than \d+(?:\.\d+)? below the floor ")


def run_check(root: Path, check: str) -> tuple[int, str, str]:
    result = subprocess.run([sys.executable, "-B", str(root / check), "--root", str(root)],
                            cwd=root, capture_output=True, text=True)
    return result.returncode, result.stdout, result.stderr


def violations(stderr: str) -> set[str]:
    return {LINE_NUMBER.sub(r"\1:", line.strip()) for line in stderr.splitlines() if line.strip()}


def introduced(head_stderr: str, base_stderr: str) -> set[str]:
    return violations(head_stderr) - violations(base_stderr)


def scores(stdout: str) -> dict[str, float]:
    return {match["name"]: float(match["value"]) for match in SCORE.finditer(stdout)}


def below_floor(stderr: str) -> bool:
    return BELOW_FLOOR.search(stderr) is not None


def score_drops(head_stdout: str, base_stdout: str) -> set[str]:
    head, base = scores(head_stdout), scores(base_stdout)
    return {f"{name} fell from {base[name]:.2f} to {value:.2f}"
            for name, value in head.items() if name in base and value < base[name]}


def base_checkout(root: Path, base_ref: str, directory: Path) -> Path:
    subprocess.run(["git", "-C", str(root), "worktree", "add", "--detach", "--quiet", str(directory), base_ref],
                   check=True)
    return directory


def main(argv=None, run=run_check) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument("--base-ref", help="commit the pull request merges into; omit to require every ratchet")
    args = parser.parse_args(argv)
    failed = {}
    for check in CHECKS:
        code, stdout, stderr = run(args.root, check)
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
            for check, (_, head_stdout, head_stderr) in failed.items():
                if not (base / check).is_file():
                    print(f"::error::{check} is new in this pull request and fails", flush=True)
                    result = 1
                    continue
                base_code, base_stdout, base_stderr = run(base, check)
                if base_code == 1:
                    new = introduced(head_stderr, base_stderr)
                    if below_floor(head_stderr) and below_floor(base_stderr):
                        new |= score_drops(head_stdout, base_stdout)
                else:
                    new = violations(head_stderr)
                if new:
                    print(f"::error::{check} fails because of this pull request:", flush=True)
                    for line in sorted(new):
                        print(f"  {line}", flush=True)
                    result = 1
                else:
                    print(f"::warning title=Base branch breaks a quality ratchet::{check} already fails on the base "
                          "branch with the same violations; this pull request does not make it worse. "
                          "Fix the base branch separately.", flush=True)
        finally:
            subprocess.run(["git", "-C", str(args.root), "worktree", "remove", "--force", str(base)],
                           capture_output=True)
    return result


if __name__ == "__main__":
    sys.exit(main())
