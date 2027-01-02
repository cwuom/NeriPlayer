"""Run emulator tests from finished APKs, so that only one job has to compile them.

    prebuilt_tests.py collect --output build/test-apks   # after Gradle built them: copy the APKs and write what belongs together
    prebuilt_tests.run(root, env, arguments)             # on the emulator: takes the same arguments as ./gradlew :app:connectedDebugAndroidTest

It installs, starts and removes the packages like the Android Gradle Plugin 9.5 does and leaves the same files behind:
one TEST-*.xml per module and one logcat-<class>-<method>.txt per test. Next to them it keeps what the device logged outside
of the tests and, when a run broke off, the log of the whole device, why Android ended the app and its crash records.
"""

import argparse
from collections import deque
from dataclasses import dataclass, field
import json
from pathlib import Path
import re
import shlex
import shutil
import subprocess
import sys
import threading
import time
import xml.etree.ElementTree as ET

APKS_ENV = "INSTRUMENTATION_PREBUILT_APKS"
MANIFEST = "manifest.json"
ARGUMENT = "-Pandroid.testInstrumentationRunnerArguments."
TASK = re.compile(r"((?::[\w-]+)+):connectedDebugAndroidTest")
EMULATOR_ABI = "x86_64"
RESULTS = "build/outputs/androidTest-results/connected/debug"
STARTED, PASSED, IGNORED, ASSUMPTION = 1, 0, -3, -4
# 系统给“全部跑完”的返回码，崩溃或中断时没有
COMPLETED = "-1"
LOG_EVENT = re.compile(r"TestRunner: (started|finished): (.+)\(([^()]+)\)\s*$")
OUTSIDE_TESTS = "logcat-outside-tests.txt"
# 每个设备日志最多留这么多字符，话多的设备不能把上传的报告撑满
LOG_LIMIT = 2_000_000
# 作业输出里最多显示这么多行；每段堆栈只显示开头几层，无限递归的上千层不能把原因挤出去
SHOWN_LINES, SHOWN_FRAMES = 100, 15
STACK_FRAME = re.compile(r": (?:\t+at | *#\d+ pc )")
LOG_HEAD = re.compile(r"\S+ \S+ +(\d+) +\d+ ([A-Z] [^\s:]+)")
CRASH_TAGS = {"E AndroidRuntime", "F libc", "F DEBUG"}
# 系统结束一个进程时的说法：无响应、被杀、内存不足、启动超时
ENDED = re.compile(r"\bANR in |\bam_(?:anr|crash|kill|proc_died|process_start_timeout)\b|\blowmemorykiller\b|\bKilling \d+:|"
                   r"\bhas died\b|\bfailed to (?:attach|complete startup)\b")
EXIT_REASON = re.compile(r"\b(?:reason|description)=")
NOT_IN_XML = re.compile("[^\t\n\r\u0020-\ud7ff\ue000-\ufffd\U00010000-\U0010ffff]")


@dataclass
class Case:
    class_name: str
    name: str
    started: float
    seconds: float = 0.0
    status: int = STARTED
    trace: str = ""


