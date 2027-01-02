import io
import json
import os
from pathlib import Path
import stat
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET

import prebuilt_tests as prebuilt
import run_connected_tests as lanes


def reported(name, code, class_name="a.ExampleTest", total=2, stack=None):
    """Return what am instrument -r prints about one step of a test."""
    lines = [f"INSTRUMENTATION_STATUS: class={class_name}", f"INSTRUMENTATION_STATUS: test={name}", f"INSTRUMENTATION_STATUS: numtests={total}"]
    return [*lines, *([f"INSTRUMENTATION_STATUS: stack={stack}"] if stack else []), f"INSTRUMENTATION_STATUS_CODE: {code}"]


def test_case(name, code=0, stack=None, **options):
    return [*reported(name, 1, **options), *reported(name, code, stack=stack, **options)]


DONE = ["INSTRUMENTATION_RESULT: stream=", "", "Time: 3.2", "", "OK (2 tests)", "", "INSTRUMENTATION_CODE: -1"]


def parsed(lines):
    run = prebuilt.Instrumentation()
    for number, line in enumerate("\n".join(lines).split("\n")):
        run.line(line, float(number))
    return run


class ParsingTest(unittest.TestCase):
    def test_a_complete_run_knows_every_result_and_the_whole_stack(self):
        stack = "java.lang.AssertionError: expected 1\n\tat a.ExampleTest.second(ExampleTest.kt:7)\nCaused by: x"
        run = parsed([*test_case("first"), *test_case("second", -2, stack), *DONE])
        self.assertEqual([("first", 0, ""), ("second", -2, stack)], [(case.name, case.status, case.trace) for case in run.cases])
        self.assertEqual("", run.broken())
        self.assertGreater(run.cases[0].seconds, 0)

    def test_a_crash_is_no_complete_run(self):
        run = parsed([*test_case("first"), *reported("second", 1), "INSTRUMENTATION_RESULT: shortMsg=Process crashed.", "INSTRUMENTATION_CODE: 0"])
        self.assertIn("Instrumentation run failed due to Process crashed.", run.broken())
        self.assertIn("Expected 2 tests, received 1", run.broken())
        # 崩溃必须保持红灯，恢复逻辑靠这句话认出它
        self.assertTrue(lanes.CRASHED.search(run.broken()))

    def test_a_lost_connection_is_no_complete_run(self):
        run = parsed(test_case("first"))
        self.assertIn("The connection to the device ended early", run.broken())
        self.assertFalse(lanes.CRASHED.search(run.broken()))

    def test_missing_tests_are_noticed_although_the_runner_says_it_is_done(self):
        self.assertIn("Expected 3 tests, received 1", parsed([*test_case("first", total=3), *DONE]).broken())

    def test_a_class_that_cannot_start_reports_a_failure_without_a_start(self):
        run = parsed([*reported("initializationError", -2, total=1, stack="java.lang.Error: no"), *DONE])
        self.assertEqual([("initializationError", -2)], [(case.name, case.status) for case in run.cases])

    def test_a_failed_start_names_the_reason(self):
        self.assertIn("INSTRUMENTATION_FAILED: a/b", parsed(["INSTRUMENTATION_FAILED: a/b"]).broken())


class ReportTest(unittest.TestCase):
    def written(self, lines):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "deep/TEST-one.xml"
            prebuilt.write_report(path, parsed(lines), "emulator-5554")
            return {(case.get("classname"), case.get("name")): case for case in ET.parse(path).iter("testcase")}

    def test_failures_and_skips_look_like_the_ones_of_the_build_tool(self):
        cases = self.written([*test_case("passes", total=4), *test_case("fails", -2, "java.lang.AssertionError: no \x00", total=4), *test_case("ignored", -3, total=4),
                              *test_case("assumed", -4, "org.junit.AssumptionViolatedException: needs a tablet", total=4), *DONE])
        found = {name: [child.tag for child in case] for (_, name), case in cases.items()}
        self.assertEqual({"passes": [], "fails": ["failure"], "ignored": ["skipped"], "assumed": ["skipped"]}, found)
        self.assertEqual("needs a tablet", lanes.require_executed_lane.__globals__["require_executed_tests"].__globals__["skip_reason"](cases["a.ExampleTest", "assumed"]))
        self.assertTrue(lanes.case_failed(cases["a.ExampleTest", "fails"]))

    def test_the_test_that_ran_during_a_crash_fails(self):
        cases = self.written([*test_case("first"), *reported("second", 1), "INSTRUMENTATION_RESULT: shortMsg=Process crashed.", "INSTRUMENTATION_CODE: 0"])
        self.assertIn("Process crashed", lanes.why(cases["a.ExampleTest", "second"]))

    def test_a_crash_between_two_tests_is_recorded(self):
        cases = self.written([*test_case("first"), "INSTRUMENTATION_RESULT: shortMsg=Process crashed.", "INSTRUMENTATION_CODE: 0"])
        (class_name, _), record = next((key, case) for key, case in cases.items() if key[0] != "a.ExampleTest")
        self.assertTrue(lanes.has_to_pass_again(class_name, lanes.why(record)))

    def test_a_connection_lost_between_two_tests_may_be_replaced_by_a_complete_second_run(self):
        cases = self.written(test_case("first"))
        (class_name, _), record = next((key, case) for key, case in cases.items() if key[0] != "a.ExampleTest")
        self.assertFalse(lanes.has_to_pass_again(class_name, lanes.why(record)))

    def test_a_test_cut_off_by_a_lost_connection_has_to_pass_again(self):
        cases = self.written([*test_case("first"), *reported("second", 1)])
        self.assertTrue(lanes.has_to_pass_again("a.ExampleTest", lanes.why(cases["a.ExampleTest", "second"])))


