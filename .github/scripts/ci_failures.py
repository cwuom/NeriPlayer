"""Collect every failure of a Gradle run into one short list: file, line, what is wrong and how to fix it.

Reads the saved console output and the JUnit reports. Writes the list to the job summary, as annotations and as
a small JSON file, so that nobody has to search a log of several megabytes. Never changes the result of the run.
"""

import argparse
from dataclasses import asdict, dataclass
from itertools import takewhile
import json
import os
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET

TIMESTAMP = re.compile(r'^\ufeff?\d{4}-\d\d-\d\dT[\d:.]+Z ')
COLOR = re.compile(r'\x1b\[[\d;]*m')
COMPILE = re.compile(r'^e: (?:file://)?(?P<file>/?[^\n]+?\.(?:kts?|java)):(?P<line>\d+)(?::\d+)?:? (?P<text>.+)$')
JAVA = re.compile(r'^(?P<file>/[^\n:]+\.java):(?P<line>\d+): error: (?P<text>.+)$')
LINT = re.compile(r'^(?P<file>/[^\n]+?):(?P<line>\d+): Error: (?P<text>.+?) \[(?P<id>[A-Za-z_]\w+)(?: from [^\]]+)?\]$')
CRAP = re.compile(r'^FAIL (?P<file>\S+):(?P<line>\d+) (?P<owner>[^\s#]+)#(?P<method>[^(]+)\(\S* CRAP=(?P<score>[\d.]+)')
CONSOLE_TEST = re.compile(r'^(?P<owner>[\w$.]+) > (?P<name>.+) FAILED$')
CONSOLE_CAUSE = re.compile(r'^\s+(?P<text>[\w.$]+(?:Error|Exception|Failure)\b.*?)(?: at (?P<file>[\w$]+\.(?:kt|java)):(?P<line>\d+))?$')
TASK = re.compile(r"^Execution failed for task '(?P<task>[^']+)'")
OWN_FRAME = re.compile(r'at moe\.ouom\.[^\n(]*\((?P<file>[\w$]+\.(?:kt|java)):(?P<line>\d+)\)')
# 这些任务的失败有专门的解析；没解析出东西时仍要列出来，例如测试进程被系统杀掉
EXPLAINED = ((re.compile(r'(?:test\w*UnitTest|testSyncIntegration)$'), "test"), (re.compile(r'[vV]erify\w*Crap$'), "crap"),
             (re.compile(r'lint\w*$', re.IGNORECASE), "lint"), (re.compile(r'(?:compile|ksp)\w*$'), "compile"))
SOURCE_ROOTS = ("app/src/main/java", "app/src/main/kotlin")
ADVICE = {
    "compile": "Fix the source; everything after it did not run.",
    "test": "Fix the code when the test describes wanted behavior. Change the test only when the behavior was meant to change, "
            "and say so in the pull request.",
    "crap": "Cover both sides of every branch in a unit test, or move the decision into a small function that has one. "
            "Do not remove the method from the scope and do not split it just to lower the number.",
    "lint": "Fix the cause. Do not add a baseline or a suppression, whatever the lint message proposes.",
    "gate": "Read the lines below; docs/architecture/README_EN.md says where the code belongs. Do not raise the limit.",
    "flaky": "Failed first and passed when it ran again. Find what it races with; it will block somebody else later.",
}
TITLES = {"compile": "Does not compile", "test": "Tests fail", "crap": "Complex code without enough tests (CRAP above 9)",
          "lint": "Lint errors", "gate": "Other checks", "flaky": "Unstable tests"}


@dataclass(frozen=True)
class Failure:
    kind: str
    file: str
    line: int
    name: str
    text: str


def clean(log):
    return [COLOR.sub("", TIMESTAMP.sub("", line)).rstrip() for line in log.splitlines()]


