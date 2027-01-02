import importlib.util
import io
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET
import zipfile


SCRIPT = Path(__file__).with_name("run_connected_tests.py")
runner = None
if SCRIPT.exists():
    spec = importlib.util.spec_from_file_location("run_connected_tests", SCRIPT)
    runner = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(runner)

ROOT_FOCUS = "androidx.test.espresso.base.RootViewPicker$RootViewWithoutFocusException: missing focus"
NATIVE_FOCUS = "java.lang.AssertionError: 原生触摸目标窗口未就绪: attached=true, shown=true, focused=false"
OVERLAY_CLASS = "moe.ouom.neriplayer.ui.component.overlay.OverlayWindowNavigationBarPolicyTest"
OVERLAY_NAME = "immersiveSheetKeepsItsOwnNavigationHiddenThroughFocusAndReopen"
OVERLAY_TIMEOUT = (
    "androidx.compose.ui.test.ComposeTimeoutException: Condition "
    "(sheet-initial: 当前真实 Window 的导航栏应 隐藏且窗口策略完成更新) still not satisfied after 15000 ms"
)
OVERLAY_SNAPSHOT = (
    "10-30 18:04:59.311 3988 3988 E OverlayWindowNavigation: sheet-initial failed hidden=true behavior=1: "
    "window=71688369 attached=true focused=false navigationVisible=false statusVisible=true "
    "navigationBottom=0 imeVisible=false navigationAnimations=0 behavior=1\n"
)


class ConnectedTestsFixture(unittest.TestCase):
    def setUp(self):
        self.assertIsNotNone(runner, "the connected test recovery implementation is missing")
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.env = dict(os.environ, ANDROID_SERIAL="emulator-5554", INSTRUMENTATION_MODULE_TASKS="",
                        INSTRUMENTATION_APP_ARGUMENTS="-Pandroid.testInstrumentationRunnerArguments.numShards=4 "
                        "-Pandroid.testInstrumentationRunnerArguments.shardIndex=2")
        self.attempts = []
        self.commands = []
        self.app_runs = 0
        self.module_runs = 0
        self.module_result = 0
        self.recovery_result = 0
        self.device_state = "device"
        self.inventory = None
        self.inventory_result = 0
        self.inventory_runs = 0

    def output(self, module="app"):
        return self.root / module / "build/outputs/androidTest-results/connected/debug"

    def write_instrumented_source(self, module, language="java", filename="FixtureTest.kt"):
        source = self.root / module / "src/androidTest" / language / "fixture" / filename
        source.parent.mkdir(parents=True, exist_ok=True)
        source.write_text("class FixtureTest")

    def write_report(self, cases, module="app"):
        output = self.output(module)
        output.mkdir(parents=True, exist_ok=True)
        suite = ET.Element("testsuite", tests=str(len(cases)),
                           failures=str(sum(f is not None and f[0] == "failure" for *_, f in cases)),
                           errors=str(sum(f is not None and f[0] == "error" for *_, f in cases)))
        for class_name, name, failure in cases:
            attributes = {key: value for key, value in {"classname": class_name, "name": name}.items()
                          if value is not None}
            case = ET.SubElement(suite, "testcase", **attributes)
            if failure is not None:
                tag, attributes, message = failure
                ET.SubElement(case, tag, **attributes).text = message
        ET.ElementTree(suite).write(output / "TEST-result.xml", encoding="utf-8")

    def case(self, failure=None, name="focusCase", class_name="ExampleTest"):
        return class_name, name, None if failure is None else ("failure", {}, failure)

    def execute(self, command, **kwargs):
        self.commands.append(command)
        self.assertEqual(kwargs["env"]["ANDROID_SERIAL"], "emulator-5554")
        if command[-1] == "get-state":
            return subprocess.CompletedProcess(command, 0 if self.device_state else 1, stdout=self.device_state)
        if command[0] == "adb":
            return subprocess.CompletedProcess(command, self.recovery_result)
        if runner.LOG_ONLY in command:
            self.inventory_runs += 1
            if ":app:connectedDebugAndroidTest" in command:
                listed = self.inventory or [(c, n) for c, n, _ in self.attempts[0][1]]
                self.write_report([(c, n, None) for c, n in listed])
            for task in command:
                if task in runner.MODULE_TASKS:
                    self.write_report([self.case(name="libraryCase")], runner.MODULE_TASKS[task])
            return subprocess.CompletedProcess(command, self.inventory_result)
        if ":app:connectedDebugAndroidTest" not in command:
            self.module_runs += 1
            for task in command:
                if task in runner.MODULE_TASKS:
                    self.write_report([self.case(name="libraryCase")], runner.MODULE_TASKS[task])
            return subprocess.CompletedProcess(command, self.module_result)
        result, cases, customize = self.attempts[self.app_runs]
        self.app_runs += 1
        self.write_report(cases)
        if customize:
            customize()
        return subprocess.CompletedProcess(command, result)

    def run_fixture(self, entry=None):
        self.stdout = io.StringIO()
        with patch.object(runner.subprocess, "run", side_effect=self.execute), patch("sys.stdout", new=self.stdout):
            return (entry or runner.run_connected_tests)(self.root, self.env)

    def two_attempts(self, failure=NATIVE_FOCUS):
        self.attempts = [(1, [self.case(failure), self.case(name="other")], None),
                         (0, [self.case(), self.case(name="other")], None)]


