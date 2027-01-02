"""run targeted compatibility regressions and verify their separate reports"""

import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import xml.etree.ElementTree as ET

import prebuilt_tests
from verify_instrumentation import case_is_skipped


LANES = {
    "api28-oldest": {
        "api_level": 28, "targets": [
            {"module": "app", "task": ":app:connectedDebugAndroidTest",
             "class_name": "moe.ouom.neriplayer.activity.OldestAndroidJourneyTest",
             "methods": ["mainPagesOpenAndALocalSongPlays", "theModManualOpensAndUnderstandsChinese"]},
            {"module": "modules/database", "task": ":database:connectedDebugAndroidTest",
             "class_name": "moe.ouom.neriplayer.data.local.database.DatabaseUpgradeInstrumentedTest",
             "methods": ["everyHistoricalUpgradeReachesTheCurrentRoomSchema",
                         "version21KeepsListenTotalsAndPendingWorkWithoutInventingHourRecords",
                         "version23ExportsMeasuredHoursAndPreservesOriginalIntervals"]},
            {"module": "modules/playback/runtime", "task": ":playback:runtime:connectedDebugAndroidTest",
             "class_name": "moe.ouom.neriplayer.core.player.engine.LocalAudioPlaybackInstrumentedTest",
             "methods": ["mixedPlaybackWithoutUsbReachesAudioTrack", "apeReachesAudioTrackAsPcm"]},
        ],
    },
    "api34-wal": {
        "api_level": 34, "targets": [
            {"module": "modules/local", "task": ":local:connectedDebugAndroidTest",
             "class_name": "moe.ouom.neriplayer.data.stats.PlaybackStatsRepositoryReadCaptureTest",
             "methods": ["olderAndroidUsesTheConsistentFrozenFallbackForWal"]},
        ],
    },
    "api35-tablet": {
        "api_level": 35, "targets": [
            {"module": "app", "task": ":app:connectedDebugAndroidTest",
             "class_name": "moe.ouom.neriplayer.activity.MainActivityTabletStartupLayoutTest",
             "methods": ["firstStartup_disclaimerLeadsToTabletOnboardingWithFixedActions"]},
        ],
    },
}
# The first start of a fresh emulator covers the app with hints of the system
QUIET_SCREEN = {"api28-oldest", "api35-tablet"}


def host_file(root: Path, lane: str) -> Path:
    return root / "build/reports/compatibility" / lane / "host.json"


def verify_target(root: Path, lane: str, target: dict) -> list[str]:
    cases = []
    output = root / target["module"] / "build/outputs/androidTest-results/connected"
    for report in sorted(output.rglob("TEST-*.xml")):
        tree = ET.parse(report)
        for suite in tree.iter("testsuite"):
            if any(int(suite.get(counter, "0")) != 0 for counter in ("failures", "errors", "skipped", "disabled")):
                raise ValueError(f"Compatibility report did not fully pass: {lane}: {target['module']}")
        cases.extend(tree.iter("testcase"))
    if (any(case.get("classname") != target["class_name"] for case in cases)
            or sorted(case.get("name", "") for case in cases) != sorted(target["methods"])):
        raise ValueError(f"Compatibility lane must execute exactly its target cases: {lane}: {target['module']}")
    for case in cases:
        case_is_skipped(case, allow_skipped=False)
    return [f"{target['class_name']}#{method}" for method in target["methods"]]


def verify_lane(root: Path, lane: str) -> dict:
    expected = LANES[lane]
    host = json.loads(host_file(root, lane).read_text(encoding="utf-8"))
    if (not isinstance(host, dict) or host.get("lane") != lane
            or host.get("api_level") != expected["api_level"] or host.get("log_only") is not False
            or not re.fullmatch(r"emulator-\d+", str(host.get("serial", "")))):
        raise ValueError(f"Invalid compatibility host evidence: {lane}")
    return {"api_level": host["api_level"],
            "tests": {target["module"]: verify_target(root, lane, target) for target in expected["targets"]}}


