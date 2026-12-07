import contextlib
import importlib.util
import io
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import threading
import unittest
from unittest import mock


SCRIPT = Path(__file__).with_name("prepare_android_emulator.py")
GRADLE_DAEMON_MAIN = b"org.gradle.launcher.daemon.bootstrap.GradleDaemon"


def load_script():
    spec = importlib.util.spec_from_file_location("prepare_android_emulator", SCRIPT)
    script = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(script)
    return script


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
        # 不读宿主机的 /proc，开发机上常驻的 Gradle daemon 不能拖慢或影响这些用例
        self.proc = self.root / "proc"
        self.proc.mkdir()
        self.env = dict(os.environ, ANDROID_HOME=str(self.sdk),
                        ANDROID_SDK_ROOT=str(self.root / "other sdk"),
                        FAKE_SDK_CALLS=str(self.calls), FAKE_REPAIR_MODE="healthy")
        installer = self.sdk / "cmdline-tools/latest/bin/sdkmanager"
        installer.parent.mkdir(parents=True)
        installer.write_text(f"#!{sys.executable}\n" + '''import json
import os
from pathlib import Path
import sys

sdk = Path(__file__).resolve().parents[3]
arguments = sys.argv[1:]
with open(os.environ["FAKE_SDK_CALLS"], "a") as output:
    output.write(json.dumps(arguments) + "\\n")
if arguments[:1] != [f"--sdk_root={sdk}"]:
    sys.exit("the installer must target the SDK used to launch the emulator")
for daemon in filter(None, os.environ.get("FAKE_GRADLE_DAEMONS", "").split(os.pathsep)):
    if Path(daemon).exists():
        sys.exit("the SDK changed while a Gradle daemon was still exiting")
mode = os.environ["FAKE_REPAIR_MODE"]
package = sdk / "emulator"
if arguments[1:] == ["--install", "emulator"]:
    if mode == "install-fails":
        sys.exit(6)
    # 与 sdkmanager 一致：任一 emulator* 目录有元数据就算已安装；不认识的非空目录不覆盖，改装到下一个 emulator-N
    if any((path / "source.properties").exists() for path in sdk.glob("emulator*")):
        sys.exit(0)
    suffix = 2
    while package.is_symlink() or (package.exists() and any(package.iterdir())):
        package = sdk / f"emulator-{suffix}"
        suffix += 1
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

    def prepare(self, daemon_timeout=5.0):
        script = load_script()
        script.PROC_ROOT = self.proc
        script.GRADLE_EXIT_TIMEOUT_SECONDS = daemon_timeout
        script.GRADLE_EXIT_POLL_SECONDS = 0.02
        stdout, stderr = io.StringIO(), io.StringIO()
        with mock.patch.dict(os.environ, self.env, clear=True), \
                contextlib.redirect_stdout(stdout), contextlib.redirect_stderr(stderr):
            code = script.main()
        return subprocess.CompletedProcess([str(SCRIPT)], code, stdout.getvalue(), stderr.getvalue())

    def add_process(self, pid, *arguments):
        entry = self.proc / str(pid)
        entry.mkdir()
        (entry / "cmdline").write_bytes(b"\0".join(arguments) + b"\0")
        return entry

    def add_gradle_daemon(self, pid=2994):
        return self.add_process(pid, b"/opt/jdk/bin/java", b"-Xmx4g", b"-cp", b"gradle-daemon-main-8.14.jar",
                                GRADLE_DAEMON_MAIN, b"8.14.3")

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
        self.assertEqual(self.operations(), [["--install", "emulator"]])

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
                self.assertEqual(self.operations(), [["--install", "emulator"]])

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
        self.assertEqual(self.operations(), [["--install", "emulator"]])
        self.assertIn(f"{self.package}/ [source.properties]", result.stderr)

    def test_installer_failure_is_propagated_without_an_unbounded_retry(self):
        self.binary.unlink()
        self.env["FAKE_REPAIR_MODE"] = "install-fails"

        result = self.prepare()

        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(self.operations(), [["--install", "emulator"]])

    def assert_repaired_in_place(self):
        unrelated = self.sdk / "emulator-extras/keep.txt"
        unrelated.parent.mkdir()
        unrelated.write_text("unrelated\n")

        result = self.prepare()

        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assert_usable_package()
        self.assertFalse(self.package.is_symlink())
        self.assertEqual(sorted(path.name for path in self.sdk.glob("emulator*")), ["emulator", "emulator-extras"])
        self.assertTrue(unrelated.is_file())
        self.assertEqual(self.operations(), [["--install", "emulator"]])

    def test_leftover_directory_without_metadata_is_replaced_in_place(self):
        shutil.rmtree(self.package)
        (self.package / "lib").mkdir(parents=True)
        (self.package / "lib/stale.bin").write_bytes(b"partial")

        self.assert_repaired_in_place()

    def test_stale_alternate_install_does_not_block_the_reinstall(self):
        shutil.rmtree(self.package)
        alternate = self.sdk / "emulator-2"
        alternate.mkdir()
        (alternate / "source.properties").write_text("Pkg.Revision=1\n")

        self.assert_repaired_in_place()

    def test_package_link_is_replaced_without_touching_its_target(self):
        shutil.rmtree(self.package)
        target = self.root / "shared emulator"
        target.mkdir()
        (target / "stale.bin").write_bytes(b"partial")
        self.package.symlink_to(target)

        self.assert_repaired_in_place()
        self.assertEqual((target / "stale.bin").read_bytes(), b"partial")

    def test_sdk_is_changed_only_after_the_build_daemon_exits(self):
        self.binary.unlink()
        daemon = self.add_gradle_daemon()
        self.add_process(3000, b"/opt/jdk/bin/java", b"-jar", b"unrelated.jar")
        self.add_process(3001, b"pgrep", b"-f", GRADLE_DAEMON_MAIN)
        (self.proc / "3002").mkdir()
        self.env["FAKE_GRADLE_DAEMONS"] = str(daemon)
        exit_daemon = threading.Timer(0.3, shutil.rmtree, [daemon])
        exit_daemon.start()
        self.addCleanup(exit_daemon.cancel)

        result = self.prepare()

        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn("Waiting up to 5s for Gradle daemon [2994] to exit", result.stdout)
        self.assertIn("Gradle daemon exited after", result.stdout)
        self.assert_usable_package()
        self.assertEqual(self.operations(), [["--install", "emulator"]])

    def test_daemon_that_never_exits_only_delays_the_check(self):
        self.add_gradle_daemon()

        result = self.prepare(daemon_timeout=0.2)

        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn("::warning::Gradle daemon [2994] is still running", result.stdout)
        self.assertEqual(self.operations(), [])

    def test_host_without_proc_does_not_wait(self):
        shutil.rmtree(self.proc)

        result = self.prepare()

        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertNotIn("Gradle daemon", result.stdout)


if __name__ == "__main__":
    unittest.main()