class ConnectedTestsRecoveryTest(ConnectedTestsFixture):
    def test_full_inventory_is_independent_of_lane_filters_and_preserved_outside_xml_reports(self):
        self.env["INSTRUMENTATION_COLLECT_FULL_INVENTORY"] = "true"
        self.env["INSTRUMENTATION_MODULE_TASKS"] = ":database:connectedDebugAndroidTest"
        self.write_instrumented_source("modules/database")
        self.env["INSTRUMENTATION_APP_ARGUMENTS"] += " -Pandroid.testInstrumentationRunnerArguments.notClass=OmittedTest"
        self.inventory = [("ExampleTest", "focusCase"), ("OmittedTest", "missingFromRoutes")]
        self.attempts = [(0, [self.case()], None)]
        self.assertEqual(self.run_fixture(), 0)
        inventory = self.root / "build/reports/emulator-host/expected-instrumentation.json"
        self.assertTrue(inventory.is_file(), "a successful lane must retain the independent inventory")
        self.assertEqual(json.loads(inventory.read_text()), {
            "app": ["ExampleTest#focusCase", "OmittedTest#missingFromRoutes"],
            "libraries": ["modules/database:ExampleTest#libraryCase"],
        })
        discovery = [c for c in self.commands if runner.LOG_ONLY in c]
        self.assertEqual(len(discovery), 1)
        self.assertIn("--no-parallel", discovery[0])
        self.assertFalse(any("shardIndex" in a or "numShards" in a or "notClass=" in a for c in discovery for a in c))
        self.assertEqual(len(list(self.root.rglob("TEST-*.xml"))), 2)

    def test_full_inventory_batches_all_source_discovered_libraries_and_cleans_reports_before_and_after(self):
        libraries = ("database", "local", "ltwlan", "playback/runtime", "sync")
        tasks = [f":{name.replace('/', ':')}:connectedDebugAndroidTest" for name in libraries]
        modules = ["app", *(f"modules/{name}" for name in libraries)]
        for module in modules:
            self.write_report([self.case(name="stale")], module)
        for module in modules[1:]:
            self.write_instrumented_source(module)
        self.attempts = [(0, [self.case()], None)]

        def enumerate_tests(arguments):
            self.assertFalse(list(self.root.rglob("TEST-*.xml")), "every selected report must be cleared before Gradle")
            return self.execute(arguments, env=self.env).returncode

        runner.collect_full_inventory(self.root, tasks, enumerate_tests)
        self.assertEqual(self.inventory_runs, 1)
        self.assertEqual(self.commands[0][1:7], [":app:connectedDebugAndroidTest", *tasks])
        self.assertIn("--no-parallel", self.commands[0])
        self.assertIn(runner.LOG_ONLY, self.commands[0])
        self.assertTrue(any("notAnnotation=" in argument for argument in self.commands[0]))
        self.assertFalse(any("shardIndex" in argument or "numShards" in argument or "Class=" in argument
                             for argument in self.commands[0]))
        self.assertFalse(list(self.root.rglob("TEST-*.xml")), "discovery XML must not be counted as executed tests")
        inventory = self.root / "build/reports/emulator-host/expected-instrumentation.json"
        self.assertEqual(json.loads(inventory.read_text()), {
            "app": ["ExampleTest#focusCase"],
            "libraries": sorted(f"modules/{module}:ExampleTest#libraryCase" for module in libraries),
        })
        archive = self.root / "build/reports/emulator-host/full-instrumentation-inventory.zip"
        with zipfile.ZipFile(archive) as evidence:
            self.assertEqual(set(evidence.namelist()), {
                f"{module}/build/outputs/androidTest-results/connected/debug/TEST-result.xml" for module in modules
            })

    def test_failed_inventory_batch_archives_partial_reports_without_creating_an_expected_inventory(self):
        self.write_instrumented_source("modules/database")
        commands = []

        def failed_batch(arguments):
            commands.append(arguments)
            self.write_report([self.case()])
            self.write_report([self.case("java.lang.AssertionError: listing failed")], "modules/database")
            return 7

        with self.assertRaisesRegex(ValueError, "complete test inventory"):
            runner.collect_full_inventory(self.root, [":database:connectedDebugAndroidTest"], failed_batch)
        self.assertEqual(len(commands), 1)
        self.assertIn(":app:connectedDebugAndroidTest", commands[0])
        self.assertIn(":database:connectedDebugAndroidTest", commands[0])
        self.assertFalse((self.root / "build/reports/emulator-host/expected-instrumentation.json").exists())
        archive = self.root / "build/reports/emulator-host/full-instrumentation-inventory.zip"
        with zipfile.ZipFile(archive) as evidence:
            self.assertEqual(set(evidence.namelist()), {
                f"{module}/build/outputs/androidTest-results/connected/debug/TEST-result.xml"
                for module in ("app", "modules/database")
            })
        self.assertEqual(len(list(self.root.rglob("TEST-*.xml"))), 2)

    def test_successful_inventory_command_cannot_omit_one_library_report(self):
        libraries = ("database", "local", "ltwlan", "playback/runtime", "sync")
        tasks = [f":{name.replace('/', ':')}:connectedDebugAndroidTest" for name in libraries]
        for name in libraries:
            self.write_instrumented_source(f"modules/{name}")
        commands = []

        def incomplete_batch(arguments):
            commands.append(arguments)
            self.write_report([self.case()])
            for name in libraries[:-1]:
                self.write_report([self.case(name="listedCase")], f"modules/{name}")
            return 0

        with self.assertRaisesRegex(ValueError, "Missing testcase reports: modules/sync"):
            runner.collect_full_inventory(self.root, tasks, incomplete_batch)
        self.assertEqual(len(commands), 1)
        self.assertFalse((self.root / "build/reports/emulator-host/expected-instrumentation.json").exists())
        archive = self.root / "build/reports/emulator-host/full-instrumentation-inventory.zip"
        with zipfile.ZipFile(archive) as evidence:
            self.assertEqual(len(evidence.namelist()), 5)

    def test_full_inventory_rejects_a_sync_library_omitted_from_the_lane(self):
        self.env["INSTRUMENTATION_COLLECT_FULL_INVENTORY"] = "true"
        self.env["INSTRUMENTATION_MODULE_TASKS"] = (
            ":database:connectedDebugAndroidTest :local:connectedDebugAndroidTest "
            ":ltwlan:connectedDebugAndroidTest :playback:runtime:connectedDebugAndroidTest"
        )
        for module in ("database", "local", "ltwlan", "playback/runtime", "sync"):
            self.write_instrumented_source(f"modules/{module}")
        self.attempts = [(0, [self.case()], None)]
        self.assertNotEqual(self.run_fixture(), 0)
        self.assertEqual(self.commands, [], "missing library routing must fail before enumerating any tests")
        self.assertIn("modules/sync", self.stdout.getvalue())

    def test_full_inventory_rejects_an_unregistered_library_with_kotlin_test_sources(self):
        self.env["INSTRUMENTATION_COLLECT_FULL_INVENTORY"] = "true"
        self.write_instrumented_source("modules/future/logic", "kotlin")
        self.attempts = [(0, [self.case()], None)]
        self.assertNotEqual(self.run_fixture(), 0)
        self.assertEqual(self.commands, [])
        self.assertIn("Unregistered", self.stdout.getvalue())
        self.assertIn("modules/future/logic", self.stdout.getvalue())

    def test_source_route_discovery_ignores_generated_projects_and_non_source_assets(self):
        self.env["INSTRUMENTATION_COLLECT_FULL_INVENTORY"] = "true"
        self.env["INSTRUMENTATION_MODULE_TASKS"] = ":database:connectedDebugAndroidTest"
        self.write_instrumented_source("modules/database")
        self.write_instrumented_source("modules/database/build/generated-project")
        self.write_instrumented_source("modules/database/.gradle/generated-project")
        self.write_instrumented_source("modules/assets-only", filename="README.md")
        self.attempts = [(0, [self.case()], None)]
        self.assertEqual(self.run_fixture(), 0)
        inventory = self.root / "build/reports/emulator-host/expected-instrumentation.json"
        self.assertEqual(json.loads(inventory.read_text())["libraries"], ["modules/database:ExampleTest#libraryCase"])

    def test_inventory_discovery_failure_prevents_test_success(self):
        self.env["INSTRUMENTATION_COLLECT_FULL_INVENTORY"] = "true"
        self.inventory_result = 7
        self.attempts = [(0, [self.case()], None)]
        self.assertNotEqual(self.run_fixture(), 0)
        self.assertEqual(self.app_runs, 0)

    def test_focus_failure_replays_the_entire_lane_and_archives_original_evidence(self):
        self.env["INSTRUMENTATION_MODULE_TASKS"] = ":database:connectedDebugAndroidTest"
        self.two_attempts()
        source = self.root / "app/src/fixture.kt"
        source.parent.mkdir(parents=True)
        source.write_text("preserve source")

        def evidence_files():
            html = self.root / "app/build/reports/androidTests/connected/index.html"
            html.parent.mkdir(parents=True)
            html.write_text("first failure report")
            (self.output() / "logcat-first-case.txt").write_text("first failure log")

        self.attempts[0] = (1, self.attempts[0][1], evidence_files)
        self.assertEqual(self.run_fixture(), 0)
        self.assertEqual((self.module_runs, self.app_runs), (2, 2))
        gradle = [command for command in self.commands if command[0] == "./gradlew"]
        self.assertEqual(gradle[:2], gradle[2:])
        self.assertIn("-Pandroid.testInstrumentationRunnerArguments.notAnnotation=moe.ouom.neriplayer.testing.ManualInstrumentedTest", gradle[1])
        self.assertIn("-Pandroid.testInstrumentationRunnerArguments.shardIndex=2", gradle[1])
        self.assertIn("--no-daemon", gradle[1])
        self.assertIn("-Pkotlin.compiler.execution.strategy=in-process", gradle[1])
        self.assertEqual([c for c in self.commands if c[0] == "adb"], [
            ["adb", "-s", "emulator-5554", "shell", "am", "force-stop", "moe.ouom.neriplayer.debug"],
            ["adb", "-s", "emulator-5554", "shell", "am", "start", "-W", "-a", "android.settings.SETTINGS"],
        ])
        archive = self.root / "build/reports/emulator-host/focus-recovery-attempt-1.zip"
        with zipfile.ZipFile(archive) as evidence:
            first_report = ET.fromstring(evidence.read("app/build/outputs/androidTest-results/connected/debug/TEST-result.xml"))
            self.assertEqual(first_report.find("testcase/failure").text, NATIVE_FOCUS)
            self.assertIn("modules/database/build/outputs/androidTest-results/connected/debug/TEST-result.xml", evidence.namelist())
            self.assertEqual(evidence.read("app/build/reports/androidTests/connected/index.html"), b"first failure report")
            self.assertEqual(evidence.read("app/build/outputs/androidTest-results/connected/debug/logcat-first-case.txt"), b"first failure log")
        self.assertEqual(len(list(self.root.rglob("TEST-*.xml"))), 2)
        self.assertEqual(source.read_text(), "preserve source")

    def test_only_exact_focus_exceptions_allow_recovery(self):
        for message in [ROOT_FOCUS, NATIVE_FOCUS,
                        NATIVE_FOCUS.replace("原生触摸", "原生返回")]:
            with self.subTest(message=message):
                self.app_runs = 0
                self.two_attempts(message)
                self.assertEqual(self.run_fixture(), 0)
                self.assertEqual(self.app_runs, 2)

    def test_business_assertions_unknown_failures_and_generic_timeouts_never_retry(self):
        for message in ["java.lang.AssertionError: expected:<MAIN> but was:<EDIT_INFO>",
                        "unknown.Error: missing focus", "androidx.compose.ui.test.ComposeTimeoutException: timeout",
                        "java.lang.AssertionError: " + ROOT_FOCUS, "", NATIVE_FOCUS + ", extra=true",
                        NATIVE_FOCUS.replace("attached=true", "attached=false")]:
            with self.subTest(message=message):
                self.app_runs = 0
                self.two_attempts(message)
                self.assertNotEqual(self.run_fixture(), 0)
                self.assertEqual(self.app_runs, 1)

    def test_mixed_focus_and_business_failures_do_not_retry(self):
        self.attempts = [(1, [self.case(ROOT_FOCUS), self.case("java.lang.AssertionError: wrong state", "business")], None)]
        self.assertNotEqual(self.run_fixture(), 0)
        self.assertEqual(self.app_runs, 1)

    def test_explicit_exception_type_cannot_disguise_an_assertion_or_error(self):
        for tag, attributes in [("failure", {"type": "java.lang.AssertionError"}), ("error", {})]:
            with self.subTest(tag=tag):
                self.app_runs = 0
                self.attempts = [(1, [("ExampleTest", "focusCase", (tag, attributes, ROOT_FOCUS))], None)]
                self.assertNotEqual(self.run_fixture(), 0)
                self.assertEqual(self.app_runs, 1)

    def test_missing_malformed_duplicate_or_incomplete_reports_do_not_retry(self):
        for customize in [lambda: (self.output() / "TEST-result.xml").unlink(),
                          lambda: (self.output() / "TEST-result.xml").write_text("<testsuite>"),
                          lambda: self.write_report([self.case(ROOT_FOCUS), self.case(ROOT_FOCUS)]),
                          lambda: self.write_report([(None, "focusCase", ("failure", {}, ROOT_FOCUS))])]:
            with self.subTest(customize=customize):
                self.app_runs = 0
                self.attempts = [(1, [self.case(ROOT_FOCUS)], customize)]
                self.assertNotEqual(self.run_fixture(), 0)
                self.assertEqual(self.app_runs, 1)

    def test_nonzero_gradle_without_a_real_focus_failure_does_not_retry(self):
        for cases in [[self.case()], [self.case("org.junit.AssumptionViolatedException: unsupported host")]]:
            with self.subTest(cases=cases):
                self.app_runs = 0
                self.attempts = [(1, cases, None)]
                self.assertNotEqual(self.run_fixture(), 0)
                self.assertEqual(self.app_runs, 1)

    def test_a_lane_without_app_arguments_runs_the_libraries_only(self):
        self.env["INSTRUMENTATION_MODULE_TASKS"] = ":database:connectedDebugAndroidTest"
        self.env["INSTRUMENTATION_APP_ARGUMENTS"] = ""
        self.assertEqual(self.run_fixture(), 0)
        self.assertEqual((self.module_runs, self.app_runs), (1, 0))
        self.module_result = 7
        self.assertEqual(self.run_fixture(), 7)
        self.assertEqual((self.module_runs, self.app_runs), (2, 0))

    def test_libraries_that_skipped_everything_are_no_success(self):
        self.env["INSTRUMENTATION_MODULE_TASKS"] = ":database:connectedDebugAndroidTest"
        self.env["INSTRUMENTATION_APP_ARGUMENTS"] = ""
        self.case = lambda *_, **__: ("LibraryTest", "case", ("skipped", {}, "no screen"))
        self.assertEqual(self.run_fixture(), 1)
        self.assertIn("Every test was skipped in modules/database", self.stdout.getvalue())

    def test_a_lane_that_selects_nothing_is_an_error(self):
        self.env["INSTRUMENTATION_APP_ARGUMENTS"] = ""
        self.assertEqual(self.run_fixture(), 1)
        self.assertEqual(self.commands, [])

    def test_failed_module_does_not_run_app_or_attempt_recovery(self):
        self.env["INSTRUMENTATION_MODULE_TASKS"] = ":database:connectedDebugAndroidTest"
        self.module_result = 7
        self.assertEqual(self.run_fixture(), 7)
        self.assertEqual((self.module_runs, self.app_runs), (1, 0))

    def test_second_failure_is_returned_without_a_third_attempt(self):
        self.two_attempts(ROOT_FOCUS)
        self.attempts[1] = (9, [self.case(ROOT_FOCUS), self.case(name="other")], None)
        self.assertEqual(self.run_fixture(), 9)
        self.assertEqual(self.app_runs, 2)

    def test_recovery_command_failure_prevents_replay(self):
        self.two_attempts()
        self.recovery_result = 4
        self.assertEqual(self.run_fixture(), 4)
        self.assertEqual(self.app_runs, 1)

    def test_successful_replay_must_preserve_every_identity_without_duplicates(self):
        for cases in [[self.case()], [self.case(), self.case()],
                      [self.case(), self.case(name="different")]]:
            with self.subTest(cases=cases):
                self.app_runs = 0
                self.two_attempts()
                self.attempts[1] = (0, cases, None)
                self.assertNotEqual(self.run_fixture(), 0)
                self.assertEqual(self.app_runs, 2)

    def test_replay_cannot_replace_a_focus_failure_with_an_assumption_skip(self):
        self.two_attempts()
        self.attempts[1] = (0, [self.case("org.junit.AssumptionViolatedException: unsupported host"),
                                self.case(name="other")], None)
        self.assertNotEqual(self.run_fixture(), 0)
        self.assertEqual(self.app_runs, 2)

    def test_replay_preserves_library_case_identities_and_rejects_missing_library_xml(self):
        self.env["INSTRUMENTATION_MODULE_TASKS"] = ":database:connectedDebugAndroidTest"
        for customize in [lambda: self.write_report([self.case(name="changed")], "modules/database"),
                          lambda: (self.output("modules/database") / "TEST-result.xml").unlink(),
                          lambda: self.write_report([self.case(), self.case()], "modules/database")]:
            with self.subTest(customize=customize):
                self.app_runs = 0
                self.two_attempts()
                self.attempts[1] = (0, [self.case(), self.case(name="other")], customize)
                self.assertNotEqual(self.run_fixture(), 0)
                self.assertEqual(self.app_runs, 2)

    def test_unchanged_assumptions_remain_allowed_during_focus_recovery(self):
        self.two_attempts()
        assumption = self.case("org.junit.internal.AssumptionViolatedException: tablet only", "tabletCase")
        for _, cases, _ in self.attempts:
            cases.append(assumption)
        self.assertEqual(self.run_fixture(), 0)
        self.assertEqual(self.app_runs, 2)

    def test_a_lane_whose_screen_tests_skipped_themselves_is_replayed_and_named(self):
        dark = [self.case("org.junit.AssumptionViolatedException: 设备当前未点亮屏幕\n\tat org.junit", f"screen{index}")
                for index in range(6)]
        for cases, entry in ((dark + [self.case()], "6 of 7 tests"), (dark[:1], "Every test was skipped in app")):
            with self.subTest(entry):
                self.app_runs = 0
                self.attempts = [(0, cases, None)]
                self.assertNotEqual(self.run_fixture(), 0)
                self.assertIn(entry, self.stdout.getvalue())

    def test_a_single_skipped_test_is_named_with_its_reason(self):
        self.attempts = [(0, [self.case("org.junit.AssumptionViolatedException: 已有播放服务\n\tat org.junit", "busy"), self.case()], None)]
        self.assertEqual(self.run_fixture(), 0)
        self.assertIn("::warning title=Instrumented test was skipped::ExampleTest#busy: 已有播放服务\n", self.stdout.getvalue())

    def test_zero_exit_with_failed_xml_is_not_success(self):
        self.attempts = [(0, [self.case("java.lang.AssertionError: failed")], None)]
        self.assertNotEqual(self.run_fixture(), 0)
        self.assertEqual(self.app_runs, 1)

    def test_physical_or_missing_serial_is_rejected_before_any_command(self):
        for serial in ["PLK110", "", "emulator-5554; echo unsafe"]:
            with self.subTest(serial=serial):
                self.env["ANDROID_SERIAL"] = serial
                self.assertNotEqual(self.run_fixture(), 0)
        self.assertEqual(self.commands, [])

    def write_overlay_log(self, snapshot=OVERLAY_SNAPSHOT, name=OVERLAY_NAME):
        output = self.output() / "test(AVD) - 15"
        output.mkdir(parents=True, exist_ok=True)
        (output / f"logcat-{OVERLAY_CLASS}-{name}.txt").write_text(snapshot)

    def overlay_attempts(self, snapshot=OVERLAY_SNAPSHOT, name=OVERLAY_NAME):
        self.attempts = [(1, [self.case(OVERLAY_TIMEOUT, OVERLAY_NAME, OVERLAY_CLASS)],
                          lambda: self.write_overlay_log(snapshot, name)),
                         (0, [self.case(name=OVERLAY_NAME, class_name=OVERLAY_CLASS)], None)]

    def test_overlay_timeout_retries_only_when_bound_snapshot_proves_focus_is_the_only_failed_condition(self):
        self.overlay_attempts()
        self.assertEqual(self.run_fixture(), 0)
        self.assertEqual(self.app_runs, 2)

    def test_overlay_policy_mismatch_or_unbound_log_never_retries(self):
        for before, after in [("navigationVisible=false", "navigationVisible=true"),
                              ("statusVisible=true", "statusVisible=false"),
                              ("navigationBottom=0", "navigationBottom=24"),
                              ("navigationAnimations=0", "navigationAnimations=1"),
                              ("imeVisible=false", "imeVisible=true"),
                              ("behavior=1\n", "behavior=2\n"),
                              ("attached=true", "attached=false"),
                              ("focused=false", "focused=true"),
                              ("sheet-initial failed", "different-stage failed")]:
            with self.subTest(before=before):
                self.app_runs = 0
                self.overlay_attempts(OVERLAY_SNAPSHOT.replace(before, after))
                self.assertNotEqual(self.run_fixture(), 0)
                self.assertEqual(self.app_runs, 1)
        for name in ["anotherCase", ""]:
            with self.subTest(log_case=name):
                self.app_runs = 0
                self.overlay_attempts(name=name)
                self.assertNotEqual(self.run_fixture(), 0)
                self.assertEqual(self.app_runs, 1)


