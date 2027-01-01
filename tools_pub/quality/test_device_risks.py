from contextlib import redirect_stdout
import io
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import device_risks


ROOT = Path(__file__).resolve().parents[2]


class DeviceRisksTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.git("init", "-q")
        self.commit("start", {"risks.json": json.dumps(
            [{"area": "USB DAC", "paths": ["/usb/"], "try": "Plug one in"}, {"area": "Sync", "paths": ["^modules/sync/"], "try": "Sync"}])})
        self.git("tag", "NeriPlayer-1.1")
        self.git("tag", "nightly-2")
        self.release = "NeriPlayer-1.1"

    def git(self, *arguments):
        # 不读本机的 git 设置：开了标签签名的电脑会在这里停下来
        environment = dict(os.environ, GIT_CONFIG_GLOBAL=os.devnull, GIT_CONFIG_SYSTEM=os.devnull)
        subprocess.run(["git", "-C", str(self.root), "-c", "user.name=t", "-c", "user.email=t@example.org", *arguments],
                       check=True, capture_output=True, env=environment)

    def commit(self, title, files):
        for path, text in files.items():
            (self.root / path).parent.mkdir(parents=True, exist_ok=True)
            (self.root / path).write_text(text, encoding="utf-8")
        self.git("add", "-A")
        self.git("commit", "-qm", title)

    def run_main(self, *arguments, published="2026-12-24T20:00:00Z", runs=()):
        """`runs` holds the Android CI runs of the commit: (status, jobs), as GitHub describes them."""
        def github(*words):
            if words[:2] == ("release", "list"):
                return json.dumps([{"tagName": "asr-model-9", "publishedAt": "2026-12-26T00:00:00Z"},
                                   {"tagName": self.release, "publishedAt": published}])
            if words[1].endswith("per_page=20"):
                return json.dumps({"workflow_runs": [{"id": number, "status": status} for number, (status, _) in enumerate(runs)]})
            return json.dumps({"jobs": runs[int(words[1].split("/runs/")[1].split("/")[0])][1]})

        with redirect_stdout(io.StringIO()) as printed:
            code = device_risks.main(["--root", str(self.root), "--config", str(self.root / "risks.json"), *arguments], github=github)
        return code, printed.getvalue()

    def test_every_touched_area_is_listed_with_its_pull_requests_since_the_last_release(self):
        self.commit("fix(usb): volume (#12)", {"modules/a/src/main/java/usb/Volume.kt": "1"})
        self.git("tag", "nightly-3")
        self.commit("feat(usb): names (#13)", {"modules/a/src/main/java/usb/Name of it.kt": "1"})
        code, text = self.run_main()
        self.assertEqual(0, code)
        self.assertIn("since `NeriPlayer-1.1`", text)
        self.assertIn("**USB DAC** — Plug one in (2: #13, #12)", text)
        self.assertNotIn("Sync", text)

    def test_tests_and_documents_need_no_phone(self):
        self.commit("test: more (#14)", {"modules/a/src/test/java/usb/VolumeTest.kt": "1", "docs/usb/README.md": "1"})
        self.assertIn("Nothing since", self.run_main()[1])

    def test_a_file_that_leaves_an_area_still_counts(self):
        self.commit("feat: a source", {"modules/a/src/main/java/usb/Volume.kt": "class Volume\n" * 20})
        self.git("tag", "NeriPlayer-1.2")
        self.release = "NeriPlayer-1.2"
        (self.root / "modules/a/src/main/java/transport").mkdir()
        self.git("mv", "modules/a/src/main/java/usb/Volume.kt", "modules/a/src/main/java/transport/Volume.kt")
        self.git("commit", "-qm", "refactor: move (#15)")
        self.assertIn("(1: #15)", self.run_main()[1])

    def test_one_pull_request_is_listed_without_its_history(self):
        self.commit("one", {"modules/a/src/main/java/usb/Volume.kt": "1"})
        self.commit("two", {"ios/app/NeriPlayer/usb/Dac.swift": "1", "modules/sync/src/test/java/A.kt": "1"})
        code, text = self.run_main("--base", "NeriPlayer-1.1", "--title", "fix(usb): volume")
        self.assertEqual((0, "## Try on a real phone\n\n- [ ] **USB DAC** — Plug one in\n"), (code, text.rstrip() + "\n"))

    def test_a_pull_request_that_needs_no_phone_says_so(self):
        self.commit("docs", {"docs/usb/README.md": "1", "ios/app/NeriPlayerTests/usb/DacTests.swift": "1"})
        self.assertIn("touches none of the parts", self.run_main("--base", "NeriPlayer-1.1", "--title", "docs: more")[1])

    def test_a_release_of_this_very_commit_leaves_nothing_to_compare(self):
        code, text = self.run_main("--base", "NeriPlayer-1.1")
        self.assertEqual(0, code)
        self.assertNotIn("needs a real phone", text)
        self.assertIn("There are no changes since `NeriPlayer-1.1`", text)

    def test_a_tag_that_was_never_published_is_not_the_last_release(self):
        self.commit("fix(usb): volume (#12)", {"modules/a/src/main/java/usb/Volume.kt": "1"})
        self.git("tag", "NeriPlayer-1.2-test")
        self.assertIn("since `NeriPlayer-1.1`", self.run_main()[1])

    def test_a_release_that_this_copy_does_not_know_is_fetched(self):
        with tempfile.TemporaryDirectory() as fork:
            subprocess.run(["git", "clone", "-q", "--no-tags", str(self.root), fork], check=True, capture_output=True)
            original, self.root = self.root, Path(fork)
            self.commit("fix(usb): volume (#12)", {"modules/a/src/main/java/usb/Volume.kt": "1"})
            with patch.object(device_risks, "SOURCE", str(original)):
                code, text = self.run_main()
        self.assertEqual((0, True), (code, "since `NeriPlayer-1.1`" in text and "#12" in text))

    def test_changes_that_only_the_release_has_are_listed_too(self):
        self.git("checkout", "-qb", "hotfix")
        self.commit("fix(usb): hotfix (#16)", {"modules/a/src/main/java/usb/Volume.kt": "1"})
        self.git("tag", "NeriPlayer-1.2")
        self.git("checkout", "-q", "-")
        self.git("checkout", "-qb", "other", "NeriPlayer-1.1")
        self.commit("docs: more", {"README.md": "1"})
        self.release = "NeriPlayer-1.2"
        text = self.run_main()[1]
        self.assertIn("(1: #16)", text)
        self.assertIn("1 change of `NeriPlayer-1.2` is missing in this build", text)

    def test_an_update_that_the_checks_did_not_try_is_listed(self):
        def job(status, *steps):
            return {"name": device_risks.UPDATE_JOB, "status": status, "steps": [
                {"name": name, "conclusion": conclusion, "started_at": at} for name, conclusion, at in steps]}

        pick, update = device_risks.PICK_STEP, device_risks.UPDATE_STEP
        good = job("completed", (pick, "success", "2026-12-25T08:00:00Z"), (update, "success", "2026-12-25T08:01:00Z"))
        failed = job("completed", (pick, "success", "2026-12-25T08:00:00Z"), (update, "failure", "2026-12-25T08:01:00Z"))
        self.commit("docs: more", {"README.md": "1"})
        for runs, published, listed in (
                ([("completed", [good])], "2026-12-24T20:00:00Z", False),
                ([("completed", [good])], "2026-12-25T09:00:00Z", True),
                ([("completed", [failed]), ("completed", [good])], "2026-12-24T20:00:00Z", False),
                ([("completed", [failed])], "2026-12-24T20:00:00Z", True),
                ([("completed", [job("completed", ("Start the release package twice", "success", "2026-12-25T08:00:00Z"))])], "2026-12-24T20:00:00Z", True),
                ([("completed", [])], "2026-12-24T20:00:00Z", True),
                ([], "2026-12-24T20:00:00Z", True),
                ([("in_progress", [job("in_progress", (pick, None, None))])], "2026-12-25T09:00:00Z", False),
                ([("in_progress", [job("in_progress", (pick, "success", "2026-12-25T08:00:00Z"), (update, None, "2026-12-25T08:01:00Z"))])],
                 "2026-12-25T09:00:00Z", True),
                ([("in_progress", [job("in_progress", (pick, "success", "2026-12-25T08:00:00Z"), (update, None, None))])],
                 "2026-12-24T20:00:00Z", False),
                ([("in_progress", [job("in_progress", (pick, None, "2026-12-25T08:00:00Z"))])], "2026-12-25T09:00:00Z", True),
                ([("in_progress", [job("in_progress", (pick, "failure", "2026-12-25T08:00:00Z"))])], "2026-12-24T20:00:00Z", True),
                ([("in_progress", [job("in_progress", (pick, "success", "2026-12-25T08:00:00Z"))]), ("queued", [])],
                 "2026-12-25T09:00:00Z", False),
                ([("in_progress", [])], "2026-12-25T09:00:00Z", False)):
            with self.subTest(runs=runs, published=published):
                code, text = self.run_main("--update-check", published=published, runs=runs)
                self.assertEqual((0, listed), (code, "**Update from NeriPlayer-1.1**" in text), text)

    def test_the_names_of_the_update_check_are_those_of_the_workflow(self):
        workflow = (ROOT / ".github/workflows/android_ci.yml").read_text(encoding="utf-8")
        for name in (device_risks.UPDATE_JOB, device_risks.PICK_STEP, device_risks.UPDATE_STEP):
            self.assertEqual(1, workflow.count(f"name: {name}\n"), name)

    def test_an_unknown_base_is_an_error(self):
        self.assertEqual(2, device_risks.main(["--root", str(self.root), "--base", "no-such-tag"]))

    def test_every_path_of_the_real_configuration_matches_a_source_of_this_repository(self):
        sources = subprocess.run(["git", "-C", str(ROOT), "ls-files"], check=True, capture_output=True, text=True).stdout.splitlines()
        shipped = [path for path in sources if device_risks.SHIPPED.search(path)]
        for area in json.loads(device_risks.CONFIG.read_text(encoding="utf-8")):
            for pattern in area["paths"]:
                with self.subTest(area=area["area"], pattern=pattern):
                    self.assertTrue(any(device_risks.re.search(pattern, path) for path in shipped))


if __name__ == "__main__":
    unittest.main()
