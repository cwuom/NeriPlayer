"""Run a complete emulator lane, recovering once from proven window-focus failures.

A small, configurable number of other failed cases may each be retried once in isolation;
every retried case must pass and is reported as flaky. When the lane still fails, the workflow
archives its evidence with --archive-first-emulator and replays the whole lane on a fresh emulator.
"""

import argparse
import copy
import json
import os
from pathlib import Path
import re
import shlex
import shutil
import subprocess
import sys
import xml.etree.ElementTree as ET
import zipfile

import prebuilt_tests
from verify_instrumentation import (
    EXPECTED_INVENTORY, MODULE_TASKS, case_is_skipped, is_assumption_failure, require_executed_tests, validate_library_routes,
)

# 测试仓库与主仓库共用脚本，未显式开启时保持严格模式
FLAKY_RETRY_LIMIT_ENV = "INSTRUMENTATION_FLAKY_RETRY_LIMIT"
EMULATOR_HOST = "build/reports/emulator-host"
LANE_STATUS = f"{EMULATOR_HOST}/connected-lane-status.txt"
FIRST_EMULATOR_ARCHIVE = f"{EMULATOR_HOST}/first-emulator-attempt.zip"
FIRST_EMULATOR_FAILURES = f"{EMULATOR_HOST}/first-emulator-failures.json"
FOCUS_ARCHIVE = "focus-recovery-attempt-1.zip"
FLAKY_ARCHIVE = "flaky-retry-attempt-1.zip"
CONNECTED_RESULTS = "/build/outputs/androidTest-results/connected/"
LOG_ONLY = "-Pandroid.testInstrumentationRunnerArguments.log=true"
TEST_CLASS = re.compile(r"[A-Za-z_$][\w$]*(?:\.[A-Za-z_$][\w$]*)*")
TEST_METHOD = re.compile(r"[A-Za-z_$][\w$]*")
# 应用进程崩溃时系统给的说法，掉线或系统重启时没有
CRASHED = re.compile(r"Instrumentation run failed due to|Process crashed|Native crash")


GRADLE_FLAGS = [
    "-Pandroid.testInstrumentationRunnerArguments.notAnnotation=moe.ouom.neriplayer.testing.ManualInstrumentedTest",
    "--no-daemon", "-Pkotlin.compiler.execution.strategy=in-process", "--warning-mode", "all", "--stacktrace",
]
ROOT_FOCUS_TYPE = "androidx.test.espresso.base.RootViewPicker$RootViewWithoutFocusException"
OVERLAY_CLASS = "moe.ouom.neriplayer.ui.component.overlay.OverlayWindowNavigationBarPolicyTest"
COMPOSE_TIMEOUT_TYPE = "androidx.compose.ui.test.ComposeTimeoutException"
NATIVE_FOCUS_MESSAGES = {
    "java.lang.AssertionError: 原生触摸目标窗口未就绪: attached=true, shown=true, focused=false",
    "java.lang.AssertionError: 原生返回目标窗口未就绪: attached=true, shown=true, focused=false",
}
OVERLAY_SNAPSHOT = re.compile(
    r"(?P<stage>[^: ]+) failed hidden=(?P<hidden>true|false) behavior=(?P<expected>\d+): "
    r"window=\d+ attached=(?P<attached>true|false) focused=(?P<focused>true|false) "
    r"navigationVisible=(?P<navigation>true|false) statusVisible=(?P<status>true|false) "
    r"navigationBottom=(?P<bottom>\d+) imeVisible=(?P<ime>true|false) "
    r"navigationAnimations=(?P<animations>\d+) behavior=(?P<behavior>\d+)"
)


def report_directories(root: Path, modules: list[str]) -> list[Path]:
    return [root / module / suffix for module in modules for suffix in (
        "build/outputs/androidTest-results/connected", "build/reports/androidTests/connected",
    )]


def clear_reports(root: Path, modules: list[str]):
    for directory in report_directories(root, modules):
        if directory.exists():
            shutil.rmtree(directory)