class ArgumentsTest(unittest.TestCase):
    def test_tasks_become_modules_and_runner_arguments_are_kept(self):
        modules, runner = prebuilt.parse_arguments([":playback:runtime:connectedDebugAndroidTest", ":app:connectedDebugAndroidTest",
                                                    "-Pandroid.testInstrumentationRunnerArguments.class=a.B#c", lanes.LOG_ONLY, *lanes.GRADLE_FLAGS])
        self.assertEqual(["modules/playback/runtime", "app"], modules)
        self.assertEqual({"class": "a.B#c", "log": "true", "notAnnotation": "moe.ouom.neriplayer.testing.ManualInstrumentedTest"}, runner)

    def test_another_task_is_refused(self):
        with self.assertRaisesRegex(ValueError, "Not a task"):
            prebuilt.parse_arguments([":app:connectedDebugAndroidTest", ":app:lintDebug"])

    def test_every_module_with_a_route_is_found_under_its_folder(self):
        for task, module in lanes.MODULE_TASKS.items():
            self.assertEqual([module], prebuilt.parse_arguments([task])[0])


def write_apk(root, module, role, package, files):
    folder = root / module / "build/outputs/apk" / ("androidTest/debug" if role == "test" else "debug")
    folder.mkdir(parents=True)
    elements = []
    for abi, name in files.items():
        (folder / name).write_text(name)
        elements.append({"outputFile": name, "filters": [{"filterType": "ABI", "value": abi}] if abi else []})
    (folder / "output-metadata.json").write_text(json.dumps({"applicationId": package, "elements": elements}))


class CollectTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)

    def test_the_apk_for_the_emulator_is_chosen(self):
        write_apk(self.root, "app", "app", "a.debug", {"arm64-v8a": "arm.apk", "x86_64": "x.apk"})
        write_apk(self.root, "app", "test", "a.debug.test", {"": "test.apk"})
        write_apk(self.root, "modules/sync", "test", "s.test", {"": "sync.apk"})
        with patch("sys.stdout", new=io.StringIO()):
            prebuilt.collect(self.root, self.root / "build/test-apks")
        manifest = json.loads((self.root / "build/test-apks/manifest.json").read_text())
        self.assertEqual({"app", "modules/sync"}, set(manifest))
        self.assertEqual("x.apk", (self.root / "build/test-apks" / manifest["app"]["app"]["file"]).read_text())
        self.assertNotIn("app", manifest["modules/sync"])

    def test_a_missing_app_is_an_error(self):
        write_apk(self.root, "app", "test", "a.debug.test", {"": "test.apk"})
        with self.assertRaisesRegex(ValueError, "Incomplete test APKs: app"):
            prebuilt.collect(self.root, self.root / "build/test-apks")


# 代替 adb：记下每次调用，按脚本给出安装、列表、测试和日志的回答
FAKE_ADB = '''#!{python}
import pathlib, sys, time
here = pathlib.Path(__file__).parent
arguments = sys.argv[3:]
with open(here / "calls.txt", "a") as calls:
    calls.write(" ".join(arguments) + "\\n")
command = " ".join(arguments)
if "getprop" in command:
    print(35)
elif "pm list" in command:
    print("instrumentation:a.debug.test/a.Runner (target=a.debug)")
elif "am instrument" in command:
    print((here / "instrument.txt").read_text(), end="")
elif arguments[0] == "logcat":
    print((here / "logcat.txt").read_text(), end="", flush=True)
    time.sleep(30)
elif arguments[0] == "install" and (here / "no-install").exists():
    sys.exit("INSTALL_FAILED_INSUFFICIENT_STORAGE")
'''


