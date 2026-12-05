import importlib.util
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET


SCRIPT = Path(__file__).with_name("compatibility_tests.py")
compatibility = None
if SCRIPT.exists():
    spec = importlib.util.spec_from_file_location("compatibility_tests", SCRIPT)
    compatibility = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(compatibility)

EXPECTED = {
    "api34-wal": (34, "modules/local", "moe.ouom.neriplayer.data.stats.PlaybackStatsRepositoryReadCaptureTest",
                  "olderAndroidUsesTheConsistentFrozenFallbackForWal"),
    "api35-tablet": (35, "app", "moe.ouom.neriplayer.activity.MainActivityTabletStartupLayoutTest",
                     "firstStartup_disclaimerLeadsToTabletOnboardingWithFixedActions"),
}


class CompatibilityTestsTest(unittest.TestCase):
    def setUp(self):
        self.assertIsNotNone(compatibility, "targeted compatibility checks are missing")
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)

    def write_reports(self, lane, root=None, result=None, class_name=None, method=None, duplicate=False, write_host=True):
        root = root or self.root
        api, module, expected_class, expected_method = EXPECTED[lane]
        host = root / "build/reports/compatibility" / lane / "host.json"
        if write_host:
            host.parent.mkdir(parents=True, exist_ok=True)
            host.write_text(json.dumps({"lane": lane, "api_level": api, "serial": "emulator-5554", "log_only": False}))
        output = root / module / "build/outputs/androidTest-results/connected/debug"
        output.mkdir(parents=True, exist_ok=True)
        suite = ET.Element("testsuite")
        for _ in range(2 if duplicate else 1):
            case = ET.SubElement(suite, "testcase", classname=class_name or expected_class, name=method or expected_method)
            if result:
                tag, attributes, message = result
                ET.SubElement(case, tag, **attributes).text = message
        ET.ElementTree(suite).write(output / "TEST-result.xml")
        return host

    def test_accepts_both_exact_cases_in_separate_compatibility_artifacts(self):
        for lane in EXPECTED:
            self.write_reports(lane, self.root / f"android-compatibility-test-reports-{lane}")
        inventory = compatibility.verify_reports(self.root)
        self.assertEqual(set(inventory), {"api34-wal", "api35-tablet"})
        self.assertEqual(inventory["api34-wal"]["api_level"], 34)
        self.assertEqual(inventory["api35-tablet"]["module"], "app")

    def test_verify_cli_writes_separate_inventory_and_fails_for_missing_artifacts(self):
        output = self.root / "compatibility-inventory.json"
        arguments = [sys.executable, "-B", str(SCRIPT), "verify", "--reports-root", str(self.root),
                     "--output", str(output)]
        missing = subprocess.run(arguments, capture_output=True, text=True)
        self.assertNotEqual(missing.returncode, 0)
        self.assertFalse(output.exists())
        for lane in EXPECTED:
            self.write_reports(lane, self.root / f"android-compatibility-test-reports-{lane}")
        verified = subprocess.run(arguments, capture_output=True, text=True)
        self.assertEqual(verified.returncode, 0, verified.stderr)
        self.assertEqual(set(json.loads(output.read_text())), {"api34-wal", "api35-tablet"})

    def test_rejects_skips_assumptions_assertions_and_errors(self):
        for lane in EXPECTED:
            for result in [("skipped", {}, "tablet required"),
                           ("failure", {}, "org.junit.AssumptionViolatedException: wrong host"),
                           ("failure", {"type": "org.junit.AssumptionViolatedException"}, "wrong API"),
                           ("failure", {}, "java.lang.AssertionError: wrong state"),
                           ("error", {}, "process crashed")]:
                with self.subTest(lane=lane, result=result):
                    self.write_reports(lane, result=result)
                    with self.assertRaises(ValueError):
                        compatibility.verify_lane(self.root, lane)

    def test_rejects_wrong_extra_or_missing_target_cases(self):
        for overrides in [{"class_name": "OtherTest"}, {"method": "otherCase"}, {"duplicate": True}]:
            with self.subTest(overrides=overrides):
                self.write_reports("api34-wal", **overrides)
                with self.assertRaises(ValueError):
                    compatibility.verify_lane(self.root, "api34-wal")
        report = self.root / "modules/local/build/outputs/androidTest-results/connected/debug/TEST-result.xml"
        report.unlink()
        with self.assertRaises(ValueError):
            compatibility.verify_lane(self.root, "api34-wal")

    def test_rejects_wrong_api_physical_serial_or_log_only_host_evidence(self):
        for override in [{"api_level": 35}, {"serial": "physical-device"}, {"log_only": True}, {"lane": "api35-tablet"}]:
            with self.subTest(override=override):
                host = self.write_reports("api34-wal")
                data = json.loads(host.read_text())
                host.write_text(json.dumps(dict(data, **override)))
                with self.assertRaises(ValueError):
                    compatibility.verify_lane(self.root, "api34-wal")

    def test_missing_lane_cannot_be_hidden_by_complete_regular_shard_artifacts(self):
        self.write_reports("api34-wal", self.root / "android-compatibility-test-reports-api34-wal")
        self.write_reports("api35-tablet", self.root / "android-instrumented-test-reports-0")
        with self.assertRaises((OSError, ValueError)):
            compatibility.verify_reports(self.root)

    def test_run_uses_only_the_target_method_with_log_disabled_and_emulator_serial(self):
        for lane, (api, module, class_name, method) in EXPECTED.items():
            with self.subTest(lane=lane):
                calls = []
                self.write_reports(lane, class_name="StaleTest")

                def command(arguments, **kwargs):
                    calls.append(arguments)
                    if arguments[0] == "adb":
                        self.assertEqual(arguments[:3], ["adb", "-s", "emulator-5554"])
                        return subprocess.CompletedProcess(arguments, 0, stdout=str(api))
                    self.assertEqual(arguments[1], ":local:connectedDebugAndroidTest" if module == "modules/local"
                                     else ":app:connectedDebugAndroidTest")
                    self.assertIn(f"-Pandroid.testInstrumentationRunnerArguments.class={class_name}#{method}", arguments)
                    self.assertIn("-Pandroid.testInstrumentationRunnerArguments.log=false", arguments)
                    self.assertIn("--no-parallel", arguments)
                    self.assertFalse(any("shardIndex" in item or "numShards" in item for item in arguments))
                    self.assertFalse(list((self.root / module / "build/outputs/androidTest-results/connected").rglob("TEST-*.xml")))
                    host = self.root / "build/reports/compatibility" / lane / "host.json"
                    self.assertEqual(json.loads(host.read_text()), {
                        "lane": lane, "api_level": api, "serial": "emulator-5554", "log_only": False,
                    })
                    self.write_reports(lane, write_host=False)
                    return subprocess.CompletedProcess(arguments, 0)

                compatibility.run_lane(self.root, lane, {"ANDROID_SERIAL": "emulator-5554"}, command)
                self.assertEqual(sum(arguments[0] == "./gradlew" for arguments in calls), 1)

    def test_wrong_sdk_or_physical_device_never_starts_gradle(self):
        for serial, sdk in [("physical-device", "34"), ("", "34"), ("emulator-5554", "35")]:
            with self.subTest(serial=serial, sdk=sdk):
                calls = []

                def command(arguments, **kwargs):
                    calls.append(arguments)
                    return subprocess.CompletedProcess(arguments, 0, stdout=sdk)

                with self.assertRaises(ValueError):
                    compatibility.run_lane(self.root, "api34-wal", {"ANDROID_SERIAL": serial}, command)
                self.assertFalse(any(arguments[0] == "./gradlew" for arguments in calls))

    def test_nonzero_gradle_cannot_pass_even_when_xml_looks_successful(self):
        def command(arguments, **kwargs):
            if arguments[0] == "adb":
                return subprocess.CompletedProcess(arguments, 0, stdout="34")
            self.write_reports("api34-wal", write_host=False)
            return subprocess.CompletedProcess(arguments, 7)

        with self.assertRaises(subprocess.CalledProcessError):
            compatibility.run_lane(self.root, "api34-wal", {"ANDROID_SERIAL": "emulator-5554"}, command)


if __name__ == "__main__":
    unittest.main()
