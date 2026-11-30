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

from verify_instrumentation import case_is_skipped


LANES = {
    "api34-wal": {
        "api_level": 34, "module": "modules/local", "task": ":local:connectedDebugAndroidTest",
        "class_name": "moe.ouom.neriplayer.data.stats.PlaybackStatsRepositoryReadCaptureTest",
        "method": "olderAndroidUsesTheConsistentFrozenFallbackForWal",
    },
    "api35-tablet": {
        "api_level": 35, "module": "app", "task": ":app:connectedDebugAndroidTest",
        "class_name": "moe.ouom.neriplayer.activity.MainActivityTabletStartupLayoutTest",
        "method": "firstStartup_disclaimerLeadsToTabletOnboardingWithFixedActions",
    },
}


def host_file(root: Path, lane: str) -> Path:
    return root / "build/reports/compatibility" / lane / "host.json"


def verify_lane(root: Path, lane: str) -> dict:
    expected = LANES[lane]
    host = json.loads(host_file(root, lane).read_text(encoding="utf-8"))
    if (not isinstance(host, dict) or host.get("lane") != lane
            or host.get("api_level") != expected["api_level"] or host.get("log_only") is not False
            or not re.fullmatch(r"emulator-\d+", str(host.get("serial", "")))):
        raise ValueError(f"Invalid compatibility host evidence: {lane}")
    cases = []
    output = root / expected["module"] / "build/outputs/androidTest-results/connected"
    for report in sorted(output.rglob("TEST-*.xml")):
        tree = ET.parse(report)
        for suite in tree.iter("testsuite"):
            if any(int(suite.get(counter, "0")) != 0 for counter in ("failures", "errors", "skipped", "disabled")):
                raise ValueError(f"Compatibility report did not fully pass: {lane}")
        cases.extend(tree.iter("testcase"))
    if (len(cases) != 1 or cases[0].get("classname") != expected["class_name"]
            or cases[0].get("name") != expected["method"]):
        raise ValueError(f"Compatibility lane must execute exactly its target case: {lane}")
    case_is_skipped(cases[0], allow_skipped=False)
    return {"api_level": host["api_level"], "module": expected["module"],
            "test": f"{expected['class_name']}#{expected['method']}"}


def verify_reports(root: Path) -> dict:
    return {lane: verify_lane(root / f"android-compatibility-test-reports-{lane}", lane) for lane in LANES}


def run_lane(root: Path, lane: str, env: dict[str, str], command=subprocess.run) -> dict:
    expected = LANES[lane]
    serial = env.get("ANDROID_SERIAL", "")
    if not re.fullmatch(r"emulator-\d+", serial):
        raise ValueError("ANDROID_SERIAL must select an emulator")
    host = host_file(root, lane)
    host.unlink(missing_ok=True)
    for suffix in ("build/outputs/androidTest-results/connected", "build/reports/androidTests/connected"):
        directory = root / expected["module"] / suffix
        if directory.exists():
            shutil.rmtree(directory)
    sdk = command(["adb", "-s", serial, "shell", "getprop", "ro.build.version.sdk"],
                  cwd=root, env=env, capture_output=True, text=True)
    sdk.check_returncode()
    if sdk.stdout.strip() != str(expected["api_level"]):
        raise ValueError(f"Compatibility lane requires API {expected['api_level']}: {lane}")
    if lane == "api35-tablet":
        for arguments in (
            ["input", "keyevent", "KEYCODE_WAKEUP"], ["wm", "dismiss-keyguard"],
            ["settings", "put", "global", "heads_up_notifications_enabled", "0"],
            ["settings", "--user", "0", "put", "secure", "immersive_mode_confirmations", "confirmed"],
        ):
            command(["adb", "-s", serial, "shell", *arguments], cwd=root, env=env).check_returncode()
    host.parent.mkdir(parents=True, exist_ok=True)
    host.write_text(json.dumps({"lane": lane, "api_level": expected["api_level"], "serial": serial,
                                "log_only": False}, indent=2) + "\n", encoding="utf-8")
    result = command([
        "./gradlew", expected["task"],
        f"-Pandroid.testInstrumentationRunnerArguments.class={expected['class_name']}#{expected['method']}",
        "-Pandroid.testInstrumentationRunnerArguments.log=false",
        "-Pandroid.testInstrumentationRunnerArguments.notAnnotation=moe.ouom.neriplayer.testing.ManualInstrumentedTest",
        "--no-daemon", "-Pkotlin.compiler.execution.strategy=in-process", "--no-parallel",
        "--warning-mode", "all", "--stacktrace",
    ], cwd=root, env=env)
    result.check_returncode()
    inventory = verify_lane(root, lane)
    print(f"Compatibility regression executed and passed: {lane}: {inventory['test']}")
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
