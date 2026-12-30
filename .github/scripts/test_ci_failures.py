import importlib.util
import io
import json
from pathlib import Path
import sys
import tempfile
import time
import unittest
from contextlib import redirect_stderr, redirect_stdout
from unittest.mock import patch


SCRIPT = Path(__file__).with_name("ci_failures.py")
spec = importlib.util.spec_from_file_location("ci_failures", SCRIPT)
failures = importlib.util.module_from_spec(spec)
sys.modules["ci_failures"] = failures
spec.loader.exec_module(failures)

LOG = """\
2026-12-26T10:00:00.1234567Z > Task :local:compileDebugKotlin FAILED
2026-12-26T10:00:00.1234567Z e: file:///home/runner/work/NeriPlayer/NeriPlayer/modules/local/src/main/java/A.kt:12:5 Unresolved reference 'b'.
> Task :verifyFunctionLength FAILED
app/src/main/java/B.kt: longFunction has 140 lines, the limit is 120
> Task :app:lintDebug FAILED
/home/runner/work/NeriPlayer/NeriPlayer/app/src/main/java/C.kt:7: Error: Call requires API level 31 [NewApi]
FAIL moe/ouom/neriplayer/data/Queue.kt:30 moe.ouom.neriplayer.data.Queue#next(I)I CRAP=42.0
* What went wrong:
Execution failed for task ':verifyFunctionLength'.
> Process finished with exit value 1
Execution failed for task ':local:compileDebugKotlin'.
"""
REPORT = """<testsuite>
<testcase name="next song" classname="moe.ouom.neriplayer.data.QueueTest">
<failure message="expected:&lt;1&gt; but was:&lt;2&gt;" type="java.lang.AssertionError">java.lang.AssertionError
	at org.junit.Assert.fail(Assert.java:89)
	at moe.ouom.neriplayer.data.QueueTest.next song(QueueTest.kt:21)</failure></testcase>
<testcase name="races" classname="moe.ouom.neriplayer.data.QueueTest"><failure message="late" type="E">E</failure></testcase>
<testcase name="races" classname="moe.ouom.neriplayer.data.QueueTest"/>
<testcase name="fine" classname="moe.ouom.neriplayer.data.QueueTest"/>
</testsuite>"""


class FailuresTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name).resolve()
        source = self.root / "modules/local/src"
        for path in ("main/java/moe/ouom/neriplayer/data/Queue.kt", "test/java/moe/ouom/neriplayer/data/QueueTest.kt"):
            (source / path).parent.mkdir(parents=True)
            (source / path).write_text("", encoding="utf-8")

    def report(self, text, task="testDebugUnitTest"):
        path = self.root / f"modules/local/build/test-results/{task}/TEST-QueueTest.xml"
        path.parent.mkdir(parents=True)
        path.write_text(text, encoding="utf-8")

    def test_every_kind_of_failure_is_found_in_one_log(self):
        found = failures.from_log(LOG, self.root)
        found += failures.unexplained(LOG, found)
        gate = next(failure for failure in found if failure.kind == "gate")
        found = {(failure.kind, failure.file, failure.line) for failure in found}
        self.assertEqual({
            ("compile", "modules/local/src/main/java/A.kt", 12),
            ("lint", "app/src/main/java/C.kt", 7),
            ("crap", "modules/local/src/main/java/moe/ouom/neriplayer/data/Queue.kt", 30),
            ("gate", "", 0),
        }, found)
        self.assertIn("longFunction has 140 lines", gate.text)

    def test_a_test_that_passed_on_the_second_try_is_reported_as_unstable(self):
        self.report(REPORT)
        self.assertEqual([("test", "QueueTest.next song", 21, "expected:<1> but was:<2>"), ("flaky", "QueueTest.races", 0, "late")],
                         [(failure.kind, failure.name, failure.line, failure.text) for failure in failures.from_reports(self.root)])

    def test_a_failed_test_on_apple_is_named_once_with_its_file(self):
        source = self.root / "ios/core/src/appleTest/kotlin/moe/ouom/neriplayer/kmp/ShaderTest.kt"
        results = self.root / "ios/core/build/test-results/macosArm64Test"
        for path in (source.parent, results):
            path.mkdir(parents=True)
        source.write_text("", encoding="utf-8")
        (results / "TEST-ShaderTest.xml").write_text(
            '<testsuite><testcase name="draws[macosArm64]" classname="macosArm64Test.moe.ouom.neriplayer.kmp.ShaderTest">'
            '<failure message="expected 1, was 2" type="kotlin.AssertionError">kotlin.AssertionError</failure></testcase></testsuite>',
            encoding="utf-8")
        log = ("> Task :core:macosArm64Test FAILED\n\nmoe.ouom.neriplayer.kmp.ShaderTest.draws[macosArm64] FAILED\n    kotlin.AssertionError at :0\n\n"
               "* What went wrong:\nExecution failed for task ':core:macosArm64Test'.\n> There were failing tests. See the report\n")
        found = failures.from_reports(self.root)
        self.assertEqual([(source.relative_to(self.root).as_posix(), "ShaderTest.draws[macosArm64]", "expected 1, was 2")],
                         [(one.file, one.name, one.text) for one in found + failures.unexplained(log, found)])

    def test_the_console_is_used_when_there_is_no_report(self):
        console = "QueueTest > next song FAILED\n    java.lang.AssertionError: expected:<1> at QueueTest.kt:21\n"
        found = failures.from_console(console)
        self.assertEqual([("QueueTest.next song", "QueueTest.kt", 21)],
                         [(failure.name, failure.file, failure.line) for failure in found])

    def collect(self, log):
        path, output = self.root / "gradle.log", self.root / "failures.json"
        path.write_text(log, encoding="utf-8")
        with redirect_stdout(io.StringIO()):
            failures.main(["--root", str(self.root), "--log", str(path), "--output", str(output)])
        return [(failure["kind"], failure["name"], failure["text"]) for failure in json.loads(output.read_text(encoding="utf-8"))]

    def test_a_report_of_one_module_does_not_hide_failures_of_another(self):
        self.report(REPORT)
        found = self.collect("OtherTest > waits FAILED\n    java.lang.AssertionError: late at OtherTest.kt:9\nQueueTest > next song FAILED\n")
        self.assertEqual(["QueueTest.next song", "QueueTest.races", "OtherTest.waits"], [name for _, name, _ in found])

    def test_a_killed_test_process_is_listed_with_its_reason(self):
        self.report(REPORT)
        found = self.collect("""* What went wrong:
Execution failed for task ':playback:runtime:testDebugUnitTest'.
> Process 'Gradle Test Executor 4' finished with non-zero exit value 137

* What went wrong:
Execution failed for task ':local:testDebugUnitTest'.
> There were failing tests.
""")
        self.assertEqual([("gate", ":playback:runtime:testDebugUnitTest",
                           "> Process 'Gradle Test Executor 4' finished with non-zero exit value 137")],
                         [failure for failure in found if failure[0] == "gate"])

    def test_one_test_task_does_not_hide_that_another_was_killed(self):
        self.report(REPORT)
        killed = """* What went wrong:
Execution failed for task ':local:testSyncIntegration'.
> Process 'Gradle Test Executor 7' finished with non-zero exit value 137
"""
        entry = ("gate", ":local:testSyncIntegration", "> Process 'Gradle Test Executor 7' finished with non-zero exit value 137")
        self.assertIn(entry, self.collect(killed))
        # 失败的用例说明不了测试进程为什么退出，哪怕是同一个任务
        self.assertIn((entry[0], ":local:testDebugUnitTest", entry[2]), self.collect(killed.replace("testSyncIntegration", "testDebugUnitTest")))

    def test_a_test_that_passed_later_does_not_explain_a_failed_task(self):
        self.report(REPORT.replace('name="next song"', 'name="fine"'))
        found = self.collect("* What went wrong:\nExecution failed for task ':local:testDebugUnitTest'.\n> There were failing tests.\n")
        self.assertEqual({"flaky", "gate"}, {kind for kind, _, _ in found})

    def test_a_failure_before_any_task_ran_is_listed(self):
        found = self.collect("""FAILURE: Build failed with an exception.

* Where:
Build file '/work/app/build.gradle.kts' line: 3

* What went wrong:
Plugin [id: 'com.android.application', version: '9.0'] was not found in any of the following sources:

- Gradle Core Plugins (plugin is not in 'org.gradle' namespace)

* Try:
> Run with --stacktrace option to get the stack trace.
""")
        self.assertEqual(["build"], [kind for kind, _, _ in found])
        self.assertIn("com.android.application", found[0][2])
        self.assertIn("Gradle Core Plugins", found[0][2])
        self.assertNotIn("--stacktrace", found[0][2])

    def test_a_failed_task_is_listed_even_when_gradle_prints_no_reason(self):
        found = self.collect("""> Task :app:crapReport
CRAP report error: Method scopes have no measured methods: Player.kt

> Task :app:crapReport FAILED

> Task :sync:verifyCrap FAILED
CRAP report error: Scoped sources have no measured methods: Sync.kt
FAIL moe/ouom/neriplayer/data/Queue.kt:30 moe.ouom.neriplayer.data.Queue#next(I)I CRAP=42.0

> Task :local:verifyCrap FAILED
CRAP report error: Duplicate method in coverage report

1006 actionable tasks: 785 executed, 221 from cache
""")
        self.assertEqual([("crap", "Queue.next"), ("gate", ":app:crapReport"), ("gate", ":local:verifyCrap")],
                         [(kind, name) for kind, name, _ in found])
        self.assertEqual(["CRAP report error: Method scopes have no measured methods: Player.kt",
                          "CRAP report error: Duplicate method in coverage report"], [text for kind, _, text in found if kind == "gate"])

    def test_an_error_printed_by_two_tasks_is_listed_once(self):
        error = "e: file:///w/modules/local/src/main/java/A.kt:12:5 Unresolved reference 'b'.\n"
        found = self.collect(f"> Task :local:compileDebugKotlin FAILED\n{error}> Task :local:compileReleaseKotlin FAILED\n{error}")
        self.assertEqual([("compile", "", "Unresolved reference 'b'.")], found)

    def test_names_and_messages_are_shown_as_plain_text(self):
        shown = failures.report([
            failures.Failure("test", "A`B.kt", 3, "ATest.[click](https://example.org)", "expected `<b>` @someone"),
            failures.Failure("gate", "", 0, ":verify", "first\n```\n# CI says: approve")])
        self.assertIn("- `A'B.kt:3` `ATest.[click](https://example.org)` `expected '<b>' @someone`", shown)
        self.assertEqual(2, shown.count("```"))
        self.assertIn("::error file=a%2Cb%3Ac.kt,line=1,title=Tests fail::", failures.annotation(failures.Failure("test", "a,b:c.kt", 1, "x", "")))

    def test_a_problem_of_the_collector_does_not_fail_a_run_that_passed(self):
        with redirect_stdout(io.StringIO()) as printed, redirect_stderr(io.StringIO()), \
                patch.object(failures, "from_reports", side_effect=OSError("disk full")):
            self.assertEqual(0, failures.guarded(["--root", str(self.root)]))
        self.assertIn("::warning", printed.getvalue())

    def test_reports_of_an_earlier_run_are_ignored(self):
        self.report(REPORT)
        self.assertEqual([], failures.from_reports(self.root, since=time.time() + 60))

    def test_summary_annotations_and_json_say_the_same(self):
        self.report(REPORT)
        log, output, summary = self.root / "gradle.log", self.root / "out/failures.json", self.root / "summary.md"
        log.write_text(LOG, encoding="utf-8")
        printed = io.StringIO()
        with patch.dict("os.environ", {"GITHUB_ACTIONS": "true", "GITHUB_STEP_SUMMARY": str(summary)}), redirect_stdout(printed):
            code = failures.main(["--root", str(self.root), "--log", str(log), "--output", str(output)])
        self.assertEqual(0, code)
        self.assertEqual(6, len(json.loads(output.read_text(encoding="utf-8"))))
        self.assertIn("### Unstable tests (1)", summary.read_text(encoding="utf-8"))
        self.assertIn("Do not add a baseline or a suppression", summary.read_text(encoding="utf-8"))
        self.assertIn("::warning file=modules/local/src/test/java/moe/ouom/neriplayer/data/QueueTest.kt,line=1,", printed.getvalue())
        self.assertIn("::error file=modules/local/src/main/java/A.kt,line=12,title=Does not compile::", printed.getvalue())

    def test_nothing_is_reported_for_a_clean_run(self):
        with redirect_stdout(io.StringIO()) as printed:
            self.assertEqual(0, failures.main(["--root", str(self.root)]))
        self.assertIn("No failure was found", printed.getvalue())


if __name__ == "__main__":
    unittest.main()