BUSINESS = "java.lang.AssertionError: expected:<[(true, demo)]> but was:<[]>"
ASSUMPTION = "org.junit.AssumptionViolatedException: tablet only"
CLASS_FILTER = "-Pandroid.testInstrumentationRunnerArguments.class="


class FlakyRetryTest(ConnectedTestsFixture):
    def setUp(self):
        super().setUp()
        self.env[runner.FLAKY_RETRY_LIMIT_ENV] = "3"

    def app_commands(self):
        return [c for c in self.commands if ":app:connectedDebugAndroidTest" in c and runner.LOG_ONLY not in c]

    def final_cases(self):
        report = ET.parse(self.output() / "TEST-result.xml").getroot()
        return report, {case.get("name"): case for case in report.iter("testcase")}

    def test_failed_case_passing_isolated_retry_is_merged_and_reported(self):
        summary = self.root / "summary.md"
        self.env["GITHUB_STEP_SUMMARY"] = str(summary)

        def evidence():
            (self.output() / "logcat-first.txt").write_text("first attempt log")

        self.attempts = [(1, [self.case(BUSINESS, "flaky"), self.case(name="other"),
                              self.case(ASSUMPTION, "tablet")], evidence),
                         (0, [self.case(name="flaky")], None)]
        self.assertEqual(self.run_fixture(), 0)
        self.assertEqual((self.app_runs, self.inventory_runs), (2, 1))
        inventory = next(c for c in self.commands if runner.LOG_ONLY in c)
        self.assertIn("-Pandroid.testInstrumentationRunnerArguments.shardIndex=2", inventory)
        retry = self.app_commands()[1]
        self.assertIn(CLASS_FILTER + "ExampleTest#flaky", retry)
        self.assertFalse(any("shardIndex" in argument for argument in retry))
        self.assertIn("-Pandroid.testInstrumentationRunnerArguments.notAnnotation="
                      "moe.ouom.neriplayer.testing.ManualInstrumentedTest", retry)
        self.assertEqual([c for c in self.commands if c[0] == "adb"], [
            ["adb", "-s", "emulator-5554", "get-state"],
            *runner.recovery_commands("emulator-5554"),
        ])
        report, cases = self.final_cases()
        self.assertEqual(set(cases), {"flaky", "other", "tablet"})
        self.assertIsNone(cases["flaky"].find("failure"))
        self.assertEqual(cases["tablet"].find("failure").text, ASSUMPTION)
        self.assertEqual(report.get("failures"), "1")
        self.assertEqual((self.output() / "logcat-first.txt").read_text(), "first attempt log")
        host = self.root / "build/reports/emulator-host"
        with zipfile.ZipFile(host / "flaky-retry-attempt-1.zip") as first:
            original = ET.fromstring(first.read("app/build/outputs/androidTest-results/connected/debug/TEST-result.xml"))
            self.assertEqual(original.find("testcase/failure").text, BUSINESS)
        with zipfile.ZipFile(host / "flaky-retry-inventory.zip") as listed:
            self.assertEqual(listed.namelist(), ["app/build/outputs/androidTest-results/connected/debug/TEST-result.xml"])
        with zipfile.ZipFile(host / "flaky-retry-attempt-2.zip") as second:
            self.assertEqual(second.namelist(),
                             ["case-1/app/build/outputs/androidTest-results/connected/debug/TEST-result.xml"])
        self.assertEqual(len(list(self.root.rglob("TEST-*.xml"))), 1)
        self.assertIn("::warning title=Flaky instrumented test::ExampleTest#flaky", self.stdout.getvalue())
        self.assertIn("`ExampleTest#flaky`", summary.read_text())

    def test_each_failed_case_and_error_gets_its_own_isolated_retry(self):
        self.attempts = [(1, [self.case(BUSINESS, "first"), ("ExampleTest", "crash", ("error", {}, "Process crashed")),
                              self.case(name="other")], None),
                         (0, [self.case(name="first")], None),
                         (0, [self.case(name="crash")], None)]
        self.assertEqual(self.run_fixture(), 0)
        self.assertEqual(self.app_runs, 3)
        self.assertIn(CLASS_FILTER + "ExampleTest#first", self.app_commands()[1])
        self.assertIn(CLASS_FILTER + "ExampleTest#crash", self.app_commands()[2])
        report, cases = self.final_cases()
        self.assertTrue(all(not list(case) for case in cases.values()))
        self.assertEqual((report.get("failures"), report.get("errors")), ("0", "0"))

    def test_retry_that_does_not_cleanly_pass_fails_and_keeps_first_attempt_reports(self):
        for retry in [(1, [self.case(BUSINESS, "flaky")], None),
                      (0, [self.case(BUSINESS, "flaky")], None),
                      (1, [self.case(name="flaky")], None),
                      (0, [self.case(ASSUMPTION, "flaky")], None),
                      (0, [self.case(name="different")], None),
                      (0, [self.case(name="flaky"), self.case(name="other")], None),
                      (0, [self.case(name="flaky")], lambda: (self.output() / "TEST-result.xml").unlink())]:
            with self.subTest(retry=retry):
                self.app_runs = 0
                self.attempts = [(1, [self.case(BUSINESS, "flaky"), self.case(name="other")], None), retry]
                self.assertNotEqual(self.run_fixture(), 0)
                self.assertEqual(self.app_runs, 2)
                _, cases = self.final_cases()
                self.assertEqual(set(cases), {"flaky", "other"})
                self.assertEqual(cases["flaky"].find("failure").text, BUSINESS)
                self.assertNotIn("::warning", self.stdout.getvalue())

    def test_retry_is_skipped_when_disabled_over_limit_offline_or_unsafe(self):
        scenarios = [
            ({runner.FLAKY_RETRY_LIMIT_ENV: "0"}, "", [self.case(BUSINESS, "flaky")]),
            ({runner.FLAKY_RETRY_LIMIT_ENV: "1"}, "device", [self.case(BUSINESS, "a"), self.case(BUSINESS, "b")]),
            ({}, "", [self.case(BUSINESS, "flaky")]),
            ({}, "offline", [self.case(BUSINESS, "flaky")]),
            ({}, "device", [self.case(BUSINESS, "flaky[0]")]),
            ({}, "device", [self.case(BUSINESS, "flaky", "Example Test")]),
            ({}, "device", [self.case(ASSUMPTION, "tablet")]),
        ]
        for overrides, state, cases in scenarios:
            with self.subTest(overrides=overrides, state=state, cases=cases):
                self.app_runs = 0
                self.commands = []
                self.env.update(overrides)
                self.device_state = state
                self.attempts = [(1, cases, None)]
                self.assertNotEqual(self.run_fixture(), 0)
                self.assertEqual(self.app_runs, 1)
                self.assertNotIn(runner.recovery_commands("emulator-5554")[0], self.commands)

    def test_retry_requires_proof_that_the_first_attempt_ran_the_complete_lane(self):
        status = self.root / runner.LANE_STATUS
        lane = runner.run_connected_tests

        def then_drop_emulator(root, env):
            try:
                return lane(root, env)
            finally:
                self.device_state = ""

        complete = [("ExampleTest", "flaky"), ("ExampleTest", "other")]
        for label, inventory, inventory_result, verdict in [
            ("crash truncated the lane", [*complete, ("ExampleTest", "later")], 0, "failed"),
            ("lane ran an unlisted case", complete[:1], 0, "failed"),
            ("inventory could not be listed", complete, 1, "device-lost"),
        ]:
            with self.subTest(label):
                self.app_runs = self.inventory_runs = 0
                self.device_state = "device"
                self.inventory, self.inventory_result = inventory, inventory_result
                self.attempts = [(1, [self.case(BUSINESS, "flaky"), self.case(name="other")], None),
                                 (0, [self.case(name="flaky")], None)]
                with patch.object(runner, "run_connected_tests", side_effect=then_drop_emulator):
                    self.assertNotEqual(self.run_fixture(runner.main), 0)
                self.assertEqual((self.app_runs, self.inventory_runs), (1, 1))
                self.assertEqual(status.read_text(), verdict + "\n")
                _, cases = self.final_cases()
                self.assertEqual(set(cases), {"flaky", "other"})
                self.assertEqual(cases["flaky"].find("failure").text, BUSINESS)
                self.assertNotIn("::warning", self.stdout.getvalue())

    def test_invalid_retry_limit_fails_before_any_command(self):
        self.env[runner.FLAKY_RETRY_LIMIT_ENV] = "three"
        self.assertEqual(self.run_fixture(), 1)
        self.assertEqual(self.commands, [])

    def test_main_records_whether_a_failure_lost_the_emulator(self):
        status = self.root / runner.LANE_STATUS
        for result, state, serial, verdict in [(0, "device", "emulator-5554", "passed"),
                                               (1, "device", "emulator-5554", "failed"),
                                               (1, "", "emulator-5554", "device-lost"),
                                               (1, "", "PLK110", "failed")]:
            with self.subTest(verdict=verdict, serial=serial):
                self.env["ANDROID_SERIAL"] = serial
                self.device_state = state
                with patch.object(runner, "run_connected_tests", return_value=result):
                    self.assertEqual(self.run_fixture(runner.main), result)
                self.assertEqual(status.read_text(), verdict + "\n")

    def test_confirmed_test_failure_stays_failed_when_the_emulator_drops_afterwards(self):
        status = self.root / runner.LANE_STATUS
        lane = runner.run_connected_tests

        def then_drop_emulator(root, env):
            try:
                return lane(root, env)
            finally:
                self.device_state = ""

        first = (1, [self.case(BUSINESS, "flaky"), self.case(name="other")], None)
        unlink = lambda: (self.output() / "TEST-result.xml").unlink()
        scenarios = {
            "over limit": ([(1, [self.case(BUSINESS, name) for name in "abcd"], None)], 1, "failed"),
            "unsafe identity": ([(1, [self.case(BUSINESS, "flaky[0]")], None)], 1, "failed"),
            "retry failed": ([first, (1, [self.case(BUSINESS, "flaky")], None)], 2, "failed"),
            "retry skipped": ([first, (0, [self.case(ASSUMPTION, "flaky")], None)], 2, "failed"),
            "retry lost its report": ([first, (1, [self.case(name="flaky")], unlink)], 2, "device-lost"),
        }
        for label, (attempts, app_runs, verdict) in scenarios.items():
            with self.subTest(label):
                self.app_runs = 0
                self.device_state = "device"
                self.attempts = attempts
                with patch.object(runner, "run_connected_tests", side_effect=then_drop_emulator):
                    self.assertNotEqual(self.run_fixture(runner.main), 0)
                self.assertEqual(self.app_runs, app_runs)
                self.assertEqual(status.read_text(), verdict + "\n")