def relative(path, root):
    path = path.replace("%20", " ")
    prefix = str(root).rstrip("/") + "/"
    if path.startswith(prefix):
        return path[len(prefix):]
    # 从别处下载的日志，根目录和本机不同
    match = re.search(r'/((?:app|modules|ios|build-logic|buildSrc|ksp-\w+|np-submodule|hidden-api)/.*)$', path)
    return match[1] if match else path


def source_path(root, suffix):
    """CRAP reports paths below the source root; find the module they belong to."""
    for base in SOURCE_ROOTS:
        if (root / base / suffix).is_file():
            return f"{base}/{suffix}"
    match = next(iter(sorted((root / "modules").glob(f"**/src/main/*/{suffix}"))), None) if (root / "modules").is_dir() else None
    return match.relative_to(root).as_posix() if match else suffix


def from_log(log, root):
    lines = clean(log)
    found = []
    for index, line in enumerate(lines):
        match = COMPILE.match(line) or JAVA.match(line)
        if match:
            found.append(Failure("compile", relative(match["file"], root), int(match["line"]), "", match["text"]))
            continue
        match = LINT.match(line)
        if match:
            found.append(Failure("lint", relative(match["file"], root), int(match["line"]), match["id"], match["text"]))
            continue
        match = CRAP.match(line)
        if match:
            method = f"{match['owner'].rsplit('.', 1)[-1]}.{match['method']}"
            found.append(Failure("crap", source_path(root, match["file"]), int(match["line"]), method,
                                 f"score {float(match['score']):.1f}, limit 9"))
            continue
    return list(dict.fromkeys(found))


def unexplained(log, found):
    """Return the failed tasks whose reason is not in the list yet."""
    lines = clean(log)
    missing = []
    for index, line in enumerate(lines):
        match = TASK.match(line)
        if not match:
            continue
        task = match["task"]
        kind = next((kind for pattern, kind in EXPLAINED if pattern.search(task)), None)
        module = task.rpartition(":")[0]
        directory = "app/" if module == ":app" else f"modules{module.replace(':', '/')}/"
        # 控制台里的测试失败只有文件名，看不出是哪个模块的
        if kind and any(failure.kind in (kind, "flaky" if kind == "test" else kind)
                        and (failure.file.startswith(directory) or "/" not in failure.file) for failure in found):
            continue
        reason = "\n".join(later.strip() for later in takewhile(lambda later: later.strip().startswith(">"), lines[index + 1:index + 6]))
        # 其余检查把具体原因打印在失败报告之前，取这个任务自己的输出
        missing.append(Failure("gate", "", 0, task, (reason if kind else task_output(lines, task)) or reason))
    return list(dict.fromkeys(missing))


def task_output(lines, task, limit=12):
    headings = (f"> Task {task}", f"> Task {task} FAILED")
    output = []
    for index, line in enumerate(lines):
        if line not in headings:
            continue
        for later in lines[index + 1:]:
            if later.startswith(("> Task ", "FAILURE:", "* What went wrong")):
                break
            if later.strip():
                output.append(later.strip())
    return "\n".join(list(dict.fromkeys(output))[:limit])


def from_reports(root, since=0):
    """Return failed and unstable tests; a retried test appears several times in one report."""
    attempts = {}
    for report in sorted(root.glob("**/build/test-results/**/TEST-*.xml")):
        # 本机上可能留着上一次运行的报告
        if report.stat().st_mtime < since:
            continue
        module = report.relative_to(root).as_posix().split("/build/", 1)[0]
        try:
            cases = list(ET.parse(report).iter("testcase"))
        except ET.ParseError:
            continue
        for case in cases:
            problem = case.find("failure") if case.find("failure") is not None else case.find("error")
            attempts.setdefault((module, report.parent.name, case.get("classname"), case.get("name")), []).append(problem)
    found = []
    for (module, _, owner, name), problems in attempts.items():
        failed = [problem for problem in problems if problem is not None]
        if not failed:
            continue
        problem = failed[0]
        frames = [frame for frame in OWN_FRAME.finditer(problem.text or "") if frame["file"].split(".")[0] in owner]
        frame = frames[0] if frames else None
        suffix = owner.rsplit(".", 1)[0].replace(".", "/") + "/" + (frame["file"] if frame else owner.rsplit(".", 1)[-1].split("$")[0] + ".kt")
        path = next((candidate.relative_to(root).as_posix() for candidate in sorted((root / module / "src").glob(f"*/*/{suffix}"))),
                    f"{module}/src/test/java/{suffix}")
        message = (problem.get("message") or problem.get("type") or "").strip().splitlines()
        found.append(Failure("test" if len(failed) == len(problems) else "flaky", path, int(frame["line"]) if frame else 0,
                             f"{owner.rsplit('.', 1)[-1]}.{name}", " ".join(message)[:400]))
    return found