def read_cases(root: Path, modules: list[str]) -> dict:
    cases = {}
    for module in modules:
        output = root / module / "build/outputs/androidTest-results/connected"
        count = 0
        for report in sorted(output.rglob("TEST-*.xml")):
            for case in ET.parse(report).iter("testcase"):
                identity = module, case.get("classname"), case.get("name")
                if not all(identity) or identity in cases:
                    raise ValueError(f"Missing or duplicate testcase identity: {identity}")
                cases[identity] = report, case
                count += 1
        if not count:
            raise ValueError(f"Missing testcase reports: {module}")
    return cases


def overlay_focus_only(report: Path, case: ET.Element, first_line: str) -> bool:
    if case.get("classname") != OVERLAY_CLASS:
        return False
    timeout = re.fullmatch(
        re.escape(COMPOSE_TIMEOUT_TYPE) + r": Condition \(([^:()]+): .+\) still not satisfied after \d+ ms",
        first_line,
    )
    if not timeout:
        return False
    filename = f"logcat-{OVERLAY_CLASS}-{case.get('name')}.txt"
    logs = [path for path in report.parent.rglob("logcat-*.txt") if path.name == filename]
    if len(logs) != 1:
        return False
    snapshots = [line.partition("OverlayWindowNavigation: ")[2]
                 for line in logs[0].read_text(encoding="utf-8").splitlines()
                 if "OverlayWindowNavigation: " in line and " failed " in line]
    if len(snapshots) != 1:
        return False
    snapshot = OVERLAY_SNAPSHOT.fullmatch(snapshots[0])
    if not snapshot:
        return False
    values = snapshot.groupdict()
    return (
        values["stage"] == timeout.group(1) and values["attached"] == "true"
        and values["focused"] == "false" and values["navigation"] != values["hidden"]
        and values["status"] == "true" and values["ime"] == "false"
        and values["animations"] == "0" and values["expected"] == values["behavior"] == "1"
        and (values["hidden"] == "false" or values["bottom"] == "0")
    )


def failures_are_focus_only(cases: dict) -> bool:
    failures = 0
    for report, case in cases.values():
        if case.find("error") is not None:
            return False
        for failure in case.findall("failure"):
            if is_assumption_failure(failure):
                continue
            failures += 1
            lines = (failure.text or "").strip().splitlines()
            first_line = lines[0] if lines else ""
            exception_type = failure.get("type", first_line.partition(":")[0])
            if exception_type == ROOT_FOCUS_TYPE:
                continue
            if exception_type == "java.lang.AssertionError" and first_line in NATIVE_FOCUS_MESSAGES:
                continue
            if exception_type == COMPOSE_TIMEOUT_TYPE and overlay_focus_only(report, case, first_line):
                continue
            return False
    return failures > 0


def archive_reports(root: Path, modules: list[str], name: str = FOCUS_ARCHIVE,
                    prefix: str = "", mode: str = "w") -> Path:
    archive = root / EMULATOR_HOST / name
    archive.parent.mkdir(parents=True, exist_ok=True)
    # 首轮 XML 保存在压缩包内，避免最终路由校验重复统计同一用例
    with zipfile.ZipFile(archive, mode, compression=zipfile.ZIP_DEFLATED) as evidence:
        for directory in report_directories(root, modules):
            for path in sorted(directory.rglob("*")):
                if path.is_file():
                    evidence.write(path, prefix + path.relative_to(root).as_posix())
    print(f"Archived instrumentation evidence: {archive.relative_to(root)}", flush=True)
    return archive


def case_failed(case: ET.Element) -> bool:
    return case.find("error") is not None or any(not is_assumption_failure(failure) for failure in case.findall("failure"))


def failed_cases(cases: dict) -> list[tuple]:
    return [identity for identity, (_, case) in cases.items() if case_failed(case)]


def device_online(root: Path, env: dict[str, str], serial: str) -> bool:
    try:
        state = subprocess.run(["adb", "-s", serial, "get-state"], cwd=root, env=env,
                               capture_output=True, text=True, timeout=30)
    except (OSError, subprocess.SubprocessError):
        return False
    return state.returncode == 0 and (state.stdout or "").strip() == "device"