class FirstEmulatorArchiveTest(ConnectedTestsFixture):
    def test_failed_lane_evidence_is_archived_and_cleared_for_a_fresh_emulator(self):
        self.env["INSTRUMENTATION_MODULE_TASKS"] = ":database:connectedDebugAndroidTest"
        self.env["GITHUB_STEP_SUMMARY"] = str(self.root / "summary.md")
        self.write_report([self.case(BUSINESS, "flaky"), self.case(ASSUMPTION, "skipped"), self.case(name="ok")])
        self.write_report([self.case(name="libraryCase")], "modules/database")
        host = self.root / runner.EMULATOR_HOST
        (host / "nested").mkdir(parents=True)
        (host / "connected-lane-status.txt").write_text("failed\n")
        (host / "nested/focus-recovery-attempt-1.zip").write_text("evidence")

        self.assertEqual(self.run_fixture(runner.archive_first_emulator), 0)

        self.assertFalse(list(self.root.rglob("TEST-*.xml")), "the replay must be the only counted attempt")
        self.assertEqual({path.name for path in host.rglob("*") if path.is_file()},
                         {"first-emulator-attempt.zip", "first-emulator-failures.json"})
        with zipfile.ZipFile(self.root / runner.FIRST_EMULATOR_ARCHIVE) as evidence:
            self.assertEqual(set(evidence.namelist()), {
                "build/reports/emulator-host/connected-lane-status.txt",
                "build/reports/emulator-host/nested/focus-recovery-attempt-1.zip",
                "app/build/outputs/androidTest-results/connected/debug/TEST-result.xml",
                "modules/database/build/outputs/androidTest-results/connected/debug/TEST-result.xml",
            })
        self.assertIn("Failed on the first emulator::ExampleTest#flaky;", self.stdout.getvalue())
        self.assertNotIn("#skipped", self.stdout.getvalue())
        self.assertNotIn("#ok", self.stdout.getvalue())
        self.assertIn("- `ExampleTest#flaky`", (self.root / "summary.md").read_text())

    def test_lane_lost_before_reports_is_still_archived_and_explained(self):
        host = self.root / runner.EMULATOR_HOST
        host.mkdir(parents=True)
        (host / "connected-lane-status.txt").write_text("not-started\n")
        self.assertEqual(self.run_fixture(runner.archive_first_emulator), 0)
        self.assertIn("no failed testcase was reported", self.stdout.getvalue())
        with zipfile.ZipFile(self.root / runner.FIRST_EMULATOR_ARCHIVE) as evidence:
            self.assertEqual(evidence.namelist(), ["build/reports/emulator-host/connected-lane-status.txt"])

    def test_unreadable_report_is_named_instead_of_aborting_the_replay(self):
        self.output().mkdir(parents=True)
        (self.output() / "TEST-broken.xml").write_text("<testsuite>")
        self.assertEqual(self.run_fixture(runner.archive_first_emulator), 0)
        self.assertIn("app: unreadable report TEST-broken.xml", self.stdout.getvalue())
        self.assertFalse(list(self.root.rglob("TEST-*.xml")))

    def replay(self, *attempts, modules=""):
        """Run the first attempts on one emulator and the last one on a fresh emulator, like the workflow does."""
        self.app_runs = 0
        self.inventory = None
        self.env["INSTRUMENTATION_MODULE_TASKS"] = modules
        self.attempts = list(attempts)
        self.assertEqual(self.run_fixture(runner.main), 1)
        self.assertEqual(self.run_fixture(runner.archive_first_emulator), 0)
        self.assertEqual(self.app_runs, len(attempts) - 1)
        return self.run_fixture(runner.main)

    def test_a_case_that_failed_on_the_first_emulator_has_to_pass_on_the_fresh_one(self):
        first = (1, [self.case(BUSINESS, "one"), self.case(BUSINESS, "two"), self.case(name="ok")], None)
        self.assertEqual(self.replay(first, (0, [self.case(name="one"), self.case(ASSUMPTION, "two"), self.case(name="ok")], None)), 1)
        self.assertIn("ExampleTest#two failed on the first emulator and did not pass on this one", self.stdout.getvalue())
        self.assertEqual((self.root / runner.LANE_STATUS).read_text(), "failed\n")
        self.assertEqual(self.replay(first, (0, [self.case(name="one"), self.case(name="two"), self.case(ASSUMPTION, "ok")], None)), 0)

    def test_a_lane_that_was_not_replayed_needs_nothing_more(self):
        self.attempts = [(0, [self.case(ASSUMPTION, "two"), self.case(name="ok")], None)]
        self.assertEqual(self.run_fixture(runner.main), 0)

    def test_a_focus_failure_that_was_skipped_afterwards_is_not_forgotten(self):
        # 同一台模拟器上为焦点整道重来过一次，留下的报告里那条只剩“跳过”
        focus = (1, [self.case(NATIVE_FOCUS), self.case(name="ok")], None)
        skipped = (0, [self.case(ASSUMPTION), self.case(name="ok")], None)
        self.assertEqual(self.replay(focus, skipped, skipped), 1)
        self.assertIn("ExampleTest#focusCase failed on the first emulator", self.stdout.getvalue())
        self.assertEqual(self.replay(focus, skipped, (0, [self.case(), self.case(name="ok")], None)), 0)

    def test_a_library_case_that_failed_on_the_first_emulator_has_to_pass_as_well(self):
        # 库的用例先跑，失败时这台模拟器上还没轮到 app
        task, library = ":database:connectedDebugAndroidTest", "modules/database"
        self.env["INSTRUMENTATION_MODULE_TASKS"] = task
        self.write_report([self.case(BUSINESS, "stored"), self.case(name="ok")], library)
        self.assertEqual(self.run_fixture(runner.archive_first_emulator), 0)
        self.write_report([self.case()])
        for failure in (ASSUMPTION, None):
            self.write_report([self.case(failure, "stored"), self.case(name="ok")], library)
            cases = runner.read_cases(self.root, ["app", library])
            with patch("sys.stdout", new=io.StringIO()):
                if failure:
                    with self.assertRaisesRegex(ValueError, "ExampleTest#stored failed on the first emulator"):
                        runner.require_executed_lane(self.root, cases)
                else:
                    runner.require_executed_lane(self.root, cases)

    def test_a_class_that_could_not_start_counts_as_passed_when_its_cases_ran_later(self):
        # 整个类没能启动时，报告里没有具体的用例，新模拟器上也不会再出现这个名字
        for name in ("null", "initializationError"):
            for failure, expected in ((ASSUMPTION, 1), (None, 0)):
                with self.subTest(name=name, expected=expected):
                    self.assertEqual(self.replay(
                        (1, [self.case(BUSINESS, name), self.case(name="ok", class_name="OtherTest")], None),
                        (0, [self.case(failure, "one"), self.case(name="ok", class_name="OtherTest")], None)), expected)
        self.assertEqual(self.replay((1, [self.case(BUSINESS, "one"), self.case(name="ok", class_name="OtherTest")], None),
                                     (0, [self.case(name="ok", class_name="OtherTest")], None)), 1)

    def test_a_lost_emulator_is_not_a_case_that_has_to_pass_but_a_crash_of_the_app_stays_red(self):
        # 真实的名字：模拟器中途掉线时，Android 的构建插件在报告里补这样一条
        broken = lambda reason: (1, [self.case(reason, "testRunFailed", class_name="android-test"), self.case(name="ok")], None)
        fine = (0, [self.case(name="ok"), self.case(name="later")], None)
        for reason in ("Test run failed to complete. Expected 45 tests, received 30", "INSTRUMENTATION_ABORTED: System has crashed."):
            with self.subTest(reason):
                self.assertEqual(self.replay(broken(reason), fine), 0)
        for reason in ("Instrumentation run failed due to 'java.lang.IllegalStateException'", "Test run failed to complete. Process crashed.", "Native crash"):
            with self.subTest(reason):
                self.assertEqual(self.replay(broken(reason), fine), 1)
        self.write_report(broken("device offline")[1])
        self.assertEqual(self.run_fixture(runner.archive_first_emulator), 0)
        self.assertIn("Failed on the first emulator::android-test#testRunFailed (device offline);", self.stdout.getvalue())

    def test_a_failure_is_known_when_its_isolated_retry_was_cut_off(self):
        # 单独重跑已经清掉原来的报告，这时作业超时，后面恢复报告的那一步没有机会运行
        self.write_report([self.case(BUSINESS, "one"), self.case(name="ok")])
        with patch("sys.stdout", new=io.StringIO()):
            runner.archive_reports(self.root, ["app"], runner.FLAKY_ARCHIVE)
        runner.clear_reports(self.root, ["app"])
        self.assertEqual(self.run_fixture(runner.archive_first_emulator), 0)
        self.assertEqual([["app", "ExampleTest", "one"]], json.loads((self.root / runner.FIRST_EMULATOR_FAILURES).read_text()))

    def test_an_archive_that_was_cut_off_is_named(self):
        host = self.root / runner.EMULATOR_HOST
        host.mkdir(parents=True)
        (host / runner.FOCUS_ARCHIVE).write_text("half")
        self.write_report([self.case(BUSINESS, "one")])
        self.assertEqual(self.run_fixture(runner.archive_first_emulator), 0)
        self.assertIn(f"app: unreadable report {runner.FOCUS_ARCHIVE}", self.stdout.getvalue())
        self.assertIn("Failed on the first emulator::ExampleTest#one;", self.stdout.getvalue())

    def test_an_isolated_retry_on_the_fresh_emulator_still_counts(self):
        self.env[runner.FLAKY_RETRY_LIMIT_ENV] = "1"
        first = (1, [self.case(BUSINESS, "one"), self.case(BUSINESS, "two")], None)
        again = (1, [self.case(BUSINESS, "one"), self.case(name="two")], None)
        self.attempts = [first]
        self.assertEqual(self.run_fixture(runner.main), 1)
        self.assertEqual(self.run_fixture(runner.archive_first_emulator), 0)
        self.app_runs, self.attempts = 0, [again, (0, [self.case(name="one")], None)]
        self.assertEqual(self.run_fixture(runner.main), 0)


if __name__ == "__main__":
    unittest.main()
