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
import zipfile

import prebuilt_tests as prebuilt
import run_connected_tests as lanes


def reported(name, code, class_name="a.ExampleTest", total=2, stack=None):
    """Return what am instrument -r prints about one step of a test."""
    lines = [f"INSTRUMENTATION_STATUS: class={class_name}", f"INSTRUMENTATION_STATUS: test={name}", f"INSTRUMENTATION_STATUS: numtests={total}"]
    return [*lines, *([f"INSTRUMENTATION_STATUS: stack={stack}"] if stack else []), f"INSTRUMENTATION_STATUS_CODE: {code}"]


def test_case(name, code=0, stack=None, **options):
    return [*reported(name, 1, **options), *reported(name, code, stack=stack, **options)]


CRASHED_AT_START = ["INSTRUMENTATION_RESULT: shortMsg=Process crashed.", "INSTRUMENTATION_CODE: 0"]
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


# 取自真实模拟器的日志：应用在第一条用例之前崩溃，同时另一个应用也崩溃
JAVA_CRASH = """\
--------- beginning of system
01-02 21:49:40.100   754   878 I ActivityManager: Start proc 2369:a.debug/u0a190 for added application a.debug
01-02 21:49:40.300  1111  1111 E AndroidRuntime: FATAL EXCEPTION: main
01-02 21:49:40.300  1111  1111 E AndroidRuntime: Process: com.other, PID: 1111
01-02 21:49:40.864  2369  2369 D AndroidRuntime: Shutting down VM
01-02 21:49:40.864  2369  2369 E AndroidRuntime: FATAL EXCEPTION: main
01-02 21:49:40.864  2369  2369 E AndroidRuntime: Process: a.debug, PID: 2369
01-02 21:49:40.864  2369  2369 E AndroidRuntime: java.lang.RuntimeException: Unable to create application
01-02 21:49:40.864  2369  2369 E AndroidRuntime: \tat a.App.onCreate(App.kt:9)
01-02 21:49:40.864  2369  2369 E AndroidRuntime: Caused by: java.lang.IllegalStateException: no start
01-02 21:49:40.869   754  2010 I am_crash: [2369,0,a.debug,814333510,java.lang.RuntimeException,no start,App.kt,9,0]
01-02 21:49:41.853   754   878 I am_proc_died: [0,2369,a.debug,0,19]
01-02 21:49:41.900   754   878 I am_proc_died: [0,1111,com.other,0,19]
"""
EXIT_REASONS = """\
  package: a.debug
        ApplicationExitInfo #0:
          timestamp=2027-01-02 21:49:41.853 pid=2369 realUid=10190 packageUid=10190 definingUid=10190 user=0
          process=a.debug reason=4 (APP CRASH(EXCEPTION)) subreason=0 (UNKNOWN) status=0
          importance=400 pss=0.00 rss=0.00 description=crash state=empty trace=null
"""


