import importlib.util
import io
from pathlib import Path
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

    def test_a_start_that_could_not_be_observed_does_not_pass(self):
        for unreadable in ("crash", "activities"):
            def adb(command, check=True):
                if unreadable in command and check:
                    raise RuntimeError("adb failed with 1")
                return {"start": STARTED, "pidof": "4242\n", "activities": IN_FRONT}.get(command[-1], "")

            with tempfile.TemporaryDirectory() as directory, self.assertRaises(RuntimeError):
                check.start_once("first-start", Path(directory), 0, adb=adb, sleep=lambda _: None)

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
