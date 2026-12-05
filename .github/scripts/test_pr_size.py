from contextlib import redirect_stdout
import importlib.util
import io
from pathlib import Path
import tempfile
import unittest


SCRIPT = Path(__file__).with_name("pr_size.py")
spec = importlib.util.spec_from_file_location("pr_size", SCRIPT)
pr_size = importlib.util.module_from_spec(spec)
spec.loader.exec_module(pr_size)


class PullRequestSizeTest(unittest.TestCase):
    def run_main(self, **values):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        summary = Path(directory.name) / "summary.md"
        environment = {"GITHUB_STEP_SUMMARY": str(summary), **values}
        output = io.StringIO()
        with redirect_stdout(output):
            code = pr_size.main(environment)
        return code, output.getvalue(), summary.read_text() if summary.exists() else ""

    def test_small_pull_request_has_no_warning(self):
        code, output, summary = self.run_main(PR_CHANGED_FILES="50", PR_ADDITIONS="1000", PR_DELETIONS="9")
        self.assertEqual(0, code)
        self.assertNotIn("::warning", output)
        self.assertEqual("", summary)

    def test_large_pull_request_warns_without_failing(self):
        code, output, summary = self.run_main(PR_CHANGED_FILES="173", PR_ADDITIONS="15000", PR_DELETIONS="20")
        self.assertEqual(0, code)
        self.assertIn("::warning title=Pull request size::", output)
        self.assertIn("173 changed files (advisory limit 50)", summary)
        self.assertIn("15000 added lines (advisory limit 1000)", summary)

    def test_either_limit_triggers_the_advice(self):
        self.assertIsNotNone(pr_size.advice(10, 1001, 0))
        self.assertIsNotNone(pr_size.advice(51, 10, 0))
        self.assertIsNone(pr_size.advice(50, 1000, 5000))

    def test_missing_event_values_are_skipped(self):
        code, output, summary = self.run_main(PR_CHANGED_FILES="", PR_ADDITIONS="1", PR_DELETIONS="1")
        self.assertEqual(0, code)
        self.assertIn("unavailable", output)
        self.assertEqual("", summary)


if __name__ == "__main__":
    unittest.main()
