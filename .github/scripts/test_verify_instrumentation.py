import importlib.util
import json
from pathlib import Path
import re
import tempfile
import unittest
import xml.etree.ElementTree as ET

SPEC = importlib.util.spec_from_file_location(
    "verify_instrumentation", Path(__file__).with_name("verify_instrumentation.py")
)
verification = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(verification)

GLASS_CLASS = "moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassInverseMaskParityTest"
LIBRARY_LANE = 11
GLASS_CASES = {
    "productionGraphMatchesFrozenGraphForOpaqueAndTransparentInputs",
    "sameSessionUpdatesDoNotPollutePreviouslyBoundEffects",
    "frozenOracleRespondsToCoverageBlurAndLiquidTieOrder",
}
# 成功的运行里真的被跳过的用例，照报告抄下来：不能从 EXPECTED_SKIPS 生成，不然那份名单被清空、写错时这里照样是绿的
APP = "moe.ouom.neriplayer"
SKIPPED_IN_CI = {
    "app": {
        f"{APP}.activity.MainActivityTabletStartupLayoutTest#firstStartup_disclaimerLeadsToTabletOnboardingWithFixedActions",
        f"{APP}.activity.OldestAndroidJourneyTest#mainPagesOpenAndALocalSongPlays",
        f"{APP}.core.download.execution.server.NavidromeDownloadIntegrationTest#realDownloadsRemainPlayableOfflineAfterRemovingTheirLocalProfile",
        f"{APP}.testing.RestoredLocalPlaybackThreadTest#singleRestoreWhilePlayingPublishesOriginalMetadataToSessionAndNotification",
        f"{APP}.testing.RestoredLocalPlaybackThreadTest#titleAndArtistOnlyEditsWhilePausedReachSessionAndNotificationAfterResuming",
        f"{APP}.ui.MainActivityTabletLyricsEdgeBackTest#cleanPreviewDisabledFirstEdgeReturnsToTheOriginalSettingsDetail",
        f"{APP}.ui.MainActivityTabletLyricsEdgeBackTest#cleanPreviewEnabledFirstEdgeReturnsToTheOriginalSettingsDetail",
        f"{APP}.ui.MainActivityTabletLyricsEdgeBackTest#materialPreviewEnabledFirstEdgeReturnsToTheOriginalSettingsDetail",
        f"{APP}.ui.NowPlayingLandscapeFlowTest#selectedSettingsSearch_opensRealLandscapePlayerWithoutSelectionOverlay",
        f"{APP}.ui.screen.server.MusicServerCatalogIntegrationTest#realCatalogsAndArtistAlbumsSurviveRoomReopenWithoutMetadataRequests",
        f"{APP}.ui.screen.server.NavidromePortableCoverIntegrationTest#realCoverSurvivesSyncRoundTripsAndADifferentLocalProfileUuid",
    },
    "modules/local": {
        f"{APP}.data.stats.PlaybackStatsProductionCapacityTest#roomSessionArchiveRoundTripAndOneChangeUseBoundedPages",
        f"{APP}.data.stats.PlaybackStatsRepositoryReadCaptureTest#olderAndroidUsesTheConsistentFrozenFallbackForWal",
    },
    "modules/playback/runtime": {
        f"{APP}.core.player.engine.HighRatePcmBufferInstrumentedTest#fullBufferSpansRecordedPcmWriteGap",
        f"{APP}.core.player.engine.HighRatePcmBufferInstrumentedTest#halfFullNormalRateBufferSpansRecordedFeedGap",
        f"{APP}.core.player.engine.LocalAudioPlaybackInstrumentedTest#localAudioReachesReadyAndAdvances",
        f"{APP}.core.player.karaoke.KaraokeSeparationDeviceTest#importedModelRemovesVocalsFromStream",
        f"{APP}.core.player.lyrics.align.LyricAlignDeviceTest#wordsStartWhenTheyAreSung",
    },
}
# 和上面几条同在一个类里，每次都真的执行
RUN_IN_CI = {
    "app": f"{APP}.testing.RestoredLocalPlaybackThreadTest#pausedLocalQueueSurvivesIdleServiceShutdownAndForegroundReturn",
    "modules/local": f"{APP}.data.stats.PlaybackStatsRepositoryReadCaptureTest#backupExportUsesWalReadCaptureWithoutFullCopies",
    "modules/playback/runtime": f"{APP}.core.player.engine.LocalAudioPlaybackInstrumentedTest#apeReachesAudioTrackAsPcm",
}


class InstrumentationReportsTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        for shard in range(8):
            self.write(shard, "app", [("ExampleTest", f"case{shard}")])
        for module in verification.LIBRARY_MODULES:
            self.write(LIBRARY_LANE, module, [(f"{module}.Test", "libraryCase")])
        self.write(8, "app", [(verification.LYRICS_CLASS, name) for name in verification.LYRICS_CASES])
        self.write(9, "app", [(verification.ROTATION_CLASS, name) for name in verification.ROTATION_CASES])
        self.write(10, "app", [(GLASS_CLASS, name) for name in GLASS_CASES])
        self.expected = {
            "app": sorted([f"ExampleTest#case{shard}" for shard in range(8)] + [
                f"{class_name}#{name}" for class_name, names in (
                    (verification.LYRICS_CLASS, verification.LYRICS_CASES),
                    (verification.ROTATION_CLASS, verification.ROTATION_CASES),
                    (GLASS_CLASS, GLASS_CASES),
                ) for name in names
            ]),
            "libraries": sorted(f"{module}:{module}.Test#libraryCase" for module in verification.LIBRARY_MODULES),
        }
        self.inventory = self.root / f"android-instrumented-test-reports-{LIBRARY_LANE}/build/reports/emulator-host/expected-instrumentation.json"
        self.inventory.parent.mkdir(parents=True, exist_ok=True)
        self.inventory.write_text(json.dumps(self.expected))

    def write(self, shard, module, cases, skipped=False, result_tag=None, result_text=None, result_type=None, passed=()):
        output = self.root / f"android-instrumented-test-reports-{shard}" / module
        output /= "build/outputs/androidTest-results/connected/debug"
        output.mkdir(parents=True, exist_ok=True)
        suite = ET.Element("testsuite")
        for class_name, name in cases:
            case = ET.SubElement(suite, "testcase", classname=class_name, name=name)
            if skipped:
                ET.SubElement(case, "skipped")
            if result_tag:
                result = ET.SubElement(case, result_tag)
                if result_type is not None:
                    result.set("type", result_type)
                result.text = result_text
        for class_name, name in passed:
            ET.SubElement(suite, "testcase", classname=class_name, name=name)
        ET.ElementTree(suite).write(output / "TEST-result.xml")

    def list_cases(self, group, *identities):
        self.expected[group].extend(identities)
        self.inventory.write_text(json.dumps(self.expected))

    def test_accepts_complete_disjoint_test_routes(self):
        inventory = verification.validate_reports(self.root)
        self.assertEqual(len(inventory["app"]), 16)
        self.assertEqual(len(inventory["libraries"]), 5)

    def test_registered_routes_cover_all_repository_libraries_with_instrumentation_sources(self):
        root = Path(__file__).resolve().parents[2]
        self.assertTrue(verification.validate_library_routes(root, list(verification.MODULE_TASKS)))

    def test_accepts_sync_cases_in_the_library_lane(self):
        cases = [("SyncTransportTest", f"syncCase{index}") for index in range(7)]
        self.write(LIBRARY_LANE, "modules/sync", cases)
        self.expected["libraries"].remove("modules/sync:modules/sync.Test#libraryCase")
        self.expected["libraries"].extend(f"modules/sync:{name}#{method}" for name, method in cases)
        self.inventory.write_text(json.dumps(self.expected))
        inventory = verification.validate_reports(self.root)
        self.assertEqual(len(inventory["libraries"]), 11)


    def test_rejects_ordinary_case_missing_from_a_nonempty_shard(self):
        self.expected["app"].append("ExampleTest#silentlyOmitted")
        self.inventory.write_text(json.dumps(self.expected))
        with self.assertRaisesRegex(ValueError, "Missing.*silentlyOmitted"):
            verification.validate_reports(self.root)

    def test_rejects_library_case_missing_from_a_nonempty_module(self):
        self.expected["libraries"].append("modules/local:LocalTest#silentlyOmitted")
        self.inventory.write_text(json.dumps(self.expected))
        with self.assertRaisesRegex(ValueError, "Missing.*silentlyOmitted"):
            verification.validate_reports(self.root)

    def test_rejects_case_not_in_independently_discovered_inventory(self):
        self.write(0, "app", [("ExampleTest", "case0"), ("ExampleTest", "unlisted")])
        with self.assertRaisesRegex(ValueError, "Unexpected.*unlisted"):
            verification.validate_reports(self.root)

    def test_requires_nonempty_unique_independent_inventory(self):
        for value in [None, {}, {"app": [], "libraries": []},
                      {"app": ["ExampleTest#case0", "ExampleTest#case0"], "libraries": ["library:Test#case"]}]:
            with self.subTest(value=value):
                if value is None:
                    self.inventory.unlink(missing_ok=True)
                else:
                    self.inventory.write_text(json.dumps(value))
                with self.assertRaises((OSError, ValueError)):
                    verification.validate_reports(self.root)

    def test_requires_lan_library_cases_in_the_library_lane(self):
        self.write(LIBRARY_LANE, "modules/ltwlan", [])
        with self.assertRaisesRegex(ValueError, "Missing library tests:.*modules/ltwlan"):
            verification.validate_reports(self.root)

    def test_counts_agp_assumption_failures_without_type_as_skipped(self):
        self.write(0, "app", [("ExampleTest", "case0")], result_tag="failure",
                   result_text="org.junit.AssumptionViolatedException: 需要至少 600dp 可用宽度的平板宿主\n\tat org.junit.Assume.assumeTrue(Assume.java:68)",
                   passed=[("ExampleTest", "ran")])
        self.write(LIBRARY_LANE, "modules/local", [("modules/local.Test", "libraryCase")], result_tag="failure",
                   result_text="org.junit.internal.AssumptionViolatedException: got: <false>, expected: is <true>\n\tat org.junit.Assume.assumeTrue(Assume.java:50)",
                   passed=[("LocalTest", "ran")])
        self.list_cases("app", "ExampleTest#ran")
        self.list_cases("libraries", "modules/local:LocalTest#ran")
        inventory = verification.validate_reports(self.root)
        self.assertEqual(inventory["skipped"], {"ExampleTest#case0", "modules/local:modules/local.Test#libraryCase"})
        self.assertEqual(len(inventory["app"]), 17)
        self.assertEqual(len(inventory["libraries"]), 6)

    def test_explicit_assumption_type_is_authoritative(self):
        self.write(0, "app", [("ExampleTest", "case0")], result_tag="failure",
                   result_type="org.junit.AssumptionViolatedException", result_text="condition not met",
                   passed=[("ExampleTest", "ran")])
        self.list_cases("app", "ExampleTest#ran")
        inventory = verification.validate_reports(self.root)
        self.assertEqual(inventory["skipped"], {"ExampleTest#case0"})

    def test_rejects_unknown_failures_and_assertions_mentioning_assumptions(self):
        for explicit_type, trace in [
            (None, "java.lang.AssertionError: org.junit.AssumptionViolatedException: not a skip"),
            ("java.lang.AssertionError", "org.junit.AssumptionViolatedException: misleading trace"),
            ("unknown.Error", "org.junit.AssumptionViolatedException: misleading trace"),
            (None, "unknown.Error: failed"),
            (None, "org.junit.AssumptionViolatedExceptionExtra: failed"),
            (None, ""),
        ]:
            with self.subTest(explicit_type=explicit_type, trace=trace):
                self.write(0, "app", [("ExampleTest", "case0")], result_tag="failure",
                           result_type=explicit_type, result_text=trace)
                with self.assertRaisesRegex(ValueError, "did not pass"):
                    verification.validate_reports(self.root)

    def test_rejects_errors_even_with_assumption_type(self):
        self.write(0, "app", [("ExampleTest", "case0")], result_tag="error",
                   result_type="org.junit.AssumptionViolatedException", result_text="condition not met")
        with self.assertRaisesRegex(ValueError, "did not pass"):
            verification.validate_reports(self.root)

    def test_all_dedicated_hosts_must_execute_without_assumption_skips(self):
        for shard, class_name, names in [
            (8, verification.LYRICS_CLASS, verification.LYRICS_CASES),
            (9, verification.ROTATION_CLASS, verification.ROTATION_CASES),
            (10, GLASS_CLASS, GLASS_CASES),
        ]:
            with self.subTest(shard=shard):
                self.write(shard, "app", [(class_name, name) for name in names], result_tag="failure",
                           result_text="org.junit.AssumptionViolatedException: missing host")
                with self.assertRaisesRegex(ValueError, "did not pass"):
                    verification.validate_reports(self.root)
                self.write(shard, "app", [(class_name, name) for name in names])

    def test_rejects_library_failures_and_errors(self):
        for result_tag in ["failure", "error"]:
            with self.subTest(result_tag=result_tag):
                self.write(LIBRARY_LANE, "modules/local", [("LocalTest", "case")], result_tag=result_tag,
                           result_text="java.lang.AssertionError: data mismatch")
                with self.assertRaisesRegex(ValueError, "did not pass"):
                    verification.validate_reports(self.root)

    def test_counts_explicit_shared_and_library_skips(self):
        self.write(1, "app", [("ExampleTest", "case1")], skipped=True, passed=[("ExampleTest", "ran")])
        self.write(LIBRARY_LANE, "modules/local", [("modules/local.Test", "libraryCase")], skipped=True, passed=[("LocalTest", "ran")])
        self.list_cases("app", "ExampleTest#ran")
        self.list_cases("libraries", "modules/local:LocalTest#ran")
        inventory = verification.validate_reports(self.root)
        self.assertEqual(inventory["skipped"], {"ExampleTest#case1", "modules/local:modules/local.Test#libraryCase"})

    def test_a_shard_with_a_dark_screen_is_no_success(self):
        names = [f"screen{index}" for index in range(verification.UNEXPECTED_SKIP_LIMIT + 1)]
        self.list_cases("app", "ExampleTest#ran", *(f"ScreenTest#{name}" for name in names))
        for passed, reason in [((("ExampleTest", "case7"), ("ExampleTest", "ran")), "设备当前未点亮屏幕"), ((), "Every test was skipped")]:
            with self.subTest(passed=passed):
                self.write(7, "app", [("ScreenTest", name) for name in names], result_tag="skipped", passed=passed,
                           result_text="org.junit.AssumptionViolatedException: 设备当前未点亮屏幕\n\tat org.junit.Assume")
                with self.assertRaisesRegex(ValueError, f"Shard 7: .*{reason}.*Rerun the job of this shard"):
                    verification.validate_reports(self.root)

    def test_tests_that_never_run_on_these_emulators_do_not_use_up_the_allowance(self):
        few = [f"ServiceTest#busy{index}" for index in range(verification.UNEXPECTED_SKIP_LIMIT)]
        known = {module: [tuple(case.split("#")) for case in sorted(cases)] for module, cases in SKIPPED_IN_CI.items()}
        self.write(3, "app", known["app"] + [tuple(case.split("#")) for case in few], skipped=True, passed=[("ExampleTest", "case3")])
        self.list_cases("app", *SKIPPED_IN_CI["app"], *few)
        for module in ("modules/local", "modules/playback/runtime"):
            self.write(LIBRARY_LANE if module != "app" else 0, module, known[module], skipped=True, passed=[(f"{module}.Test", "libraryCase")])
            self.list_cases("libraries", *(f"{module}:{case}" for case in SKIPPED_IN_CI[module]))
        self.assertEqual(sum(map(len, known.values())) + len(few), len(verification.validate_reports(self.root)["skipped"]))

    def test_only_the_tests_that_cannot_run_are_exempt(self):
        def unexpected(module, test):
            skipped = ET.fromstring("<testcase><skipped/></testcase>")
            return verification.require_executed_tests({(module, *test.split("#")): skipped, (module, "ExampleTest", "ran"): ET.Element("testcase")})

        for module, tests in SKIPPED_IN_CI.items():
            for test in tests:
                with self.subTest(test):
                    self.assertEqual({}, unexpected(module, test))
        for module, test in RUN_IN_CI.items():
            with self.subTest(test):
                self.assertEqual({test: "no reason given"}, unexpected(module, test))
        listed = {name for tests in SKIPPED_IN_CI.values() for test in tests for name in (test, test.split("#")[0])}
        self.assertEqual(set(), verification.EXPECTED_SKIPS - listed, "a test that needs an exemption belongs into SKIPPED_IN_CI as well")

    def test_every_exempt_test_still_exists(self):
        root = Path(__file__).resolve().parents[2]
        for module, tests in SKIPPED_IN_CI.items():
            for test in sorted(tests | {RUN_IN_CI[module]}):
                with self.subTest(test):
                    class_name, name = test.split("#")
                    source = root / module / "src/androidTest/java" / f"{class_name.replace('.', '/')}.kt"
                    self.assertRegex(source.read_text(encoding="utf-8"), rf"\bfun {name}\(")

    def test_rejects_duplicate_shared_cases(self):
        self.write(1, "app", [("ExampleTest", "case0")])
        with self.assertRaisesRegex(ValueError, "duplicate"):
            verification.validate_reports(self.root)

    def test_rejects_missing_lane(self):
        path = self.root / "android-instrumented-test-reports-3"
        (path / "app/build/outputs/androidTest-results/connected/debug/TEST-result.xml").unlink()
        with self.assertRaisesRegex(ValueError, "no app test"):
            verification.validate_reports(self.root)

    def test_rejects_host_class_in_shared_shard(self):
        self.write(1, "app", [(verification.LYRICS_CLASS, "unexpected")])
        with self.assertRaisesRegex(ValueError, "dedicated host"):
            verification.validate_reports(self.root)

    def test_rejects_skipped_host_case(self):
        self.write(9, "app", [(verification.ROTATION_CLASS, name) for name in verification.ROTATION_CASES], skipped=True)
        with self.assertRaisesRegex(ValueError, "did not pass"):
            verification.validate_reports(self.root)

    def test_rejects_missing_glass_host_lane(self):
        path = self.root / "android-instrumented-test-reports-10"
        (path / "app/build/outputs/androidTest-results/connected/debug/TEST-result.xml").unlink()
        with self.assertRaisesRegex(ValueError, "no app test"):
            verification.validate_reports(self.root)

    def test_rejects_each_missing_glass_method(self):
        for missing in GLASS_CASES:
            with self.subTest(missing=missing):
                self.write(10, "app", [(GLASS_CLASS, name) for name in GLASS_CASES - {missing}])
                with self.assertRaisesRegex(ValueError, "incomplete dedicated host"):
                    verification.validate_reports(self.root)

    def test_rejects_duplicate_glass_method(self):
        cases = [(GLASS_CLASS, name) for name in GLASS_CASES]
        self.write(10, "app", cases + [cases[0]])
        with self.assertRaisesRegex(ValueError, "incomplete dedicated host|duplicate"):
            verification.validate_reports(self.root)

    def test_rejects_skipped_glass_methods(self):
        self.write(10, "app", [(GLASS_CLASS, name) for name in GLASS_CASES], skipped=True)
        with self.assertRaisesRegex(ValueError, "did not pass"):
            verification.validate_reports(self.root)

    def test_rejects_glass_failures_and_errors(self):
        for result_tag in ["failure", "error"]:
            with self.subTest(result_tag=result_tag):
                self.write(10, "app", [(GLASS_CLASS, name) for name in GLASS_CASES],
                           result_tag=result_tag, result_text="java.lang.AssertionError: pixels differ")
                with self.assertRaisesRegex(ValueError, "did not pass"):
                    verification.validate_reports(self.root)

    def test_rejects_glass_class_in_shared_shards(self):
        self.write(1, "app", [(GLASS_CLASS, "unexpected")])
        with self.assertRaisesRegex(ValueError, "dedicated host"):
            verification.validate_reports(self.root)

    def test_rejects_unexpected_class_in_glass_host(self):
        self.write(10, "app", [("ExampleTest", name) for name in GLASS_CASES])
        with self.assertRaisesRegex(ValueError, "incomplete dedicated host"):
            verification.validate_reports(self.root)

    def test_the_library_lane_runs_no_app_test(self):
        self.write(LIBRARY_LANE, "app", [("ExampleTest", "again")])
        with self.assertRaisesRegex(ValueError, "Unexpected app tests"):
            verification.validate_reports(self.root)

    def test_a_dark_screen_in_the_library_lane_is_no_success(self):
        self.write(LIBRARY_LANE, "modules/database", [("DatabaseTest", f"case{index}") for index in range(8)], skipped=True)
        with self.assertRaisesRegex(ValueError, f"Shard {LIBRARY_LANE}: .*Rerun the job of this shard"):
            verification.validate_reports(self.root)

    def test_rejects_library_tests_outside_their_lane(self):
        self.write(2, "modules/database", [("DatabaseTest", "case")])
        with self.assertRaisesRegex(ValueError, "library tests"):
            verification.validate_reports(self.root)

    def test_the_lanes_of_the_workflow_run_every_shared_case_once_and_share_twelve_retries(self):
        workflow = (Path(__file__).parents[1] / "workflows/android_ci.yml").read_text(encoding="utf-8")
        lanes = [(int(count), int(index)) for count, index in
                 re.findall(r"numShards=(\d+)\s+-P\S+\.shardIndex=(\d+)", workflow)]
        self.assertEqual(8, len(lanes))
        libraries = re.findall(r"module_tests: >-\n((?: +:\S.*\n)+) +app_test_arguments: (.*)\n", workflow)
        self.assertEqual([(set(verification.MODULE_TASKS), '""')], [(set(tasks.split()), arguments) for tasks, arguments in libraries])
        self.assertIn(f"FULL_INVENTORY: ${{{{ matrix.shard == {LIBRARY_LANE} ", workflow)
        for case in range(840):
            self.assertEqual(1, sum(case % count == index for count, index in lanes), case)
        shared, retries = map(int, re.search(r"FLAKY_RETRY_LIMIT: \$\{\{ matrix\.shard < (\d+) && (\d+) ", workflow).groups())
        self.assertEqual(len(lanes), shared)
        self.assertLessEqual(shared * retries, 12, "more shards must not let more failed tests pass on a second try")


if __name__ == "__main__":
    unittest.main()
