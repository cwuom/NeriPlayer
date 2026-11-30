"""require a completed Android CI run and its aggregate gate for the exact release SHA"""

import argparse
import json
import re
import subprocess
import sys


def select_run(runs: list[dict], repository: str, sha: str) -> dict:
    candidates = [run for run in runs if run.get("head_sha") == sha
                  and run.get("event") in {"push", "workflow_dispatch"}
                  and run.get("head_repository", {}).get("full_name") == repository
                  and run.get("path") == ".github/workflows/android_ci.yml"]
    if not candidates:
        raise ValueError(f"No Android CI run for exact SHA {sha}; run Android CI on this ref before publishing")
    latest = max(candidates, key=lambda run: run["id"])
    if latest.get("status") != "completed" or latest.get("conclusion") != "success":
        raise ValueError(f"Latest Android CI run {latest['id']} for {sha} has not completed successfully")
    return latest


def verify_run(runs: list[dict], jobs: list[dict], repository: str, sha: str) -> int:
    run = select_run(runs, repository, sha)
    gates = [job for job in jobs if job.get("name") == "Verify and publish APK"]
    if len(gates) != 1:
        raise ValueError("Android CI must contain exactly one aggregate verification gate")
    gate = gates[0]
    if (gate.get("head_sha") != sha or gate.get("run_id") != run["id"]
            or gate.get("run_attempt", run["run_attempt"]) != run["run_attempt"]
            or gate.get("status") != "completed" or gate.get("conclusion") != "success"):
        raise ValueError("Android CI aggregate gate did not pass for the exact SHA and latest attempt")
    return run["id"]


def api_items(endpoint: str, key: str) -> list[dict]:
    response = subprocess.run(["gh", "api", "--paginate", "--slurp", endpoint], check=True,
                              capture_output=True, text=True)
    pages = json.loads(response.stdout)
    if (not isinstance(pages, list) or not pages
            or any(not isinstance(page, dict) or not isinstance(page.get(key), list) for page in pages)):
        raise ValueError(f"Unexpected GitHub API response for {key}")
    values = [value for page in pages for value in page[key]]
    if any(not isinstance(value, dict) for value in values):
        raise ValueError(f"Invalid GitHub API item for {key}")
    return values


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repository", required=True)
    parser.add_argument("--sha", required=True)
    args = parser.parse_args()
    if not re.fullmatch(r"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+", args.repository) or not re.fullmatch(
        r"[0-9a-f]{40}|[0-9a-f]{64}", args.sha
    ):
        parser.error("repository and SHA must be complete, safe identifiers")
    try:
        runs = api_items(f"repos/{args.repository}/actions/workflows/android_ci.yml/runs?head_sha={args.sha}&per_page=100",
                         "workflow_runs")
        run = select_run(runs, args.repository, args.sha)
        jobs = api_items(f"repos/{args.repository}/actions/runs/{run['id']}/attempts/{run['run_attempt']}/jobs?per_page=100",
                         "jobs")
        verify_run(runs, jobs, args.repository, args.sha)
        print(f"Verified Android CI run {run['id']}, attempt {run['run_attempt']}, exact SHA {args.sha}")
    except (OSError, ValueError, KeyError, TypeError, subprocess.CalledProcessError) as failure:
        print(f"Release verification failed: {failure}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
