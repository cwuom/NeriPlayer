"""Check that all emulator lanes report complete, disjoint test routes."""

import argparse
import json
import os
from pathlib import Path
import xml.etree.ElementTree as ET


LYRICS_CLASS = "moe.ouom.neriplayer.ui.screen.tab.settings.component.floating.SettingsExternalLyricsPageTouchTest"
ROTATION_CLASS = "moe.ouom.neriplayer.activity.MainActivityRotationContinuityTest"
GLASS_CLASS = "moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassInverseMaskParityTest"
LYRICS_CASES = {
    "cleanExternalLyricsPageBottomRowsReceiveNativeTouchesWithMiniPlayer",
    "cleanExternalLyricsPageBottomRowsReceiveNativeTouchesAtExpandedUiDensity",
    "cleanExternalLyricsPageAllControlsPersistNativeTouchesAtExpandedUiDensity",
}
ROTATION_CASES = {
    "cleanPlayerRotationPreservesSettingsDraftScrollAndBackDepth",
    "materialPlayerRotationPreservesSettingsDraftScrollAndBackDepth",
}
GLASS_CASES = {
    "productionGraphMatchesFrozenGraphForOpaqueAndTransparentInputs",
    "sameSessionUpdatesDoNotPollutePreviouslyBoundEffects",
    "frozenOracleRespondsToCoverageBlurAndLiquidTieOrder",
}
MODULE_TASKS = {
    ":database:connectedDebugAndroidTest": "modules/database",
    ":local:connectedDebugAndroidTest": "modules/local",
    ":ltwlan:connectedDebugAndroidTest": "modules/ltwlan",
    ":playback:runtime:connectedDebugAndroidTest": "modules/playback/runtime",
    ":sync:connectedDebugAndroidTest": "modules/sync",
}
LIBRARY_MODULES = set(MODULE_TASKS.values())
EXPECTED_INVENTORY = "build/reports/emulator-host/expected-instrumentation.json"
ASSUMPTION_TYPES = {
    "org.junit.AssumptionViolatedException",
    "org.junit.internal.AssumptionViolatedException",
}
# 这些用例在 CI 的竖屏手机模拟器（API 35）上本来就不执行，写类名表示整个类
EXPECTED_SKIPS = {
    # 要平板或横屏
    "moe.ouom.neriplayer.activity.MainActivityTabletStartupLayoutTest",
    "moe.ouom.neriplayer.ui.MainActivityTabletLyricsEdgeBackTest",
    "moe.ouom.neriplayer.ui.NowPlayingLandscapeFlowTest",
    # 要别的系统版本，兼容性作业里另外跑
    "moe.ouom.neriplayer.activity.OldestAndroidJourneyTest",
    "moe.ouom.neriplayer.data.stats.PlaybackStatsRepositoryReadCaptureTest#olderAndroidUsesTheConsistentFrozenFallbackForWal",
    "moe.ouom.neriplayer.testing.RestoredLocalPlaybackThreadTest#singleRestoreWhilePlayingPublishesOriginalMetadataToSessionAndNotification",
    "moe.ouom.neriplayer.testing.RestoredLocalPlaybackThreadTest#titleAndArtistOnlyEditsWhilePausedReachSessionAndNotificationAfterResuming",
    # 要本机的服务器、文件，或者手动加参数
    "moe.ouom.neriplayer.core.download.execution.server.NavidromeDownloadIntegrationTest",
    "moe.ouom.neriplayer.core.player.engine.HighRatePcmBufferInstrumentedTest",
    "moe.ouom.neriplayer.core.player.engine.LocalAudioPlaybackInstrumentedTest#localAudioReachesReadyAndAdvances",
    "moe.ouom.neriplayer.core.player.karaoke.KaraokeSeparationDeviceTest",
    "moe.ouom.neriplayer.core.player.lyrics.align.LyricAlignDeviceTest",
    "moe.ouom.neriplayer.data.stats.PlaybackStatsProductionCapacityTest",
    "moe.ouom.neriplayer.ui.screen.server.MusicServerCatalogIntegrationTest",
    "moe.ouom.neriplayer.ui.screen.server.NavidromePortableCoverIntegrationTest",
}
# 名单以外偶尔也会跳过一两个（前一个用例的播放服务还没退出），成功的运行里一个分片最多 2 个
UNEXPECTED_SKIP_LIMIT = 5


