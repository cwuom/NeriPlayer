import importlib.util
from pathlib import Path
import subprocess
import tempfile
import unittest


SCRIPT = Path(__file__).with_name("run_native_host_tests.py")
native = None
if SCRIPT.exists():
    spec = importlib.util.spec_from_file_location("run_native_host_tests", SCRIPT)
    native = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(native)


class NativeHostGateTest(unittest.TestCase):
    def setUp(self):
        self.assertIsNotNone(native, "shared Native host gate implementation is missing")
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name).resolve()
        self.cpp = self.root / "modules/native/src/main/cpp"
        (self.cpp / "dsp").mkdir(parents=True)
        (self.cpp / "tests/dsp").mkdir(parents=True)
        (self.cpp / "tests/dsp/CMakeLists.txt").write_text("project(fixture)")
        self.commands = []
        self.failure = None

    def execute(self, arguments, **kwargs):
        self.commands.append(arguments)
        return subprocess.CompletedProcess(arguments, 9 if self.failure and self.failure(arguments) else 0,
                                           stdout="fixture command output\n")

    def test_each_dsp_sanitizer_builds_and_runs_tests_with_junit_evidence(self):
        native.run_host_tests(self.root, [], ["none", "asan-ubsan"], self.execute)
        self.assertEqual(len(self.commands), 6)
        self.assertIn("-DDSP_TEST_SANITIZER=none", self.commands[0])
        self.assertIn("-DDSP_TEST_SANITIZER=asan-ubsan", self.commands[3])
        self.assertEqual([command[0] for command in self.commands], ["cmake", "cmake", "ctest"] * 2)
        self.assertNotEqual(self.commands[0][self.commands[0].index("-B") + 1],
                            self.commands[3][self.commands[3].index("-B") + 1])
        self.assertIn("--output-junit", self.commands[2])
        self.assertIn("--no-tests=error", self.commands[2])
        self.assertTrue((self.root / "build/reports/native-dsp/asan-ubsan/host-test.log").is_file())

    def test_dsp_configure_build_or_ctest_failure_stops_the_gate(self):
        for index in range(3):
            with self.subTest(index=index):
                self.commands = []
                self.failure = lambda arguments: len(self.commands) == index + 1
                with self.assertRaises(subprocess.CalledProcessError):
                    native.run_host_tests(self.root, [], ["none", "asan-ubsan"], self.execute)
                self.assertEqual(len(self.commands), index + 1)

    def test_dsp_sources_without_tests_fail_closed(self):
        (self.cpp / "tests/dsp/CMakeLists.txt").unlink()
        with self.assertRaisesRegex(ValueError, "DSP.*missing"):
            native.run_host_tests(self.root, [], ["none"], self.execute)
        self.assertEqual(self.commands, [])

    def test_legacy_usb_layout_is_still_executed(self):
        manifest = self.root / "app/src/main/cpp/tests/usb/config/run-manifest.example.yaml"
        manifest.parent.mkdir(parents=True)
        manifest.write_text("fixture")
        tool = self.root / "tools_pub/usb-async-lab"
        tool.parent.mkdir(parents=True)
        tool.write_text("fixture")
        native.run_host_tests(self.root, ["release-werror-asserts"], [], self.execute)
        self.assertEqual(self.commands, [[str(tool), "host-test", "--manifest", str(manifest),
                                         "--profile", "release-werror-asserts"]])

    def test_existing_usb_runner_without_manifest_fails_closed(self):
        tool = self.root / "tools_pub/usb-async-lab"
        tool.parent.mkdir(parents=True)
        tool.write_text("fixture")
        with self.assertRaisesRegex(ValueError, "USB.*missing"):
            native.run_host_tests(self.root, ["release-werror-asserts"], [], self.execute)


if __name__ == "__main__":
    unittest.main()