@dataclass
class Instrumentation:
    """What am instrument -r has reported so far."""
    cases: list = field(default_factory=list)
    expected: int | None = None
    values: dict = field(default_factory=dict)
    result: dict = field(default_factory=dict)
    problems: list = field(default_factory=list)
    code: str = ""
    # 多行的值接在上一个键后面
    open: tuple | None = None

    def line(self, text: str, now: float):
        kind, separator, rest = text.partition(": ")
        if not text.startswith("INSTRUMENTATION_") or not separator:
            if self.open:
                target, key = self.open
                target[key] += "\n" + text
            return
        self.open = None
        if kind in ("INSTRUMENTATION_STATUS", "INSTRUMENTATION_RESULT"):
            key, _, value = rest.partition("=")
            target = self.values if kind == "INSTRUMENTATION_STATUS" else self.result
            target[key] = value
            self.open = target, key
        elif kind == "INSTRUMENTATION_STATUS_CODE":
            self.status(int(rest), now)
        elif kind == "INSTRUMENTATION_CODE":
            self.code = rest.strip()
        else:
            self.problems.append(text)

    def status(self, code: int, now: float):
        values, self.values = self.values, {}
        if values.get("numtests", "").isdigit():
            self.expected = int(values["numtests"])
        name, class_name = values.get("test"), values.get("class")
        if not name or not class_name:
            return
        if code == STARTED:
            self.cases.append(Case(class_name, name, now))
            return
        case = self.cases[-1] if self.cases else None
        if case is None or (case.class_name, case.name) != (class_name, name) or case.status != STARTED:
            # 类没能初始化时，失败的用例不会先报告开始
            case = Case(class_name, name, now)
            self.cases.append(case)
        case.seconds, case.status, case.trace = now - case.started, code, values.get("stack", "")

    def broken(self) -> str:
        """Return why the run is not complete, or an empty text."""
        finished = sum(case.status != STARTED for case in self.cases)
        if self.code == COMPLETED and finished == (self.expected or 0) and not self.result.get("shortMsg"):
            return ""
        reason = self.result.get("shortMsg") or "; ".join(self.problems) or ("fewer results than tests" if self.code else "")
        # 恢复逻辑把 Instrumentation run failed due to 当作应用崩溃，断线不能用这句话，否则整道重跑通过了也还是红灯
        return (f"Test run failed to complete. {f'Instrumentation run failed due to {reason}' if reason else 'The connection to the device ended early'}. "
                f"Expected {self.expected if self.expected is not None else 'an unknown number of'} tests, received {finished}")


def module_of(task: str) -> str:
    """Return the folder of a module, such as modules/playback/runtime for :playback:runtime."""
    path = task.strip(":").replace(":", "/")
    return path if path == "app" else f"modules/{path}"


def parse_arguments(arguments: list[str]) -> tuple[list[str], dict[str, str]]:
    """Return (modules, arguments of the test runner) of a Gradle command line."""
    modules, runner = [], {}
    for argument in arguments:
        if match := TASK.fullmatch(argument):
            modules.append(module_of(match[1]))
        elif argument.startswith(ARGUMENT):
            key, separator, value = argument.removeprefix(ARGUMENT).partition("=")
            if not separator:
                raise ValueError(f"Instrumentation argument without a value: {argument}")
            runner[key] = value
        elif argument.startswith(":"):
            raise ValueError(f"Not a task that prebuilt tests can run: {argument}")
    if not modules:
        raise ValueError("No connected test task was given")
    return modules, runner


def built_apk(folder: Path) -> tuple[Path, str] | None:
    """Return (APK for the emulator, package name) from the metadata that Gradle writes next to its APKs."""
    metadata = folder / "output-metadata.json"
    if not metadata.is_file():
        return None
    data = json.loads(metadata.read_text(encoding="utf-8"))

    def abi(element):
        return next((one["value"] for one in element.get("filters", []) if one.get("filterType") == "ABI"), "")

    chosen = {abi(element): element["outputFile"] for element in data["elements"]}
    name = chosen.get(EMULATOR_ABI) or chosen.get("")
    if not name:
        raise ValueError(f"No APK for {EMULATOR_ABI} in {folder}")
    return folder / name, data["applicationId"]


def collect(root: Path, output: Path):
    """Copy the APKs of every module that has emulator tests, and write down what belongs together."""
    if output.exists():
        raise ValueError(f"Output already exists: {output}")
    manifest = {}
    for folder in sorted(root.glob("**/build/outputs/apk/androidTest/debug")):
        module = folder.relative_to(root).as_posix().partition("/build/")[0]
        entry = {}
        for role, source in (("test", folder), ("app", root / module / "build/outputs/apk/debug")):
            if built := built_apk(source):
                target = output / module / f"{role}.apk"
                target.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(built[0], target)
                entry[role] = {"file": target.relative_to(output).as_posix(), "package": built[1]}
        if "test" not in entry or module == "app" and "app" not in entry:
            raise ValueError(f"Incomplete test APKs: {module}")
        manifest[module] = entry
    if "app" not in manifest:
        raise ValueError("The test APKs of the app are missing")
    (output / MANIFEST).write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    print(f"Collected the test APKs of {', '.join(manifest)}", flush=True)


