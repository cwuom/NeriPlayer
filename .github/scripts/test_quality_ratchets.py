import importlib.util
import io
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch


SCRIPT = Path(__file__).with_name("quality_ratchets.py")
spec = importlib.util.spec_from_file_location("quality_ratchets", SCRIPT)
ratchets = importlib.util.module_from_spec(spec)
spec.loader.exec_module(ratchets)

CHECK = "tools_pub/quality/fake_ratchet.py"
# 假检查从工作树读违规清单，模拟真实 ratchet 的退出码和 stderr
FAKE_RATCHET = """import argparse, pathlib, sys
parser = argparse.ArgumentParser()
parser.add_argument("--root", type=pathlib.Path)
root = parser.parse_args().root
text = (root / "violations.txt").read_text()
if text.startswith("invalid"):
    print("inputs invalid", file=sys.stderr)
    sys.exit(2)
print(text, end="", file=sys.stderr)
sys.exit(1 if text.strip() else 0)
"""


class RatchetComparisonTest(unittest.TestCase):
    def test_line_numbers_do_not_count_as_new_violations(self):
        head = "app/Foo.kt:470: Foo() grew to 90 code lines, baseline 80\nSplit new long functions.\n"
        base = "app/Foo.kt:463: Foo() grew to 90 code lines, baseline 80\nSplit new long functions.\n"
        self.assertEqual(ratchets.introduced(head, base), set())

    def test_growing_an_existing_violation_is_new(self):
        head = "GlobalDownloadManager.extensionFiles grew to 41, budget 39\n"
        base = "GlobalDownloadManager.extensionFiles grew to 40, budget 39\n"
        self.assertEqual(ratchets.introduced(head, base), {head.strip()})


class BaseRelativeRatchetTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name) / "repo"
        (self.root / "tools_pub/quality").mkdir(parents=True)
        (self.root / CHECK).write_text(FAKE_RATCHET)
        self.git("init", "--quiet")
        self.git("config", "user.email", "ci@example.invalid")
        self.git("config", "user.name", "CI")
        patcher = patch.object(ratchets, "CHECKS", (CHECK,))
        patcher.start()
        self.addCleanup(patcher.stop)

    def git(self, *arguments):
        subprocess.run(["git", "-C", str(self.root), *arguments], check=True, capture_output=True)

    def commit(self, violations):
        (self.root / "violations.txt").write_text(violations)
        self.git("add", "-A")
        self.git("commit", "--quiet", "--allow-empty", "-m", "state")

    def run_main(self, base_ref="HEAD^1"):
        self.stdout, stderr = io.StringIO(), io.StringIO()
        arguments = ["--root", str(self.root)] + (["--base-ref", base_ref] if base_ref else [])
        with patch("sys.stdout", new=self.stdout), patch("sys.stderr", new=stderr):
            return ratchets.main(arguments)

    def test_clean_pull_request_passes_without_checking_the_base(self):
        self.commit("old violation\n")
        self.commit("")
        self.assertEqual(self.run_main(), 0)

    def test_violation_inherited_from_the_base_passes_with_a_warning(self):
        self.commit("Budget grew to 40, budget 39\n")
        self.commit("Budget grew to 40, budget 39\n")
        self.assertEqual(self.run_main(), 0)
        self.assertIn("already fails on the base branch", self.stdout.getvalue())
        self.assertNotIn("worktree", subprocess.run(["git", "-C", str(self.root), "worktree", "list"],
                                                    capture_output=True, text=True).stdout.split("\n", 1)[1])

    def test_new_or_worse_violation_fails(self):
        for base, head in [("", "Budget grew to 40, budget 39\n"),
                           ("Budget grew to 40, budget 39\n", "Budget grew to 41, budget 39\n"),
                           ("A\n", "A\nB\n")]:
            with self.subTest(head=head):
                self.commit(base)
                self.commit(head)
                self.assertEqual(self.run_main(), 1)
                self.assertIn("fails because of this pull request", self.stdout.getvalue())

    def test_push_builds_and_invalid_inputs_never_use_the_base(self):
        self.commit("Budget grew to 40, budget 39\n")
        self.commit("Budget grew to 40, budget 39\n")
        self.assertEqual(self.run_main(base_ref=None), 1)
        self.commit("invalid\n")
        self.commit("invalid\n")
        self.assertEqual(self.run_main(), 1)
        self.assertNotIn("base branch", self.stdout.getvalue())

    def test_check_missing_on_the_base_must_pass_on_its_own(self):
        (self.root / "violations.txt").write_text("")
        self.git("add", "violations.txt")
        self.git("commit", "--quiet", "-m", "base without the check")
        self.commit("New check fails\n")
        self.assertEqual(self.run_main(), 1)
        self.assertIn("is new in this pull request", self.stdout.getvalue())


if __name__ == "__main__":
    unittest.main()