def confirm_test_failure(root: Path):
    # 报告已证明测试本身失败；之后即使模拟器掉线也不能再升级为整道重跑
    status = root / LANE_STATUS
    status.parent.mkdir(parents=True, exist_ok=True)
    status.write_text("failed\n", encoding="utf-8")


def recovery_commands(serial: str) -> list[list[str]]:
    return [
        ["adb", "-s", serial, "shell", "am", "force-stop", "moe.ouom.neriplayer.debug"],
        ["adb", "-s", serial, "shell", "am", "start", "-W", "-a", "android.settings.SETTINGS"],
    ]


def merge_retried_cases(original: dict, retried: dict):
    by_report = {}
    for identity, replacement in retried.items():
        by_report.setdefault(original[identity][0], {})[identity[1:]] = replacement
    for report, replacements in by_report.items():
        tree = ET.parse(report)
        for suite in [tree.getroot(), *tree.getroot().iter("testsuite")]:
            for index, case in enumerate(list(suite)):
                key = case.get("classname"), case.get("name")
                if case.tag != "testcase" or key not in replacements:
                    continue
                counter = "errors" if case.find("error") is not None else "failures"
                if (suite.get(counter) or "").isdigit():
                    suite.set(counter, str(max(0, int(suite.get(counter)) - 1)))
                suite[index] = replacements.pop(key)
        if replacements:
            raise ValueError(f"Retried testcase missing from original report: {report}")
        tree.write(report, encoding="utf-8", xml_declaration=True)


def require_first_failures_passed(root: Path, cases: dict):
    """On a fresh emulator, everything that failed on the first one has to pass; a skip is no answer to a failure."""
    record = root / FIRST_EMULATOR_FAILURES
    for module, class_name, name in json.loads(record.read_text(encoding="utf-8")) if record.is_file() else ():
        identity = module, class_name, name
        # 整个类没能启动时，记下的名字不是哪条用例，看这个类后来有没有跑起来；少了真实用例，由汇总作业按完整清单发现
        again = [identity] if identity in cases else [other for other in cases if other[:2] == identity[:2]]
        if not any(all(cases[one][1].find(tag) is None for tag in ("failure", "error", "skipped")) for one in again):
            raise ValueError(f"{class_name}#{name} failed on the first emulator and did not pass on this one")


def require_executed_lane(root: Path, cases: dict):
    """A lane whose tests skipped themselves fails, so that the workflow replays it on a fresh emulator."""
    require_first_failures_passed(root, cases)
    for test, reason in require_executed_tests({identity: case for identity, (_, case) in cases.items()}).items():
        print(f"::warning title=Instrumented test was skipped::{test}: {reason}", flush=True)


def report_flaky_cases(env: dict[str, str], retried: dict):
    names = [f"{class_name}#{name}" for _, class_name, name in retried]
    for name in names:
        print(f"::warning title=Flaky instrumented test::{name} failed once and passed on an isolated retry",
              flush=True)
    summary = env.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a", encoding="utf-8") as output:
            output.write("### Flaky instrumented tests\n\nFailed once, passed on an isolated retry:\n\n")
            output.writelines(f"- `{name}`\n" for name in names)


def app_inventory(root: Path, app_arguments: list[str], command) -> set[tuple]:
    """List every app test the lane selects without running them."""
    clear_reports(root, ["app"])
    result = command(["./gradlew", ":app:connectedDebugAndroidTest", *app_arguments, LOG_ONLY, *GRADLE_FLAGS])
    archive_reports(root, ["app"], "flaky-retry-inventory.zip")
    if result:
        raise ValueError("Could not list the complete app test inventory of the lane")
    return set(read_cases(root, ["app"]))