def from_console(log):
    """Failed tests as printed on the console, for logs without their reports."""
    lines = clean(log)
    found = []
    for index, line in enumerate(lines):
        match = CONSOLE_TEST.match(line)
        if match:
            cause = CONSOLE_CAUSE.match(lines[index + 1]) if index + 1 < len(lines) else None
            found.append(Failure("test", cause["file"] or "" if cause else "", int(cause["line"] or 0) if cause else 0,
                                 f"{match['owner'].rsplit('.', 1)[-1]}.{match['name']}", cause["text"] if cause else ""))
    return list(dict.fromkeys(found))


def report(failures):
    lines = []
    for kind in TITLES:
        chosen = [failure for failure in failures if failure.kind == kind]
        if not chosen:
            continue
        lines += [f"### {TITLES[kind]} ({len(chosen)})", "", ADVICE[kind], ""]
        for failure in chosen[:40]:
            place = failure.file + (f":{failure.line}" if failure.line else "")
            label = " ".join(part for part in (f"`{place}`" if place else "", f"**{failure.name}**" if failure.name else "") if part)
            if "\n" in failure.text:
                lines += [f"- {label}", "", "  ```text", *(f"  {line}" for line in failure.text.splitlines()), "  ```", ""]
            else:
                lines.append(f"- {label} {failure.text}".rstrip())
        if len(chosen) > 40:
            lines.append(f"- … and {len(chosen) - 40} more")
        lines.append("")
    return "\n".join(lines)


def annotation(failure):
    def escape(text):
        return text.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")

    level = "warning" if failure.kind == "flaky" else "error"
    place = f"file={failure.file},line={max(1, failure.line)}," if failure.file else ""
    return f"::{level} {place}title={escape(TITLES[failure.kind]).replace(',', '%2C').replace(':', '%3A')}::" \
           + escape(f"{failure.name} {failure.text}".strip()[:900])


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument("--log", type=Path, help="saved console output of the Gradle run")
    parser.add_argument("--output", type=Path, help="write the list as JSON")
    parser.add_argument("--since", type=float, default=0, help="ignore test reports older than this time")
    arguments = parser.parse_args(argv)
    root = arguments.root.resolve()
    log = arguments.log.read_text(encoding="utf-8", errors="replace") if arguments.log and arguments.log.is_file() else ""
    failures = from_log(log, root) + from_reports(root, arguments.since)
    known = {failure.name for failure in failures}
    failures += [failure for failure in from_console(log) if failure.name not in known]
    failures += unexplained(log, failures)
    text = report(failures)
    print(text or "No failure was found in the log or the test reports.")
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary and text:
        with Path(summary).open("a", encoding="utf-8") as output:
            output.write(text)
    if os.environ.get("GITHUB_ACTIONS"):
        # GitHub 每一步只收 10 条 error 注解，多出来的在摘要里
        for failure in failures[:10]:
            print(annotation(failure))
    if arguments.output:
        arguments.output.parent.mkdir(parents=True, exist_ok=True)
        arguments.output.write_text(json.dumps([asdict(failure) for failure in failures], ensure_ascii=False, indent=1),
                                    encoding="utf-8")
    return 0


if __name__ == "__main__":
    sys.exit(main())
