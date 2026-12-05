import copy
import importlib.util
import json
from pathlib import Path
import subprocess
import unittest
from unittest.mock import patch


SCRIPT = Path(__file__).with_name("verify_release_gates.py")
gate = None
if SCRIPT.exists():
    spec = importlib.util.spec_from_file_location("verify_release_gates", SCRIPT)
    gate = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(gate)

SHA = "1" * 40
REPOSITORY = "cwuom/NeriPlayer"


class ReleaseGatesTest(unittest.TestCase):
    def setUp(self):
        self.assertIsNotNone(gate, "exact-SHA release gate implementation is missing")
        self.run = {"id": 42, "run_attempt": 2, "head_sha": SHA, "event": "push", "status": "completed",
                    "conclusion": "success", "head_repository": {"full_name": REPOSITORY},
                    "path": ".github/workflows/android_ci.yml"}
        self.job = {"id": 7, "run_id": 42, "head_sha": SHA, "run_attempt": 2,
                    "name": "Verify and publish APK", "status": "completed", "conclusion": "success"}

    def test_accepts_aggregate_success_for_the_exact_commit(self):
        self.assertEqual(gate.verify_run([self.run], [self.job], REPOSITORY, SHA), 42)

    def test_rejects_missing_or_wrong_sha_run(self):
        with self.assertRaises(ValueError):
            gate.select_run([], REPOSITORY, SHA)
        self.run["head_sha"] = "2" * 40
        with self.assertRaises(ValueError):
            gate.select_run([self.run], REPOSITORY, SHA)

    def test_rejects_pr_merge_workflow_foreign_repository_and_other_workflow(self):
        for overrides in [{"event": "pull_request"}, {"head_repository": {"full_name": "fork/NeriPlayer"}},
                          {"path": ".github/workflows/other.yml"}]:
            with self.subTest(overrides=overrides):
                run = dict(self.run, **overrides)
                with self.assertRaises(ValueError):
                    gate.select_run([run], REPOSITORY, SHA)

    def test_latest_run_must_pass_instead_of_falling_back_to_old_green_run(self):
        newer = dict(self.run, id=43, status="in_progress", conclusion=None)
        with self.assertRaises(ValueError):
            gate.select_run([self.run, newer], REPOSITORY, SHA)
        newer.update(status="completed", conclusion="failure")
        with self.assertRaises(ValueError):
            gate.select_run([self.run, newer], REPOSITORY, SHA)

    def test_aggregate_gate_must_execute_and_pass_in_the_latest_attempt(self):
        for jobs in [[], [dict(self.job, conclusion="skipped")], [dict(self.job, conclusion="failure")],
                     [dict(self.job, status="in_progress")], [dict(self.job, run_attempt=1)],
                     [dict(self.job, head_sha="2" * 40)], [dict(self.job, run_id=99)],
                     [self.job, copy.deepcopy(self.job)]]:
            with self.subTest(jobs=jobs), self.assertRaises(ValueError):
                gate.verify_run([self.run], jobs, REPOSITORY, SHA)

    def test_cli_fetches_exact_sha_runs_and_jobs_of_the_current_attempt_with_pagination(self):
        def api(arguments, **kwargs):
            self.assertEqual(arguments[:4], ["gh", "api", "--paginate", "--slurp"])
            if arguments[-1] == f"repos/{REPOSITORY}/actions/workflows/android_ci.yml/runs?head_sha={SHA}&per_page=100":
                response = [{"workflow_runs": []}, {"workflow_runs": [self.run]}]
            elif arguments[-1] == f"repos/{REPOSITORY}/actions/runs/42/attempts/2/jobs?per_page=100":
                job = {key: value for key, value in self.job.items() if key != "run_attempt"}
                response = [{"jobs": []}, {"jobs": [job]}]
            else:
                self.fail(f"Unexpected GitHub API read: {arguments}")
            return subprocess.CompletedProcess(arguments, 0, stdout=json.dumps(response))

        with patch.object(gate.subprocess, "run", side_effect=api), patch(
            "sys.argv", [str(SCRIPT), "--repository", REPOSITORY, "--sha", SHA]
        ):
            self.assertEqual(gate.main(), 0)

    @patch.object(gate.time, "sleep")
    def test_api_failure_or_malformed_payload_cannot_approve_release(self, _sleep):
        for response in ["not json", "{}", "[]", '[{"workflow_runs": null}]', '[{"workflow_runs": [null]}]']:
            with self.subTest(response=response), patch.object(gate.subprocess, "run", return_value=
                    subprocess.CompletedProcess(["gh"], 0, stdout=response)), patch(
                    "sys.argv", [str(SCRIPT), "--repository", REPOSITORY, "--sha", SHA]):
                self.assertEqual(gate.main(), 1)
        with patch.object(gate.subprocess, "run", side_effect=subprocess.CalledProcessError(1, ["gh"])), patch(
            "sys.argv", [str(SCRIPT), "--repository", REPOSITORY, "--sha", SHA]
        ):
            self.assertEqual(gate.main(), 1)

    def runs_api(self, *responses, jobs=None):
        """Serve successive run listings, then the gate job for whichever run was selected."""
        listings = iter(responses)
        reads = []

        def api(arguments, **kwargs):
            reads.append(arguments[-1])
            if "/jobs?" in arguments[-1]:
                return subprocess.CompletedProcess(arguments, 0, stdout=json.dumps([{"jobs": jobs or [self.job]}]))
            response = next(listings)
            if isinstance(response, Exception):
                raise response
            return subprocess.CompletedProcess(arguments, 0, stdout=json.dumps([{"workflow_runs": response}]))
        return api, reads

    def main_with(self, api, *extra):
        sleeps = []
        with patch.object(gate.subprocess, "run", side_effect=api), patch.object(gate.time, "sleep", sleeps.append), \
                patch("sys.argv", [str(SCRIPT), "--repository", REPOSITORY, "--sha", SHA, *extra]):
            return gate.main(), sleeps

    def test_waits_for_a_running_ci_run_and_then_requires_its_gate(self):
        running = dict(self.run, status="in_progress", conclusion=None)
        api, reads = self.runs_api([running], [running], [self.run])
        self.assertEqual(self.main_with(api, "--wait-minutes", "10"), (0, [60, 60]))
        self.assertEqual(sum("/runs?" in read for read in reads), 3)

    def test_waiting_stops_at_a_failed_run_or_the_deadline(self):
        failed = dict(self.run, conclusion="failure")
        api, _ = self.runs_api([dict(self.run, status="queued", conclusion=None)], [failed])
        self.assertEqual(self.main_with(api, "--wait-minutes", "10"), (1, [60]))
        running = dict(self.run, status="in_progress", conclusion=None)
        api, _ = self.runs_api(*[[running]] * 3)
        with patch.object(gate.time, "monotonic", side_effect=[0, 0, 61, 122]):
            self.assertEqual(self.main_with(api, "--wait-minutes", "2"), (1, [60]))
        api, _ = self.runs_api([running])
        self.assertEqual(self.main_with(api), (1, []), "without --wait-minutes a running CI still blocks")

    def test_transient_api_errors_are_retried_but_not_forever(self):
        api, _ = self.runs_api(subprocess.CalledProcessError(1, ["gh"]), [self.run])
        self.assertEqual(self.main_with(api), (0, [gate.API_RETRY_SECONDS]))
        api, _ = self.runs_api(*[subprocess.CalledProcessError(1, ["gh"])] * gate.API_ATTEMPTS)
        self.assertEqual(self.main_with(api), (1, [gate.API_RETRY_SECONDS] * (gate.API_ATTEMPTS - 1)))


if __name__ == "__main__":
    unittest.main()