def validate_library_routes(root: Path, module_tasks: list[str]) -> set[str]:
    # baselineprofile 是单独的性能采集目标，app 也单独枚举，此处只检查 modules 下的功能库
    # 手动用例按 annotation 排除，不能因此豁免整个库的源码路由检查
    discovered = set()
    for directory, children, _ in os.walk(root / "modules"):
        children[:] = [name for name in children if name not in {"build", "src"} and not name.startswith(".")]
        test_root = Path(directory) / "src/androidTest"
        if any(source.is_file() and source.suffix in {".java", ".kt"}
               for language in ("java", "kotlin") for source in (test_root / language).rglob("*")):
            discovered.add(test_root.parent.parent.relative_to(root).as_posix())
    unregistered = discovered - LIBRARY_MODULES
    if unregistered:
        raise ValueError(f"Unregistered instrumented libraries: {sorted(unregistered)}")
    selected = {MODULE_TASKS[task] for task in module_tasks}
    missing, unexpected = discovered - selected, selected - discovered
    if missing or unexpected:
        raise ValueError(f"Incomplete instrumented library routes; missing: {sorted(missing)}, unexpected: {sorted(unexpected)}")
    return discovered


def is_assumption_failure(failure: ET.Element) -> bool:
    exception_type = failure.get("type")
    if exception_type is None:
        # AGP 的 XML 可能把合法 assumption 写成无 type 的 failure，只识别堆栈首行的异常类型
        lines = (failure.text or "").strip().splitlines()
        exception_type = lines[0].partition(":")[0] if lines else ""
    return exception_type in ASSUMPTION_TYPES


def case_is_skipped(case: ET.Element, allow_skipped: bool) -> bool:
    failures = case.findall("failure")
    skipped = case.find("skipped") is not None or bool(failures)
    if case.find("error") is not None or any(not is_assumption_failure(item) for item in failures) or (
        skipped and not allow_skipped
    ):
        raise ValueError(f"Test did not pass: {case.get('classname')}#{case.get('name')}")
    return skipped


def skip_reason(case: ET.Element) -> str:
    texts = [(item.text or item.get("message") or "").strip() for tag in ("skipped", "failure") for item in case.findall(tag)]
    line = next((text.splitlines()[0] for text in texts if text), "no reason given")
    return line.partition(": ")[2] if line.partition(":")[0] in ASSUMPTION_TYPES else line


def require_executed_tests(cases: dict[tuple[str, str, str], ET.Element]) -> dict[str, str]:
    """Reject a lane whose tests were mostly skipped; return the few unexpected skips with their reasons."""
    # 屏幕没点亮或锁着时，界面用例会一个个自己跳过，整道照样是绿的，其实什么都没测
    executed, unexpected = {}, {}
    for (module, class_name, name), case in cases.items():
        skipped = case_is_skipped(case, allow_skipped=True)
        executed[module] = executed.get(module, 0) + (not skipped)
        if skipped and not {class_name, f"{class_name}#{name}"} & EXPECTED_SKIPS:
            unexpected[f"{class_name}#{name}"] = skip_reason(case)
    idle = sorted(module for module, count in executed.items() if not count)
    if idle:
        raise ValueError(f"Every test was skipped in {', '.join(idle)}")
    if len(unexpected) > UNEXPECTED_SKIP_LIMIT:
        examples = "; ".join(f"{test}: {reason}" for test, reason in list(unexpected.items())[:3])
        raise ValueError(f"{len(unexpected)} of {len(cases)} tests were skipped without being listed in EXPECTED_SKIPS, "
                         f"at most {UNEXPECTED_SKIP_LIMIT} may be. The emulator was probably not ready: {examples}")
    return unexpected


