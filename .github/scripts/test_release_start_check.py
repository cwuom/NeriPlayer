import importlib.util
import io
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch
import zipfile


SCRIPT = Path(__file__).with_name("release_start_check.py")
spec = importlib.util.spec_from_file_location("release_start_check", SCRIPT)
check = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check)

IN_FRONT = "  mResumedActivity: ActivityRecord{1a u0 moe.ouom.neriplayer/.activity.MainActivity t9}\n"
STARTED = "Starting: Intent { cmp=moe.ouom.neriplayer/.activity.MainActivity }\nStatus: ok\n"
CRASH = "FATAL EXCEPTION: main\nProcess: moe.ouom.neriplayer, PID: 1\njava.lang.ClassNotFoundException\n"


class RunTest(unittest.TestCase):
    def test_a_command_that_hangs_is_stopped_and_counts_as_a_failure(self):
        hanging = [sys.executable, "-c", "import time; print('half', flush=True); time.sleep(60)"]
        with self.assertRaisesRegex(RuntimeError, "(?s)did not finish within 2 s.*half"):
            check.run(hanging, timeout=2)
        self.assertIn("launcher", check.start_problem(check.run(hanging, False, 2), "4242\n", IN_FRONT, ""))


class StartProblemTest(unittest.TestCase):
    def test_a_running_app_in_front_is_fine(self):
        self.assertIsNone(check.start_problem(STARTED, "4242\n", IN_FRONT, ""))
        self.assertIsNone(check.start_problem(STARTED, "4242 4250\n", IN_FRONT, "Process: com.android.other, PID: 7\n"))

    def test_every_sign_of_a_failed_start_counts(self):
        self.assertIn("launcher", check.start_problem("Error type 3\n", "4242", IN_FRONT, ""))
        self.assertIn("crashed", check.start_problem(STARTED, "4243\n", IN_FRONT, CRASH))
        self.assertIn("gone", check.start_problem(STARTED, "\n", IN_FRONT, ""))
        self.assertIn("device offline", check.start_problem(STARTED, "error: device offline\n", IN_FRONT, ""))
        launcher = "  mResumedActivity: ActivityRecord{2b u0 com.android.launcher3/.Launcher t1}\n"
        self.assertIn("in front", check.start_problem(STARTED, "4242\n", launcher, ""))


class ApkChoiceTest(unittest.TestCase):
    def test_a_device_that_dropped_out_is_waited_for_before_it_is_asked(self):
        asked = []

        def adb(command):
            asked.append(command[1])
            return "x86_64,arm64-v8a\n"

        with patch.object(check, "run", adb):
            self.assertEqual(["x86_64", "arm64-v8a"], check.device_abis())
        self.assertEqual(["wait-for-device", "shell"], asked)

    def test_the_abi_the_device_prefers_wins_and_translation_is_a_fallback(self):
        with tempfile.TemporaryDirectory() as directory:
            apks = {}
            for abi in ("arm64-v8a", "x86_64"):
                apks[abi] = Path(directory) / f"app-{abi}.apk"
                with zipfile.ZipFile(apks[abi], "w") as archive:
                    archive.writestr(f"lib/{abi}/lib_neri.so", b"")
            both, device = list(apks.values()), ["x86_64", "arm64-v8a"]
            self.assertEqual(apks["x86_64"], check.choose_apk(both, device))
            self.assertEqual(apks["arm64-v8a"], check.choose_apk([apks["arm64-v8a"]], device))
            with self.assertRaises(RuntimeError):
                check.choose_apk([apks["arm64-v8a"]], ["x86_64"])


class StartOnceTest(unittest.TestCase):
    def start(self, crash):
        answers = {"start": STARTED, "pidof": "4242\n", "activities": IN_FRONT, "crash": crash}

        def adb(command, check=True):
            return next((text for key, text in answers.items() if key in command), "")

        with tempfile.TemporaryDirectory() as directory, patch("sys.stdout", io.StringIO()) as out:
            problem = check.start_once("first-start", Path(directory), 0, adb=adb, sleep=lambda _: None)
            self.assertTrue((Path(directory) / "first-start-log.txt").exists())
            return problem, out.getvalue()

    def test_a_crash_is_reported_with_its_stack_trace(self):
        self.assertEqual((None, ""), self.start(""))
        problem, output = self.start(CRASH)
        self.assertEqual("the app crashed", problem)
        self.assertIn("ClassNotFoundException", output)

    def test_a_start_that_could_not_be_observed_fails_and_still_keeps_the_evidence(self):
        for unreadable in ("force-stop", "crash", "activities"):
            commands = []

            def adb(command, check=True):
                commands.append(command[1])
                if unreadable in command and check:
                    raise RuntimeError("adb failed with 1")
                return CRASH if "crash" in command else "the log\n"

            with tempfile.TemporaryDirectory() as directory, patch("sys.stdout", io.StringIO()) as out:
                problem = check.start_once("first-start", Path(directory), 0, adb=adb, sleep=lambda _: None)
                self.assertIn("could not be checked: adb failed with 1", problem)
                self.assertIn(problem, out.getvalue())
                self.assertEqual("the log\n", (Path(directory) / "first-start-log.txt").read_text())
                report = (Path(directory) / "first-start-problem.txt").read_text()
            self.assertEqual("pull", commands[-1])
            # 界面状态读不到时，已经读到的崩溃记录也要留下
            self.assertEqual(unreadable == "activities", "ClassNotFoundException" in report)

    def test_a_failed_install_keeps_the_evidence_and_its_own_error(self):
        def run(command, check=True, timeout=120):
            if "install" in command:
                raise RuntimeError("INSTALL_FAILED_NO_MATCHING_ABIS")
            return "x86_64\n"

        with tempfile.TemporaryDirectory() as directory, patch("sys.stdout", io.StringIO()), \
                patch.dict("os.environ", {"ANDROID_HOME": directory}), patch.object(check, "run", run), \
                patch.object(check, "choose_apk", lambda apks, supported: Path("app.apk")), \
                patch.object(check, "sign", lambda *_: Path("signed.apk")), \
                patch.object(check, "save_evidence") as saved:
            with self.assertRaisesRegex(RuntimeError, "NO_MATCHING_ABIS"):
                check.main(["--apk-dir", directory, "--output", directory])
        saved.assert_called_once_with("install", Path(directory))

    def test_each_start_has_its_own_screenshot_on_the_device(self):
        commands = []

        def adb(command, check=True):
            commands.append([str(part) for part in command])
            return ""

        with tempfile.TemporaryDirectory() as directory, patch("sys.stdout", io.StringIO()):
            for name in ("first-start", "second-start"):
                check.start_once(name, Path(directory), 0, adb=adb, sleep=lambda _: None)
        pulled = [command[2] for command in commands if command[1] == "pull"]
        self.assertEqual(["/data/local/tmp/first-start.png", "/data/local/tmp/second-start.png"], pulled)


if __name__ == "__main__":
    unittest.main()