def collect_full_inventory(root: Path, module_tasks: list[str], command):
    # 独立发现所有非手动用例，不沿用分片和专用宿主的 class 过滤，才能发现所有路由共同漏掉的测试
    expected = {"app": [], "libraries": []}
    output = root / EXPECTED_INVENTORY
    output.unlink(missing_ok=True)
    libraries = validate_library_routes(root, module_tasks)
    selections = [(":app:connectedDebugAndroidTest", "app"), *(
        (task, module) for task, module in MODULE_TASKS.items() if module in libraries
    )]
    modules = [module for _, module in selections]
    clear_reports(root, modules)
    result = command(["./gradlew", *(task for task, _ in selections), LOG_ONLY, *GRADLE_FLAGS, "--no-parallel"])
    archive_reports(root, modules, "full-instrumentation-inventory.zip")
    if result:
        raise ValueError("Could not discover the complete test inventory")
    cases = read_cases(root, modules)
    for module, class_name, name in cases:
        group = "app" if module == "app" else "libraries"
        identity = f"{class_name}#{name}"
        expected[group].append(identity if module == "app" else f"{module}:{identity}")
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text(json.dumps({group: sorted(cases) for group, cases in expected.items()}, indent=2) + "\n",
                      encoding="utf-8")
    clear_reports(root, modules)


def retry_failed_cases(root: Path, env: dict[str, str], modules: list[str], original: dict,
                       failed: list[tuple], app_arguments: list[str], command) -> int:
    first_attempt = archive_reports(root, modules, FLAKY_ARCHIVE)
    print(f"Retrying {len(failed)} failed testcase(s) once in isolation", flush=True)
    for arguments in recovery_commands(env["ANDROID_SERIAL"]):
        recovery_result = command(arguments)
        if recovery_result:
            return recovery_result
    retried = {}
    try:
        # 插桩进程崩溃会截断首轮，未执行的用例不会出现在报告里，必须先证明首轮覆盖了整道清单
        if app_inventory(root, app_arguments, command) != {identity for identity in original if identity[0] == "app"}:
            confirm_test_failure(root)
            raise ValueError("First attempt did not run the complete app test inventory of the lane")
        for index, identity in enumerate(failed, start=1):
            _, class_name, name = identity
            clear_reports(root, ["app"])
            result = command(["./gradlew", ":app:connectedDebugAndroidTest",
                              f"-Pandroid.testInstrumentationRunnerArguments.class={class_name}#{name}",
                              *GRADLE_FLAGS])
            archive_reports(root, ["app"], "flaky-retry-attempt-2.zip", f"case-{index}/",
                            "w" if index == 1 else "a")
            cases = read_cases(root, ["app"])
            if set(cases) != {identity}:
                raise ValueError(f"Isolated retry did not run exactly {class_name}#{name}")
            case = cases[identity][1]
            if any(case.find(tag) is not None for tag in ("failure", "error", "skipped")):
                confirm_test_failure(root)
            case_is_skipped(case, allow_skipped=False)
            if result:
                return result
            retried[identity] = copy.deepcopy(cases[identity][1])
    finally:
        # 无论重试结果如何都恢复首轮完整报告，失败时上传的证据仍包含原始断言
        clear_reports(root, ["app"])
        with zipfile.ZipFile(first_attempt) as evidence:
            evidence.extractall(root)
    merge_retried_cases(original, retried)
    merged = read_cases(root, modules)
    if merged.keys() != original.keys():
        raise ValueError("Merged lane changed its complete testcase identity set")
    require_executed_lane(root, merged)
    report_flaky_cases(env, retried)
    return 0