class DecisiveLinesTest(unittest.TestCase):
    def shown(self, text, package="a.debug"):
        return [line.split(None, 4)[-1] for line in prebuilt.decisive_lines(text.splitlines(), package)]

    def test_a_crash_is_shown_with_its_causes_and_without_other_apps(self):
        shown = self.shown(JAVA_CRASH)
        self.assertEqual("E AndroidRuntime: FATAL EXCEPTION: main", shown[0])
        self.assertIn("E AndroidRuntime: Caused by: java.lang.IllegalStateException: no start", shown)
        self.assertEqual("I am_proc_died: [0,2369,a.debug,0,19]", shown[-1])
        self.assertEqual(7, len(shown))
        self.assertNotIn("com.other", "".join(shown))

    def test_a_native_crash_is_recognized_although_another_process_reports_it(self):
        shown = self.shown("""\
01-02 21:48:55.000   754   878 I ActivityManager: Start proc 4153:a.debug/u0a190 for added application a.debug
01-02 21:48:55.348  4153  4153 F libc    : Fatal signal 11 (SIGSEGV), code 0 (SI_USER) in tid 4153 (a.debug), pid 4153 (a.debug)
01-02 21:48:55.400  5000  5000 F libc    : Fatal signal 6 (SIGABRT) in tid 5000 (surfaceflinger), pid 5000 (surfaceflinger)
01-02 21:48:55.444  4192  4192 F DEBUG   : Abort message: 'no texture'
01-02 21:48:55.444  4192  4192 F DEBUG   : pid: 4153, tid: 4153, name: a.debug  >>> a.debug <<<
01-02 21:48:55.733  4192  4192 F DEBUG   :       #00 pc 00000ef9  [vdso] (__kernel_vsyscall+9)
""")
        self.assertEqual(4, len(shown))
        self.assertIn("F DEBUG   : Abort message: 'no texture'", shown)

    def test_an_app_that_android_ended_is_shown(self):
        ended = [
            "01-02 21:50:10.000   754   878 E ActivityManager: ANR in a.debug",
            "01-02 21:50:10.000   754   878 I am_anr  : [0,2369,a.debug,814333510,Process failed to complete startup]",
            "01-02 21:50:10.100   754   878 I am_kill : [0,2369,a.debug,0,bind application timeout]",
            "01-02 21:50:10.100   754   878 I ActivityManager: Killing 2369:a.debug/u0a190 (adj 0): bg anr",
            "01-02 21:50:10.200   200   200 I lowmemorykiller: Kill 'a.debug' (2369), uid 10190, oom_score_adj 0 to free 90000kB rss",
        ]
        others = ["01-02 21:50:10.200   200   200 I lowmemorykiller: Kill 'com.other' (99), uid 10191, oom_score_adj 900",
                  "01-02 21:50:10.300   754   878 I ActivityTaskManager: START u0 {cmp=a.debug/.MainActivity}"]
        self.assertEqual(ended, prebuilt.decisive_lines([others[0], *ended, others[1]], "a.debug"))

    def test_an_endless_stack_does_not_hide_the_reason(self):
        head = "01-02 21:49:40.864  2369  2369 E AndroidRuntime: "
        text = "\n".join([head + "Process: a.debug, PID: 2369", head + "java.lang.StackOverflowError: stack size 8192KB",
                          *[head + f"\t\tat a.Loop.again(Loop.kt:{number})" for number in range(1000)], head + "Caused by: the reason"])
        shown = self.shown(text)
        self.assertEqual(prebuilt.SHOWN_FRAMES + 3, len(shown))
        self.assertIn("Caused by: the reason", shown[-1])

    def test_lines_that_are_no_log_are_no_problem(self):
        self.assertEqual([], prebuilt.decisive_lines(["", "a.debug has died", "--------- beginning of crash", "01-02"], "a.debug"))


class NewestLinesTest(unittest.TestCase):
    def test_a_chatty_device_cannot_fill_the_report(self):
        with tempfile.TemporaryDirectory() as folder, patch.object(prebuilt, "LOG_LIMIT", 1000):
            path = Path(folder) / "log.txt"
            prebuilt.NewestLines(f"line {number:03}\n" for number in range(500)).save(path)
            lines = path.read_text().splitlines()
        self.assertEqual("[389 older lines were left out]", lines[0])
        self.assertEqual(["line 389", "line 499"], [lines[1], lines[-1]])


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
    # 日志进程启动得慢时，测试不能先结束
    for _ in range(200):
        if (here / "logging").exists():
            break
        time.sleep(0.05)
    print((here / "instrument.txt").read_text(), end="")
elif "date" in command:
    print("1767361780.000")
elif command.startswith("shell") and any(name in command for name in ("logcat", "exit-info", "dropbox")):
    if (here / "lost").exists():
        sys.exit("error: device offline")
    sys.stdout.buffer.write(next((here / name).read_bytes() for name in ("logcat", "exit-info", "dropbox") if name in command))