def validate_reports(root: Path, shared_shards: int = 8) -> dict[str, set[str]]:
    inventory = {"app": set(), "libraries": set(), "skipped": set()}
    dedicated_hosts = [
        (LYRICS_CLASS, LYRICS_CASES),
        (ROTATION_CLASS, ROTATION_CASES),
        (GLASS_CLASS, GLASS_CASES),
    ]
    library_lane = shared_shards + len(dedicated_hosts)
    for shard in range(library_lane + 1):
        lane = root / f"android-instrumented-test-reports-{shard}"
        app_cases = []
        shared_cases = {}
        library_modules = set()
        for report in lane.rglob("TEST-*.xml"):
            relative = report.relative_to(lane).as_posix()
            marker = "/build/outputs/androidTest-results/connected/"
            if marker not in relative:
                continue
            module = relative.split(marker, 1)[0]
            cases = list(ET.parse(report).iter("testcase"))
            shared_cases.update({(module, case.get("classname"), case.get("name")): case for case in cases})
            if module == "app":
                app_cases.extend(cases)
            elif cases:
                if shard != library_lane or module not in LIBRARY_MODULES:
                    raise ValueError(f"Unexpected library tests in shard {shard}: {module}")
                library_modules.add(module)
                for case in cases:
                    key = f"{module}:{case.get('classname')}#{case.get('name')}"
                    if key in inventory["libraries"]:
                        raise ValueError(f"duplicate library test: {key}")
                    if case_is_skipped(case, allow_skipped=True):
                        inventory["skipped"].add(key)
                    inventory["libraries"].add(key)
        if shard == library_lane:
            if app_cases:
                raise ValueError("Unexpected app tests in the library lane")
            if library_modules != LIBRARY_MODULES:
                raise ValueError(f"Missing library tests: {LIBRARY_MODULES - library_modules}")
        elif not app_cases:
            raise ValueError(f"Shard {shard} has no app test results")
        elif shard >= shared_shards:
            expected_class, expected_names = dedicated_hosts[shard - shared_shards]
            if len(app_cases) != len(expected_names) or {
                case.get("name") for case in app_cases
            } != expected_names or any(case.get("classname") != expected_class for case in app_cases):
                raise ValueError(f"Shard {shard} has incomplete dedicated host tests")
        app_skipped = 0
        for case in app_cases:
            class_name, name = case.get("classname"), case.get("name")
            if not class_name or not name:
                raise ValueError(f"Incomplete testcase identity in shard {shard}")
            if shard < shared_shards and class_name in {LYRICS_CLASS, ROTATION_CLASS, GLASS_CLASS}:
                raise ValueError(f"Unexpected dedicated host test in shard {shard}")
            key = f"{class_name}#{name}"
            if key in inventory["app"]:
                raise ValueError(f"duplicate app test: {key}")
            if case_is_skipped(case, allow_skipped=shard < shared_shards):
                inventory["skipped"].add(key)
                app_skipped += 1
            inventory["app"].add(key)
        if shard < shared_shards or shard == library_lane:
            try:
                require_executed_tests(shared_cases)
            except ValueError as failure:
                raise ValueError(f"Shard {shard}: {failure}. Rerun the job of this shard") from None
        print(f"Shard {shard}: {len(shared_cases)} test cases ({app_skipped} app tests skipped)")
    expected_file = root / f"android-instrumented-test-reports-{library_lane}" / EXPECTED_INVENTORY
    expected = json.loads(expected_file.read_text(encoding="utf-8"))
    if not isinstance(expected, dict):
        raise ValueError("Independent instrumentation inventory must be an object")
    for group in ("app", "libraries"):
        identities = expected.get(group)
        if (not isinstance(identities, list) or not identities
                or any(not isinstance(value, str) or not value for value in identities)
                or len(identities) != len(set(identities))):
            raise ValueError(f"Independent {group} inventory must contain unique, nonempty identities")
        missing = set(identities) - inventory[group]
        unexpected = inventory[group] - set(identities)
        if missing:
            raise ValueError(f"Missing {group} test cases: {sorted(missing)}")
        if unexpected:
            raise ValueError(f"Unexpected {group} test cases: {sorted(unexpected)}")
    return inventory


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("reports_dir", type=Path)
    parser.add_argument("--shared-shards", type=int, default=8)
    parser.add_argument("--inventory-output", type=Path)
    args = parser.parse_args()
    inventory = validate_reports(args.reports_dir, args.shared_shards)
    if args.inventory_output:
        args.inventory_output.parent.mkdir(parents=True, exist_ok=True)
        args.inventory_output.write_text(
            json.dumps({key: sorted(value) for key, value in inventory.items()}, indent=2) + "\n",
            encoding="utf-8",
        )
    total = len(inventory["app"]) + len(inventory["libraries"])
    skipped = len(inventory["skipped"])
    print(f"Validated {len(inventory['app'])} app and {len(inventory['libraries'])} library test cases: "
          f"{total - skipped} passed, {skipped} skipped")


if __name__ == "__main__":
    main()