class Device:
    def __init__(self, serial: str, env: dict[str, str]):
        self.env, self.prefix = env, ["adb", "-s", serial]

    def adb(self, *arguments, check=True, timeout=600) -> str:
        try:
            done = subprocess.run([*self.prefix, *arguments], env=self.env, capture_output=True, text=True,
                                  encoding="utf-8", errors="replace", timeout=timeout)
        except subprocess.TimeoutExpired as problem:
            # 掉线后的清理命令会一直等，不能因此丢掉已经有的测试结果
            if check:
                raise ValueError(f"adb {' '.join(arguments[:2])} did not answer") from problem
            return ""
        if check and done.returncode:
            raise ValueError(f"adb {' '.join(arguments[:2])} failed: {(done.stderr or done.stdout).strip()[-500:]}")
        return done.stdout

    def shell(self, *arguments, **options) -> str:
        return self.adb("shell", shlex.join(arguments), **options)

    def start(self, *arguments, **options) -> subprocess.Popen:
        return subprocess.Popen([*self.prefix, *arguments], env=self.env, stdout=subprocess.PIPE, stdin=subprocess.DEVNULL,
                                text=True, encoding="utf-8", errors="replace", **options)

    def install(self, apk: Path, api: int, *options):
        self.adb("install", *(["--bypass-low-target-sdk-block"] if api >= 34 else []), "-t", *options, str(apk))


class NewestLines:
    """The end of a log, because that is where a crash is explained."""

    def __init__(self, lines=()):
        self.lines, self.size, self.dropped = deque(), 0, 0
        for line in lines:
            self.add(line)

    def add(self, line: str):
        self.lines.append(line)
        self.size += len(line)
        while self.size > LOG_LIMIT:
            self.size -= len(self.lines.popleft())
            self.dropped += 1

    def save(self, path: Path):
        note = [f"[{self.dropped} older lines were left out]\n"] if self.dropped else []
        path.write_text("".join([*note, *self.lines]), encoding="utf-8")


class LogcatSplitter:
    """Write the log of each test into a file of its own, from the line that it started to the line that it finished.

    Everything else, such as the start of the app before the first test, goes into one more file.
    """

    def __init__(self, device: Device, folder: Path):
        self.folder, self.file, self.outside = folder, None, NewestLines()
        folder.mkdir(parents=True, exist_ok=True)
        self.process = device.start("logcat", "-T", "1", "-v", "threadtime", "-b", "main", "-b", "crash", stderr=subprocess.DEVNULL)
        self.thread = threading.Thread(target=self.read, daemon=True)
        self.thread.start()

    def read(self):
        for line in self.process.stdout:
            self.line(line)
        self.close()

    def line(self, line: str):
        event = LOG_EVENT.search(line)
        if event and event[1] == "started":
            self.close()
            name = re.sub(r"[/\0]", "_", f"logcat-{event[3]}-{event[2]}.txt")
            self.file = open(self.folder / name, "w", encoding="utf-8")
        if self.file:
            self.file.write(line)
        else:
            self.outside.add(line)
        if event and event[1] == "finished":
            self.close()

    def close(self):
        if self.file:
            self.file.close()
            self.file = None

    def stop(self):
        # 最后一条用例的日志可能比测试结果晚到
        deadline = time.monotonic() + 5
        while self.file and time.monotonic() < deadline:
            time.sleep(0.1)
        self.process.terminate()
        self.thread.join(10)
        self.outside.save(self.folder / OUTSIDE_TESTS)


def decisive_lines(log: list[str], package: str) -> list[str]:
    """Return the lines of a device log that say how the processes of a package ended."""
    name = re.escape(package)
    # 崩溃堆栈的每一行都不带包名，靠写日志的进程号认出来；原生崩溃由另一个进程代写
    written_for_it = re.compile(rf"\bProcess: {name}\b|>>> {name}\b")
    started = re.compile(rf"\bStart proc (\d+):{name}\b")
    lines = [(line, head) for line in log if (head := LOG_HEAD.match(line))]
    writers = {head[1] for line, head in lines if written_for_it.search(line)}
    writers |= {found[1] for line, _ in lines if (found := started.search(line))}
    decisive, frames = [], 0
    for line, head in lines:
        if (package in line and ENDED.search(line)) or (head[2] in CRASH_TAGS and head[1] in writers):
            frames = frames + 1 if STACK_FRAME.search(line) else 0
            if frames <= SHOWN_FRAMES:
                decisive.append(line)
    return decisive


