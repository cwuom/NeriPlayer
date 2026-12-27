from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

from mutation_report import detected, read, render


SCRIPT = Path(__file__).with_name("mutation_report.py")
SOURCE = "package a.b\n\nfun f(x: Int) = x > 0\nfun g() = `odd name`()\n"


def mutation(status, line, mutator="NegateConditionalsMutator", source="F.kt"):
    return (f"<mutation status='{status}'><sourceFile>{source}</sourceFile><mutatedClass>a.b.FKt</mutatedClass>"
            f"<lineNumber>{line}</lineNumber><mutator>org.pitest.{mutator}</mutator></mutation>")


class MutationReportTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        (self.root / "a/b").mkdir(parents=True)
        (self.root / "a/b/F.kt").write_text(SOURCE, encoding="utf-8")
        self.xml = self.root / "mutations.xml"

    def write(self, *mutations):
        self.xml.write_text(f"<mutations>{''.join(mutations)}</mutations>", encoding="utf-8")

    def run_script(self, minimum):
        return subprocess.run(
            [sys.executable, "-B", SCRIPT, "--xml", self.xml, "--source-root", self.root, "--title", ":demo",
             "--output", self.root / "summary.md", "--minimum-detected", str(minimum)],
            capture_output=True, text=True, encoding="utf-8")

    def test_skips_inlined_library_code_generated_files_and_unusable_changes(self):
        self.write(mutation("KILLED", 3), mutation("SURVIVED", 5), mutation("SURVIVED", 3, source="Comparisons.kt"),
                   mutation("NON_VIABLE", 3), mutation("RUN_ERROR", 3))
        self.assertEqual([("a/b/F.kt", 3, "KILLED")], [(m.source, m.line, m.status) for m in read(self.xml, self.root)])

    def test_counts_timeouts_as_noticed_and_uncovered_lines_as_missed(self):
        self.write(mutation("KILLED", 3), mutation("TIMED_OUT", 3), mutation("SURVIVED", 3), mutation("NO_COVERAGE", 4))
        self.assertEqual(50, detected(read(self.xml, self.root)))

    def test_rounds_down_so_a_floor_is_not_met_early(self):
        self.write(mutation("KILLED", 3), mutation("KILLED", 3), mutation("SURVIVED", 3))
        self.assertEqual(66, detected(read(self.xml, self.root)))

    def test_lists_the_code_and_groups_repeated_changes(self):
        self.write(mutation("SURVIVED", 3), mutation("SURVIVED", 3), mutation("NO_COVERAGE", 4, "NewMutator"), mutation("KILLED", 3))
        summary = render(":demo", read(self.xml, self.root))
        self.assertIn("noticed 1 of 4 code changes (25%)", summary)
        self.assertIn("| F.kt | 4 | 3 |", summary)
        self.assertIn("- 3: negates a condition (2×): `fun f(x: Int) = x > 0`", summary)
        self.assertIn("- 4: NewMutator, no test runs this line: `fun g() = 'odd name'()`", summary)

    def test_fails_below_the_floor_and_still_writes_the_summary(self):
        self.write(mutation("KILLED", 3), mutation("SURVIVED", 3))
        self.assertEqual(0, self.run_script(50).returncode)
        failed = self.run_script(51)
        self.assertEqual(1, failed.returncode)
        self.assertIn(":demo noticed 50%, below the required 51%", failed.stderr)
        self.assertIn("negates a condition", (self.root / "summary.md").read_text(encoding="utf-8"))

    def test_fails_when_nothing_belongs_to_the_module(self):
        self.write(mutation("KILLED", 99))
        self.assertEqual(1, self.run_script(0).returncode)


if __name__ == "__main__":
    unittest.main()