elif arguments[0] == "logcat":
    print((here / "logcat.txt").read_text(), end="", flush=True)
    (here / "logging").touch()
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
        (self.bin / "logcat").write_bytes(JAVA_CRASH.encode() + b"01-02 21:49:42.000     1     1 I broken  : \xff\xfe\n")
        (self.bin / "exit-info").write_text(EXIT_REASONS)
        (self.bin / "dropbox").write_text("2027-01-02 21:49:41 data_app_crash (text, 900 bytes)\n")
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

    def logs(self):
        return {path.name: path.read_text(encoding="utf-8") for path in (self.root / "app/build").rglob("*.txt")}

    def test_a_lane_passes_without_gradle_and_leaves_reports_and_logs(self):
        self.assertEqual(0, self.lane([*test_case("first"), *test_case("second"), *DONE]), self.output.getvalue() if hasattr(self, "output") else "")
        self.assertEqual({("app", "a.ExampleTest", "first"), ("app", "a.ExampleTest", "second")}, set(lanes.read_cases(self.root, ["app"])))
        logs = self.logs()
        self.assertEqual(["between", "between"], logs.pop(prebuilt.OUTSIDE_TESTS).splitlines())
        # 跑完的一轮不需要设备日志，也不花时间去取
        self.assertEqual({"logcat-a.ExampleTest-first.txt", "logcat-a.ExampleTest-second.txt"}, set(logs))
        self.assertEqual([3, 3], [len(text.splitlines()) for text in logs.values()])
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

    def test_a_crash_before_the_first_test_is_explained(self):
        (self.bin / "logcat.txt").write_text("the app starts\n")
        self.assertEqual(1, self.lane(CRASHED_AT_START))
        logs = self.logs()
        self.assertEqual({prebuilt.OUTSIDE_TESTS, "broken-run-log.txt", "broken-run-exit-reasons.txt", "broken-run-dropbox.txt"}, set(logs))
        self.assertEqual("the app starts\n", logs[prebuilt.OUTSIDE_TESTS])
        self.assertIn("com.other", logs["broken-run-log.txt"])
        self.assertIn("data_app_crash", logs["broken-run-dropbox.txt"])
        output = self.output.getvalue()
        for decisive in ("FATAL EXCEPTION: main", "Caused by: java.lang.IllegalStateException: no start", "am_proc_died: [0,2369,a.debug", "reason=4 (APP CRASH(EXCEPTION))"):
            self.assertIn(decisive, output)
        self.assertNotIn("com.other", output)
        # 卸载会清掉退出原因，必须在那之前问；只问这一轮的日志
        calls = self.calls()
        self.assertLess(max(number for number, call in enumerate(calls) if "logcat" in call or "dumpsys" in call), len(calls) - 2)
        self.assertTrue(any("-b system -b events" in call and call.endswith("-t 1767361780.000") for call in calls))

    def test_the_explanation_reaches_the_report_and_the_crash_stays_red(self):
        self.lane(CRASHED_AT_START)
        with patch("sys.stdout", new=io.StringIO()):
            lanes.archive_first_emulator(self.root, self.env)
        with zipfile.ZipFile(self.root / lanes.FIRST_EMULATOR_ARCHIVE) as evidence:
            kept = {Path(name).name for name in evidence.namelist()}
        self.assertLessEqual({prebuilt.OUTSIDE_TESTS, "broken-run-log.txt", "broken-run-exit-reasons.txt", "broken-run-dropbox.txt"}, kept)
        self.assertEqual({}, self.logs())
        self.assertEqual([["app", "android-test", "testRunFailed"]], json.loads((self.root / lanes.FIRST_EMULATOR_FAILURES).read_text()))

    def test_a_lost_device_cannot_explain_anything_and_the_results_stay(self):
        (self.bin / "lost").touch()
        self.assertEqual(1, self.lane(test_case("first")))
        self.assertIn("The connection to the device ended early", self.output.getvalue())
        self.assertIn("  nothing\n", self.output.getvalue())
        self.assertIn(("app", "a.ExampleTest", "first"), lanes.read_cases(self.root, ["app"]))

    def test_a_device_that_hangs_is_not_waited_for_long(self):
        with patch.object(prebuilt.subprocess, "run", side_effect=subprocess.TimeoutExpired("adb", 60)) as asked, patch("sys.stdout", new=io.StringIO()):
            prebuilt.explain_broken_run(prebuilt.Device("emulator-5554", self.env), "a.debug", self.root, "1")
        self.assertEqual([60, 60, 60], [call.kwargs["timeout"] for call in asked.call_args_list])

    def test_only_the_end_of_a_long_explanation_is_shown(self):
        line = "01-02 21:49:41.853   754   878 I am_proc_died: [0,2369,a.debug:script,0,{}]\n"
        (self.bin / "logcat").write_text("".join(line.format(number) for number in range(150)))
        self.lane(CRASHED_AT_START)
        self.assertIn("... 52 earlier lines are left out here", self.output.getvalue())
        self.assertNotIn("a.debug:script,0,51]", self.output.getvalue())
        self.assertIn("a.debug:script,0,52]", self.output.getvalue())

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