@unittest.skipIf(os.name == "nt", "the stand-in for adb is a script with a shebang")
class RunTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        self.bin = self.root / "bin"
        self.bin.mkdir()
        adb = self.bin / "adb"
        adb.write_text(FAKE_ADB.format(python=sys.executable))
        adb.chmod(adb.stat().st_mode | stat.S_IXUSR)
        (self.bin / "logcat.txt").write_text("".join(
            f"01-01 05:31:11.202  1  2 I TestRunner: {event}: {name}(a.ExampleTest)\n" + ("middle\n" if event == "started" else "between\n")
            for name in ("first", "second") for event in ("started", "finished")))
        write_apk(self.root, "app", "app", "a.debug", {"x86_64": "x.apk"})
        write_apk(self.root, "app", "test", "a.debug.test", {"": "test.apk"})
        with patch("sys.stdout", new=io.StringIO()):
            prebuilt.collect(self.root, self.root / "build/test-apks")
        self.env = {**os.environ, "PATH": f"{self.bin}{os.pathsep}{os.environ['PATH']}", "ANDROID_SERIAL": "emulator-5554",
                    prebuilt.APKS_ENV: "build/test-apks", "INSTRUMENTATION_APP_ARGUMENTS": "-Pandroid.testInstrumentationRunnerArguments.numShards=8"}

    def lane(self, lines):
        (self.bin / "instrument.txt").write_text("\n".join(lines) + "\n")
        self.output = io.StringIO()
        with patch("sys.stdout", new=self.output):
            return lanes.run_connected_tests(self.root, self.env)

    def calls(self):
        return (self.bin / "calls.txt").read_text().splitlines()

    def test_a_lane_passes_without_gradle_and_leaves_reports_and_logs(self):
        self.assertEqual(0, self.lane([*test_case("first"), *test_case("second"), *DONE]), self.output.getvalue() if hasattr(self, "output") else "")
        self.assertEqual({("app", "a.ExampleTest", "first"), ("app", "a.ExampleTest", "second")}, set(lanes.read_cases(self.root, ["app"])))
        logs = {path.name: path.read_text().splitlines() for path in (self.root / "app/build").rglob("logcat-*.txt")}
        self.assertEqual({"logcat-a.ExampleTest-first.txt", "logcat-a.ExampleTest-second.txt"}, set(logs))
        self.assertEqual([3, 3], [len(lines) for lines in logs.values()])
        calls = self.calls()
        installs = [call for call in calls if call.startswith("install ")]
        # 与构建插件一致：只有测试包自动授予权限，应用包不授予，否则权限弹窗的测试就测不到了
        self.assertEqual([False, True], [" -g " in call for call in installs])
        instrument = next(call for call in calls if "am instrument" in call)
        self.assertIn("-e numShards 8", instrument)
        self.assertIn("-e notAnnotation moe.ouom.neriplayer.testing.ManualInstrumentedTest", instrument)
        self.assertEqual(["uninstall a.debug", "uninstall a.debug.test"], calls[-2:])

    def test_a_failed_test_fails_the_lane(self):
        self.assertEqual(1, self.lane([*test_case("first"), *test_case("second", -2, "java.lang.AssertionError: no"), *DONE]))
        self.assertIn("a.ExampleTest > second FAILED", self.output.getvalue())

    def test_a_crash_fails_the_lane_and_stays_recognizable(self):
        self.assertEqual(1, self.lane([*test_case("first"), *reported("second", 1), "INSTRUMENTATION_RESULT: shortMsg=Process crashed.", "INSTRUMENTATION_CODE: 0"]))
        failed, unreadable = lanes.first_emulator_failures(self.root, ["app"])
        self.assertEqual([("app", "a.ExampleTest", "second")], list(failed))
        self.assertEqual([], unreadable)

    def test_an_installation_that_fails_is_no_pass(self):
        (self.bin / "no-install").touch()
        self.assertEqual(1, self.lane([*test_case("first"), *test_case("second"), *DONE]))
        self.assertIn("INSUFFICIENT_STORAGE", self.output.getvalue())

    def test_missing_apks_are_no_reason_to_run_something_else(self):
        self.env[prebuilt.APKS_ENV] = "build/nowhere"
        self.assertEqual(1, self.lane(DONE))

    def test_without_apks_gradle_runs_the_tests_as_before(self):
        del self.env[prebuilt.APKS_ENV]
        with patch.object(prebuilt.subprocess, "run", return_value=subprocess.CompletedProcess([], 3)) as started:
            self.assertEqual(3, prebuilt.command(self.root, self.env, ["./gradlew", ":app:connectedDebugAndroidTest"]).returncode)
        self.assertEqual("./gradlew", started.call_args.args[0][0])


if __name__ == "__main__":
    unittest.main()
