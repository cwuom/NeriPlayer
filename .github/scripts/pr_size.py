"""Advise splitting large pull requests; never fails the build."""

import os
from pathlib import Path
import sys


MAX_CHANGED_FILES = 50
MAX_ADDITIONS = 1000


def advice(changed_files, additions, deletions):
    reasons = []
    if changed_files > MAX_CHANGED_FILES:
        reasons.append(f"{changed_files} changed files (advisory limit {MAX_CHANGED_FILES})")
    if additions > MAX_ADDITIONS:
        reasons.append(f"{additions} added lines (advisory limit {MAX_ADDITIONS})")
    if not reasons:
        return None
    return (
        "### Pull request size\n\n"
        f"This pull request changes {changed_files} files (+{additions} / -{deletions}): "
        + "; ".join(reasons) + ".\n\n"
        "Consider splitting it into stacked pull requests that each keep one behavior change reviewable, "
        "for example contract and interface changes first, then implementation, then mechanical moves. "
        "See PR requirements in CONTRIBUTING.md.\n"
    )


def count(environment, name):
    value = environment.get(name, "").strip()
    return int(value) if value.isdigit() else None


def main(environment=None):
    environment = os.environ if environment is None else environment
    values = [count(environment, name) for name in ("PR_CHANGED_FILES", "PR_ADDITIONS", "PR_DELETIONS")]
    if None in values:
        print("Pull request size is unavailable; skipping the size advice")
        return 0
    message = advice(*values)
    if message is None:
        print(f"Pull request size is within the advisory limits: {values[0]} files, +{values[1]} lines")
        return 0
    print(f"::warning title=Pull request size::{message.splitlines()[2]}")
    summary = environment.get("GITHUB_STEP_SUMMARY")
    if summary:
        with Path(summary).open("a", encoding="utf-8") as output:
            output.write(message)
    return 0


if __name__ == "__main__":
    sys.exit(main())
