from contextlib import redirect_stdout
import io
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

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

    def run_main(self, *arguments):
        with redirect_stdout(io.StringIO()) as printed:
            code = device_risks.main(["--root", str(self.root), "--config", str(self.root / "risks.json"), *arguments])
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
        (self.root / "modules/a/src/main/java/transport").mkdir()
        self.git("mv", "modules/a/src/main/java/usb/Volume.kt", "modules/a/src/main/java/transport/Volume.kt")
        self.git("commit", "-qm", "refactor: move (#15)")
        self.assertIn("(1: #15)", self.run_main()[1])

    def test_a_release_of_this_very_commit_leaves_nothing_to_compare(self):
        code, text = self.run_main("--base", "NeriPlayer-1.1")
        self.assertEqual(0, code)
        self.assertNotIn("needs a real phone", text)
        self.assertIn("There are no changes since `NeriPlayer-1.1`", text)

    def test_an_unknown_base_is_an_error(self):
        self.assertEqual(2, device_risks.main(["--root", str(self.root), "--base", "no-such-tag"]))

    def test_every_path_of_the_real_configuration_matches_a_source_of_this_repository(self):
        sources = subprocess.run(["git", "-C", str(ROOT), "ls-files"], check=True, capture_output=True, text=True).stdout.splitlines()
        shipped = [path for path in sources if "/src/main/" in path]
        for area in json.loads(device_risks.CONFIG.read_text(encoding="utf-8")):
            for pattern in area["paths"]:
                with self.subTest(area=area["area"], pattern=pattern):
                    self.assertTrue(any(device_risks.re.search(pattern, path) for path in shipped))


if __name__ == "__main__":
    unittest.main()