def run_connected_tests(root: Path, env: dict[str, str]) -> int:
    try:
        serial = env.get("ANDROID_SERIAL", "")
        if not re.fullmatch(r"emulator-\d+", serial):
            raise ValueError("ANDROID_SERIAL must select an emulator")
        module_tasks = shlex.split(env.get("INSTRUMENTATION_MODULE_TASKS", ""))
        if len(module_tasks) != len(set(module_tasks)) or any(task not in MODULE_TASKS for task in module_tasks):
            raise ValueError("Unexpected or duplicate instrumentation module task")
        app_arguments = shlex.split(env.get("INSTRUMENTATION_APP_ARGUMENTS", ""))
        flaky_retry_limit = int(env.get(FLAKY_RETRY_LIMIT_ENV) or 0)
        # 没有给 app 的参数就是只跑功能库的那一道，两样都没有说明工作流写漏了
        modules = [*(["app"] if app_arguments else []), *(MODULE_TASKS[task] for task in module_tasks)]
        if not modules:
            raise ValueError("The lane selects neither app tests nor library tests")

        def command(arguments):
            return prebuilt_tests.command(root, env, arguments).returncode

        def lane():
            if module_tasks:
                result = command(["./gradlew", *module_tasks, *GRADLE_FLAGS])
                if result or not app_arguments:
                    return result, False
            return command(["./gradlew", ":app:connectedDebugAndroidTest", *app_arguments, *GRADLE_FLAGS]), True

        if env.get("INSTRUMENTATION_COLLECT_FULL_INVENTORY") == "true":
            collect_full_inventory(root, module_tasks, command)
        clear_reports(root, modules)
        result, app_ran = lane()
        if result and not app_ran:
            return result
        original = read_cases(root, modules)
        if not result:
            require_executed_lane(root, original)
            return 0
        if not failures_are_focus_only(original):
            print("Lane failure is not exclusively a recognized window-focus readiness failure", flush=True)
            failed = failed_cases(original)
            if not failed:
                return result
            if not device_online(root, env, serial):
                print("Emulator is no longer online; isolated retry is not possible", flush=True)
                return result
            if len(failed) > flaky_retry_limit or not all(
                    TEST_CLASS.fullmatch(class_name) and TEST_METHOD.fullmatch(name)
                    for _, class_name, name in failed):
                confirm_test_failure(root)
                return result
            return retry_failed_cases(root, env, modules, original, failed, app_arguments, command)

        archive_reports(root, modules)
        print("Recovering emulator foreground once; replaying the complete unchanged test lane", flush=True)
        for arguments in recovery_commands(serial):
            recovery_result = command(arguments)
            if recovery_result:
                return recovery_result
        clear_reports(root, modules)
        result, _ = lane()
        if result:
            return result
        replayed = read_cases(root, modules)
        if original.keys() != replayed.keys():
            raise ValueError("Recovered lane changed its complete testcase identity set")
        original_skipped = {
            identity for identity, (_, case) in original.items()
            if (case.find("skipped") is not None or case.findall("failure"))
            and all(is_assumption_failure(failure) for failure in case.findall("failure"))
        }
        for identity, (_, case) in replayed.items():
            if case_is_skipped(case, allow_skipped=True) and identity not in original_skipped:
                raise ValueError(f"Recovered lane newly skipped a testcase: {identity}")
        require_executed_lane(root, replayed)
        return 0
    except (OSError, ValueError, ET.ParseError, zipfile.BadZipFile) as failure:
        print(f"Connected test lane failed: {failure}", flush=True)
        return 1


def first_emulator_reports(root: Path, modules: list[str]):
    """Yield (module, file name, content), also from the attempts that a repetition on the same emulator replaced."""
    for module in modules:
        for report in sorted((root / module / "build/outputs/androidTest-results/connected").rglob("TEST-*.xml")):
            yield module, report.name, report.read_bytes()
    # 单独重跑时原来的报告先被清掉，中途被掐断的话只剩压缩包里的那份
    for archive in (root / EMULATOR_HOST / name for name in (FOCUS_ARCHIVE, FLAKY_ARCHIVE)):
        if not archive.is_file():
            continue
        try:
            with zipfile.ZipFile(archive) as evidence:
                kept = [(name, evidence.read(name)) for name in evidence.namelist()
                        if CONNECTED_RESULTS in name and Path(name).match("TEST-*.xml")]
        except zipfile.BadZipFile:
            # 打包到一半就断了，这时原来的报告还没有清掉
            yield "app", archive.name, b""
            continue
        for name, content in kept:
            yield name.partition(CONNECTED_RESULTS)[0], Path(name).name, content


def why(case: ET.Element) -> str:
    texts = [text for tag in ("error", "failure") for one in case.findall(tag) for text in (one.get("message"), one.text) if text]
    return " ".join(" ".join(texts).split())