def explain_broken_run(device: Device, package: str, folder: Path, since: str):
    """Keep what the device knows about the end of the app, and show the decisive lines in the output of the job.

    An ANR or a kill for lack of memory is only in the system logs, and Android forgets its reasons once the package is removed.
    """
    def ask(name, *arguments):
        # 卡住的设备不能每条命令再拖十分钟，问不到就留空
        answer = device.shell(*arguments, check=False, timeout=60).splitlines(keepends=True)
        NewestLines(answer).save(folder / name)
        return answer

    log = ask("broken-run-log.txt", "logcat", "-v", "threadtime", "-b", "main", "-b", "system", "-b", "events", "-b", "crash", "-t", since)
    reasons = ask("broken-run-exit-reasons.txt", "dumpsys", "activity", "exit-info", package)
    ask("broken-run-dropbox.txt", "dumpsys", "dropbox", "--print")
    shown = [line.strip() for line in [*decisive_lines(log, package), *(one for one in reasons if EXIT_REASON.search(one))]]
    print(f"The run of {package} broke off. What the device says about it, more is in broken-run-*.txt of the report:", flush=True)
    if len(shown) > SHOWN_LINES:
        print(f"  ... {len(shown) - SHOWN_LINES} earlier lines are left out here", flush=True)
    for line in shown[-SHOWN_LINES:] or ["nothing"]:
        print(f"  {line}", flush=True)


def write_report(path: Path, run: Instrumentation, serial: str):
    """Write the results in the format of the Android Gradle Plugin."""
    def clean(text):
        return NOT_IN_XML.sub("?", text)

    def element(case):
        made = ET.Element("testcase", name=clean(case.name), classname=clean(case.class_name), time=f"{case.seconds:.3f}")
        if case.status in (IGNORED, ASSUMPTION):
            ET.SubElement(made, "skipped").text = clean(case.trace) or None
        elif case.status != PASSED:
            ET.SubElement(made, "failure").text = clean(case.trace or run.broken())
        return made

    cases = list(run.cases)
    if run.broken() and all(case.status != STARTED for case in cases):
        # 没有正在跑的用例可以记这次中断，另记一条；名字里有连字符，不会被当成真实的测试类
        cases.append(Case("android-test", "testRunFailed", 0))
    suites = {}
    for case in cases:
        suites.setdefault(case.class_name, []).append((case, element(case)))
    root = ET.Element("testsuites")
    for name, made in suites.items():
        found = {tag: sum(one.find(tag) is not None for _, one in made) for tag in ("failure", "skipped")}
        suite = ET.SubElement(root, "testsuite", name=clean(name), tests=str(len(made)), failures=str(found["failure"]), errors="0",
                              skipped=str(found["skipped"]), time=f"{sum(case.seconds for case, _ in made):.3f}")
        ET.SubElement(ET.SubElement(suite, "properties"), "property", name="device", value=serial)
        suite.extend(one for _, one in made)
    path.parent.mkdir(parents=True, exist_ok=True)
    ET.indent(root)
    ET.ElementTree(root).write(path, encoding="utf-8", xml_declaration=True)


def instrument(device: Device, runner: str, arguments: dict[str, str]) -> Instrumentation:
    run = Instrumentation()
    extras = [part for key, value in arguments.items() for part in ("-e", key, value)]
    process = device.start("shell", shlex.join(["am", "instrument", "-r", "-w", *extras, runner]), stderr=subprocess.STDOUT)
    for line in process.stdout:
        before = len([case for case in run.cases if case.status not in (STARTED, PASSED, IGNORED, ASSUMPTION)])
        run.line(line.rstrip("\r\n"), time.monotonic())
        failed = [case for case in run.cases if case.status not in (STARTED, PASSED, IGNORED, ASSUMPTION)]
        if len(failed) > before:
            print(f"{failed[-1].class_name} > {failed[-1].name} FAILED\n{failed[-1].trace}", flush=True)
    process.wait()
    return run