def verify_reports(root: Path) -> dict:
    return {lane: verify_lane(root / f"android-compatibility-test-reports-{lane}", lane) for lane in LANES}


def run_lane(root: Path, lane: str, env: dict[str, str], command=subprocess.run) -> dict:
    expected = LANES[lane]
    serial = env.get("ANDROID_SERIAL", "")
    if not re.fullmatch(r"emulator-\d+", serial):
        raise ValueError("ANDROID_SERIAL must select an emulator")
    host = host_file(root, lane)
    host.unlink(missing_ok=True)
    for target in expected["targets"]:
        for suffix in ("build/outputs/androidTest-results/connected", "build/reports/androidTests/connected"):
            directory = root / target["module"] / suffix
            if directory.exists():
                shutil.rmtree(directory)
    sdk = command(["adb", "-s", serial, "shell", "getprop", "ro.build.version.sdk"],
                  cwd=root, env=env, capture_output=True, text=True)
    sdk.check_returncode()
    if sdk.stdout.strip() != str(expected["api_level"]):
        raise ValueError(f"Compatibility lane requires API {expected['api_level']}: {lane}")
    if lane in QUIET_SCREEN:
        for arguments in (
            ["input", "keyevent", "KEYCODE_WAKEUP"], ["wm", "dismiss-keyguard"],
            ["settings", "put", "global", "heads_up_notifications_enabled", "0"],
            ["settings", "--user", "0", "put", "secure", "immersive_mode_confirmations", "confirmed"],
        ):
            command(["adb", "-s", serial, "shell", *arguments], cwd=root, env=env).check_returncode()
    host.parent.mkdir(parents=True, exist_ok=True)
    host.write_text(json.dumps({"lane": lane, "api_level": expected["api_level"], "serial": serial,
                                "log_only": False}, indent=2) + "\n", encoding="utf-8")

    def connected(arguments):
        return prebuilt_tests.command(root, env, arguments) if env.get(prebuilt_tests.APKS_ENV) else command(arguments, cwd=root, env=env)

    failures = []
    for target in expected["targets"]:
        methods = ",".join(f"{target['class_name']}#{method}" for method in target["methods"])
        result = connected([
            "./gradlew", target["task"],
            f"-Pandroid.testInstrumentationRunnerArguments.class={methods}",
            "-Pandroid.testInstrumentationRunnerArguments.log=false",
            "-Pandroid.testInstrumentationRunnerArguments.notAnnotation=moe.ouom.neriplayer.testing.ManualInstrumentedTest",
            "--no-daemon", "-Pkotlin.compiler.execution.strategy=in-process", "--no-parallel",
            "--warning-mode", "all", "--stacktrace",
        ])
        if result.returncode != 0:
            failures.append(result)
    # One broken module must not hide what the others would have said
    for result in failures:
        result.check_returncode()
    inventory = verify_lane(root, lane)
    count = sum(map(len, inventory["tests"].values()))
    print(f"Compatibility regression executed and passed: {lane}: {count} on API {inventory['api_level']}")
    return inventory


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    subcommands = parser.add_subparsers(dest="command", required=True)
    run = subcommands.add_parser("run")
    run.add_argument("--lane", choices=LANES, required=True)
    run.add_argument("--root", type=Path, default=Path.cwd())
    verify = subcommands.add_parser("verify")
    verify.add_argument("--reports-root", type=Path, required=True)
    verify.add_argument("--output", type=Path)
    args = parser.parse_args()
    try:
        if args.command == "run":
            run_lane(args.root, args.lane, dict(os.environ))
        else:
            inventory = verify_reports(args.reports_root)
            if args.output:
                args.output.parent.mkdir(parents=True, exist_ok=True)
                args.output.write_text(json.dumps(inventory, indent=2) + "\n", encoding="utf-8")
            print(f"Verified {len(inventory)} separate compatibility regressions")
    except (OSError, ValueError, ET.ParseError, subprocess.CalledProcessError) as failure:
        print(f"Compatibility verification failed: {failure}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