def first_emulator_failures(root: Path, modules: list[str]) -> tuple[dict[tuple, str], list[str]]:
    """Return the cases that failed with what they said, and what could not be read."""
    failed, unreadable = {}, []
    for module, report, content in first_emulator_reports(root, modules):
        try:
            cases = list(ET.fromstring(content).iter("testcase"))
        except ET.ParseError:
            unreadable.append(f"{module}: unreadable report {report}")
            continue
        failed.update({(module, case.get("classname"), case.get("name")): why(case) for case in cases if case_failed(case)})
    return failed, unreadable


def has_to_pass_again(class_name: str | None, reason: str) -> bool:
    """Tell a case from the record that the build tool adds when the run broke off, such as android-test#testRunFailed.

    Nothing of that name can pass later. When the app crashed, that is right: the crash stays red, because no case may stand for it.
    """
    return bool(class_name) and bool(TEST_CLASS.fullmatch(class_name) or CRASHED.search(reason))


def archive_first_emulator(root: Path, env: dict[str, str]) -> int:
    """Move the failed lane's evidence into one archive so a fresh emulator can replay the complete lane.

    The archive keeps the first emulator's XML out of the final routing check, which must only count the replay.
    """
    tasks = shlex.split(env.get("INSTRUMENTATION_MODULE_TASKS", ""))
    modules = ["app", *(MODULE_TASKS[task] for task in tasks if task in MODULE_TASKS)]
    failed, unreadable = first_emulator_failures(root, modules)
    archive = root / FIRST_EMULATOR_ARCHIVE
    host = root / EMULATOR_HOST
    host_files = sorted(path for path in host.rglob("*") if path.is_file() and path != archive) if host.is_dir() else []
    report_files = sorted(path for directory in report_directories(root, modules) if directory.is_dir()
                          for path in directory.rglob("*") if path.is_file())
    archive.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(archive, "w", compression=zipfile.ZIP_DEFLATED) as evidence:
        for path in [*host_files, *report_files]:
            evidence.write(path, path.relative_to(root).as_posix())
    for path in host_files:
        path.unlink()
    clear_reports(root, modules)
    print(f"Archived first emulator evidence: {FIRST_EMULATOR_ARCHIVE}", flush=True)
    needed = [identity for identity, reason in failed.items() if has_to_pass_again(identity[1], reason)]
    (root / FIRST_EMULATOR_FAILURES).write_text(json.dumps(needed, indent=1) + "\n", encoding="utf-8")
    names = [*(f"{one[1]}#{one[2]}" + ("" if TEST_CLASS.fullmatch(one[1] or "") else f" ({reason[:300]})") for one, reason in failed.items()), *unreadable] or ["no failed testcase was reported (emulator or instrumentation infrastructure)"]
    for name in names:
        print(f"::warning title=Failed on the first emulator::{name}; replaying the complete lane on a fresh emulator",
              flush=True)
    summary = env.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a", encoding="utf-8") as output:
            output.write("### Replayed on a fresh emulator\n\nThe first emulator reported:\n\n")
            output.writelines(f"- `{name}`\n" for name in names)
    return 0


def main(root: Path, env: dict[str, str]) -> int:
    """Run the lane and record whether a failure came from the tests or from losing the emulator."""
    status = root / LANE_STATUS
    status.parent.mkdir(parents=True, exist_ok=True)
    status.write_text("running\n", encoding="utf-8")
    result = run_connected_tests(root, env)
    serial = env.get("ANDROID_SERIAL", "")
    if not result:
        verdict = "passed"
    elif status.read_text(encoding="utf-8").strip() == "failed":
        verdict = "failed"
    elif re.fullmatch(r"emulator-\d+", serial) and not device_online(root, env, serial):
        # 工作流只对模拟器丢失的情况整道重跑，测试断言失败保持红灯
        verdict = "device-lost"
    else:
        verdict = "failed"
    status.write_text(verdict + "\n", encoding="utf-8")
    print(f"Connected test lane status: {verdict}", flush=True)
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--archive-first-emulator", action="store_true",
                        help="archive a failed lane's evidence before replaying it on a fresh emulator")
    arguments = parser.parse_args()
    entry = archive_first_emulator if arguments.archive_first_emulator else main
    sys.exit(entry(Path.cwd(), dict(os.environ)))
