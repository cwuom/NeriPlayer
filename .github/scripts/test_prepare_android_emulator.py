import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest


SCRIPT = Path(__file__).with_name("prepare_android_emulator.py")


class PrepareAndroidEmulatorTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.sdk = self.root / "android sdk"
        self.package = self.sdk / "emulator"
        self.binary = self.package / "emulator"
        self.hardware = self.package / "lib/hardware-properties.ini"
        self.calls = self.root / "sdkmanager-calls.jsonl"
        self.env = dict(os.environ, ANDROID_HOME=str(self.sdk),
                        ANDROID_SDK_ROOT=str(self.root / "other sdk"),
                        FAKE_SDK_CALLS=str(self.calls), FAKE_REPAIR_MODE="healthy")
        installer = self.sdk / "cmdline-tools/latest/bin/sdkmanager"
        installer.parent.mkdir(parents=True)
        installer.write_text(f"#!{sys.executable}\n" + '''import json
import os
from pathlib import Path
import shutil
import sys

sdk = Path(__file__).resolve().parents[3]
arguments = sys.argv[1:]
with open(os.environ["FAKE_SDK_CALLS"], "a") as output:
    output.write(json.dumps(arguments) + "\\n")
if arguments[:1] != [f"--sdk_root={sdk}"]:
    sys.exit("the installer must target the SDK used to launch the emulator")
mode = os.environ["FAKE_REPAIR_MODE"]
package = sdk / "emulator"
if arguments[1:] == ["--uninstall", "emulator"]:
    if mode == "uninstall-fails":
        sys.exit(5)
    if not (package / "source.properties").exists():
        sys.exit("the emulator package is not installed")
    shutil.rmtree(package, ignore_errors=True)
elif arguments[1:] == ["--install", "emulator"]:
    if mode == "install-fails":
        sys.exit(6)
    if (package / "source.properties").exists():
        sys.exit(0)
    package.mkdir(parents=True, exist_ok=True)
    (package / "source.properties").write_text("Pkg.Revision=1\\n")
    if mode != "metadata-only":
        binary = package / "emulator"
        binary.write_text(f"#!{sys.executable}\\nimport os, sys\\n"
                          "if os.environ.get('FAKE_HEADLESS_ONLY') == '1' and sys.argv[1:] == ['-version']:\\n"
                          "    print('qemu-system-x86_64: error while loading shared libraries: libpulse.so.0', file=sys.stderr)\\n"
                          "    sys.exit(127)\\n"
                          "assert sys.argv[1:] in [['-version'], ['-no-window', '-version']]\\n"
                          "print('test emulator version')\\n")
        binary.chmod(0o755)
        (package / "lib").mkdir()
        (package / "lib/hardware-properties.ini").write_text("hw.ramSize=2048\\n")
else:
    sys.exit("unexpected SDK operation")
''')
        installer.chmod(0o755)
        self.write_package()

    def write_package(self):
        self.hardware.parent.mkdir(parents=True, exist_ok=True)
        (self.package / "source.properties").write_text("Pkg.Revision=1\n")
        self.hardware.write_text("hw.ramSize=2048\n")
        self.binary.write_text(f"#!{sys.executable}\nimport os, sys\n"
                               "if os.environ.get('FAKE_HEADLESS_ONLY') == '1' and sys.argv[1:] == ['-version']:\n"
                               "    print('qemu-system-x86_64: error while loading shared libraries: libpulse.so.0', file=sys.stderr)\n"
                               "    sys.exit(127)\n"
                               "assert sys.argv[1:] in [['-version'], ['-no-window', '-version']]\n"
                               "print('test emulator version')\n")
        self.binary.chmod(0o755)

    def prepare(self):
        return subprocess.run([sys.executable, "-B", str(SCRIPT)], env=self.env,
                              capture_output=True, text=True, timeout=30)

    def operations(self):
        return [json.loads(line)[1:] for line in self.calls.read_text().splitlines()] if self.calls.exists() else []

    def assert_usable_package(self):
        self.assertTrue(self.binary.is_file())
        self.assertTrue(self.hardware.is_file())
        self.assertTrue(self.hardware.read_text())
        probe = subprocess.run([str(self.binary), "-no-window", "-version"], capture_output=True, timeout=10)
        self.assertEqual(probe.returncode, 0, probe.stderr)

    def test_healthy_sdk_is_probed_without_reinstalling_it(self):
        before = {path: (path.read_bytes(), path.stat().st_mtime_ns)
                  for path in [self.binary, self.hardware, self.package / "source.properties"]}

        result = self.prepare()

        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual(self.operations(), [])
        self.assertEqual(before, {path: (path.read_bytes(), path.stat().st_mtime_ns) for path in before})

    def test_missing_binary_is_repaired_even_when_metadata_claims_it_is_installed(self):
        self.binary.unlink()

        result = self.prepare()

        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assert_usable_package()
        self.assertEqual(self.operations(), [["--uninstall", "emulator"], ["--install", "emulator"]])

    def test_headless_sdk_does_not_require_unused_gui_libraries(self):
        self.env["FAKE_HEADLESS_ONLY"] = "1"
        before = self.binary.read_bytes()

        result = self.prepare()

        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual(self.operations(), [])
        self.assertEqual(self.binary.read_bytes(), before)

    def test_sdk_without_an_emulator_package_is_installed_directly(self):
        shutil.rmtree(self.package)

        result = self.prepare()

        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assert_usable_package()
        self.assertEqual(self.operations(), [["--install", "emulator"]])

    def test_missing_or_empty_hardware_properties_are_repaired(self):
        for empty in [False, True]:
            with self.subTest(empty=empty):
                self.write_package()
                if self.calls.exists():
                    self.calls.unlink()
                if empty:
                    self.hardware.write_text("")
                else:
                    self.hardware.unlink()

                result = self.prepare()

                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
                self.assert_usable_package()
                self.assertEqual(self.operations(), [["--uninstall", "emulator"], ["--install", "emulator"]])

    def test_existing_binary_with_a_missing_interpreter_is_repaired(self):
        self.binary.write_text("#!/definitely-missing-android-emulator-loader\n")

        result = self.prepare()

        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assert_usable_package()

    def test_successful_installer_without_usable_payload_still_fails(self):
        self.binary.unlink()
        self.env["FAKE_REPAIR_MODE"] = "metadata-only"

        result = self.prepare()

        self.assertNotEqual(result.returncode, 0)
        self.assertFalse(self.binary.exists())
        self.assertEqual(self.operations(), [["--uninstall", "emulator"], ["--install", "emulator"]])

    def test_installer_failure_is_propagated_without_an_unbounded_retry(self):
        for mode, operations in [
            ("uninstall-fails", [["--uninstall", "emulator"]]),
            ("install-fails", [["--uninstall", "emulator"], ["--install", "emulator"]]),
        ]:
            with self.subTest(mode=mode):
                self.write_package()
                self.binary.unlink()
                if self.calls.exists():
                    self.calls.unlink()
                self.env["FAKE_REPAIR_MODE"] = mode

                result = self.prepare()

                self.assertNotEqual(result.returncode, 0)
                self.assertEqual(self.operations(), operations)


if __name__ == "__main__":
    unittest.main()