def run_module(root: Path, apks: Path, module: str, entry: dict, device: Device, serial: str, arguments: dict[str, str]) -> bool:
    api = int(device.shell("getprop", "ro.build.version.sdk"))
    test, app = entry["test"], entry.get("app")
    target = (app or test)["package"]
    packages = [one["package"] for one in (app, test) if one]
    if api >= 33:
        device.shell("settings", "put", "global", "verifier_verify_adb_installs", "0", check=False)
    for package in packages:
        device.adb("uninstall", package, check=False)
    try:
        if app:
            device.install(apks / app["file"], api)
        device.install(apks / test["file"], api, "-g")
        if api >= 35:
            device.shell("am", "set-debug-app", target, check=False)
        found = re.search(rf"^instrumentation:({re.escape(test['package'])}/\S+) ", device.shell("pm", "list", "instrumentation"), re.MULTILINE)
        if not found:
            raise ValueError(f"{test['package']} has no instrumentation")
        results = root / module / RESULTS
        since = device.shell("date", "+%s.000", check=False).strip()
        logs = LogcatSplitter(device, results / serial)
        try:
            run = instrument(device, found[1], arguments)
            # 先写结果，取日志时出任何问题都不能丢掉它
            write_report(results / f"TEST-{serial}-{module.replace('/', '-')}.xml", run, serial)
            if run.broken():
                explain_broken_run(device, target, results / serial, since)
        finally:
            logs.stop()
    finally:
        if api >= 35:
            device.shell("am", "clear-debug-app", check=False)
        for package in packages:
            device.adb("uninstall", package, check=False)
    failed = sum(case.status not in (PASSED, IGNORED, ASSUMPTION) for case in run.cases)
    skipped = sum(case.status in (IGNORED, ASSUMPTION) for case in run.cases)
    print(f"{module}: {len(run.cases)} tests, {failed} failed, {skipped} skipped" + (f". {run.broken()}" if run.broken() else ""), flush=True)
    return not failed and not run.broken()


def run(root: Path, env: dict[str, str], arguments: list[str]) -> int:
    """Run what a Gradle command line with connected test tasks asks for; return 0 when every test passed."""
    modules, runner = parse_arguments(arguments)
    apks = root / env[APKS_ENV]
    manifest = json.loads((apks / MANIFEST).read_text(encoding="utf-8"))
    if missing := [module for module in modules if module not in manifest]:
        raise ValueError(f"No test APKs for {', '.join(missing)}")
    serial = env["ANDROID_SERIAL"]
    device = Device(serial, env)
    # 一个模块失败后仍跑完其余模块，一次就能看到全部失败
    passed = [run_module(root, apks, module, manifest[module], device, serial, runner) for module in modules]
    return 0 if all(passed) else 1


def command(root: Path, env: dict[str, str], arguments: list[str]) -> subprocess.CompletedProcess:
    """Run a command of a test lane: connected tests from finished APKs when there are any, everything else as it stands."""
    if arguments[0] != "./gradlew" or not env.get(APKS_ENV):
        return subprocess.run(arguments, cwd=root, env=env)
    try:
        return subprocess.CompletedProcess(arguments, run(root, env, arguments[1:]))
    except ValueError as failure:
        print(f"Prebuilt tests failed: {failure}", flush=True)
        return subprocess.CompletedProcess(arguments, 1)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    subcommands = parser.add_subparsers(dest="action", required=True)
    collecting = subcommands.add_parser("collect")
    collecting.add_argument("--root", type=Path, default=Path.cwd())
    collecting.add_argument("--output", type=Path, required=True)
    options = parser.parse_args()
    try:
        collect(options.root, options.output)
    except (OSError, ValueError, KeyError) as error:
        sys.exit(f"Could not collect the test APKs: {error}")
