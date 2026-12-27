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
# 假检查从工作树读违规清单，模拟真实 ratchet 的退出码和 stderr；stdout: 开头的行写到 stdout，
# score: 开头的行按扫描器自己的口径（SHIFT）打分，用来模拟换了版本的扫描器
FAKE_RATCHET = """import argparse, pathlib, sys
SHIFT = 0.0
CRASH = False
parser = argparse.ArgumentParser()
parser.add_argument("--root", type=pathlib.Path)
root = parser.parse_args().root
text = (root / "violations.txt").read_text()
if text.startswith("invalid"):
    print("inputs invalid", file=sys.stderr)
    sys.exit(2)
if CRASH and "stdout:base" in text:
    print("cannot read the base tree", file=sys.stderr)
    sys.exit(2)
lines = text.splitlines(keepends=True)
errors = "".join(line for line in lines if not line.startswith(("stdout:", "score:")))
print("".join(line[len("stdout:"):] for line in lines if line.startswith("stdout:")), end="")
for line in lines:
    if line.startswith("score:"):
        print(f"Maintainability score: {float(line[len('score:'):]) + SHIFT:.2f} (target 90)")
print(errors, end="", file=sys.stderr)
sys.exit(1 if errors.strip() else 0)
"""
BELOW_FLOOR = "Maintainability score fell more than 0.20 below the floor 25.98\n"


class RatchetComparisonTest(unittest.TestCase):
    def test_line_numbers_do_not_count_as_new_violations(self):
        head = "app/Foo.kt:470: Foo() grew to 90 code lines, baseline 80\nSplit new long functions.\n"
        base = "app/Foo.kt:463: Foo() grew to 90 code lines, baseline 80\nSplit new long functions.\n"
        self.assertEqual(ratchets.introduced(head, base), set())

    def test_growing_an_existing_violation_is_new(self):
        head = "GlobalDownloadManager.extensionFiles grew to 41, budget 39\n"
        base = "GlobalDownloadManager.extensionFiles grew to 40, budget 39\n"
        self.assertEqual(ratchets.introduced(head, base), {head.strip()})

    def test_only_a_lower_score_counts_as_a_drop(self):
        base, low = "fileSize=73.2\nSize score: 25.70 (floor 30.00)\n", {"Size score"}
        self.assertEqual(ratchets.score_drops("Size score: 25.00 (floor 30.00)\n", base, low),
                         {"Size score fell from 25.70 to 25.00"})
        self.assertEqual(ratchets.score_drops("Size score: 25.70 (floor 30.00)\n", base, low), set())
        self.assertEqual(ratchets.score_drops("Size score: 26.10 (floor 30.00)\n", base, low), set())
        self.assertEqual(ratchets.score_drops("Size score: 25.00 (floor 30.00)\n", "", low), set())

    def test_scores_that_are_not_below_their_floor_may_move(self):
        base = "Size score: 25.70 (floor 30.00)\nSafety score: 80.00 (floor 79.00)\n"
        head = "Size score: 25.70 (floor 30.00)\nSafety score: 79.50 (floor 79.00)\n"
        self.assertEqual(ratchets.score_drops(head, base, {"Size score"}), set())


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

    def commit(self, violations, shift=0.0, crash=False):
        script = FAKE_RATCHET.replace("SHIFT = 0.0", f"SHIFT = {shift}").replace("CRASH = False", f"CRASH = {crash}")
        (self.root / CHECK).write_text(script)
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

    def test_score_below_the_floor_on_both_sides_must_not_fall_further(self):
        for head, expected in [("25.00", 1), ("25.70", 0), ("25.90", 0)]:
            with self.subTest(head=head):
                self.commit(f"stdout:Maintainability score: 25.70 (target 90)\n{BELOW_FLOOR}")
                self.commit(f"stdout:Maintainability score: {head} (target 90)\n{BELOW_FLOOR}")
                self.assertEqual(self.run_main(), expected)
                if expected:
                    self.assertIn("fell from 25.70 to 25.00", self.stdout.getvalue())
                else:
                    self.assertIn("already fails on the base branch", self.stdout.getvalue())

    def test_a_second_dimension_below_its_floor_is_new(self):
        size = "Size score fell more than 0.50 below the floor 92.00\n"
        self.commit(f"stdout:Size score: 90.00 (floor 92.00)\n{size}")
        self.commit(f"stdout:Size score: 90.00 (floor 92.00)\n{size}"
                    "Safety score fell more than 0.50 below the floor 77.00\n")
        self.assertEqual(self.run_main(), 1)
        self.assertIn("Safety score fell more than", self.stdout.getvalue())
        self.assertNotIn("  Size score fell more than", self.stdout.getvalue())

    def test_the_summary_only_holds_the_scores_of_the_pull_request(self):
        self.commit("Budget grew to 40, budget 39\n")
        self.commit("Budget grew to 40, budget 39\n")
        calls = []

        def run(root, check, *options):
            calls.append((root == self.root, options))
            return ratchets.run_check(root, check)

        with patch.object(ratchets, "SCORE_CHECK", CHECK), patch("sys.stdout"), patch("sys.stderr"):
            ratchets.main(["--root", str(self.root), "--base-ref", "HEAD^1", "--summary", "summary.md"], run=run)
        self.assertEqual([(True, ("--markdown", "summary.md")), (False, ())], calls)

    def test_scores_are_compared_with_the_pull_requests_scanner(self):
        # 同样的源码，PR 只改了扫描器口径：分差来自工具，不算 PR 回退
        self.commit(f"score:92.42\n{BELOW_FLOOR}")
        self.commit(f"score:92.42\n{BELOW_FLOOR}", shift=-0.02)
        self.assertEqual(self.run_main(), 0)
        self.assertIn("already fails on the base branch", self.stdout.getvalue())

    def test_scanner_change_cannot_hide_a_real_score_drop(self):
        # 源码变差 0.02，扫描器口径恰好抬高 0.02：两侧各用自己的工具会得到同分
        self.commit(f"score:92.42\n{BELOW_FLOOR}")
        self.commit(f"score:92.40\n{BELOW_FLOOR}", shift=0.02)
        self.assertEqual(self.run_main(), 1)
        self.assertIn("fell from 92.44 to 92.42", self.stdout.getvalue())

    def test_failed_rescan_of_the_base_fails_instead_of_passing(self):
        # 新工具读不了基线时拿不到分数，不能当成“分数没有下降”
        self.commit(f"stdout:base\nscore:25.70\n{BELOW_FLOOR}")
        self.commit(f"score:25.00\n{BELOW_FLOOR}", crash=True)
        self.assertEqual(self.run_main(), 1)
        self.assertIn("could not score the base branch", self.stdout.getvalue())

    def test_scores_above_the_floor_are_not_compared_for_other_inherited_violations(self):
        reexport = "app/Foo.kt:3: alias re-exports Manager.store\n"
        self.commit(f"stdout:Maintainability score: 93.26 (target 90)\n{reexport}")
        self.commit(f"stdout:Maintainability score: 93.25 (target 90)\n{reexport}")
        self.assertEqual(self.run_main(), 0)
        self.assertIn("already fails on the base branch", self.stdout.getvalue())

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
