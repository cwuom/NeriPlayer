"""Run changed unit tests against the other version of the code and report what that shows.

New tests on the old code: a fix is only covered when at least one of its tests fails without it.
Old tests on the new code: every failure is behavior that changed, however the test was edited since.
The working tree is changed while it runs and put back afterwards, so it has to be clean.
"""

import argparse
from dataclasses import dataclass, field
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET

from change_scope import SHIPPED, TEST_SOURCE, UNIT_TEST, changed_files, git, merge_base, module_of, modules, test_classes
from change_guard import FIX
from guard_tests import cases, pair


REFACTOR = re.compile(r'^\s*refactor\b', re.IGNORECASE)
COMPILE_ERROR = re.compile(r'^e: (?:file://)?(/?[^:\n]+(?::[\\/][^:\n]+)?\.(?:kt|java)):\d+', re.MULTILINE)
JAVA_ERROR = re.compile(r'^(/[^:\n]+\.java):\d+: error:', re.MULTILINE)
# 旧代码里没有新加的类或方法时，运行期才报出来，和编译不过是一回事
NOT_COMPARABLE = re.compile(r'NoSuchMethodError|NoSuchFieldError|NoClassDefFoundError|ClassNotFoundException|initializationError')
ROUNDS = 4
# 不能放进工作区：对比时会检查工作区是否干净
LOGS = Path(os.environ["RUNNER_TEMP"]) / "behavior-evidence" if os.environ.get("RUNNER_TEMP") \
    else Path(tempfile.gettempdir()) / f"behavior-evidence-{os.getpid()}"


@dataclass
class Outcome:
    passed: list = field(default_factory=list)
    failed: dict = field(default_factory=dict)
    unusable: list = field(default_factory=list)
    problem: str = ""

    @property
    def ran(self):
        return bool(self.passed or self.failed)


def results(root, directories):
    """Read the reports of these modules."""
    outcome = Outcome()
    for directory in directories:
        for report in sorted((root / directory / "build/test-results/testDebugUnitTest").glob("TEST-*.xml")):
            for case in ET.parse(report).iter("testcase"):
                name = f"{case.get('classname')}.{case.get('name')}"
                problem = case.find("failure") if case.find("failure") is not None else case.find("error")
                if case.find("skipped") is not None:
                    continue
                if problem is None:
                    outcome.passed.append(name)
                    continue
                text = f"{problem.get('type') or ''} {problem.get('message') or ''}\n{problem.text or ''}"
                if NOT_COMPARABLE.search(text.split("\n\tat ", 1)[0]) or case.get("name") == "initializationError":
                    outcome.unusable.append(name)
                else:
                    outcome.failed[name] = (problem.get("message") or problem.get("type") or "").strip().split("\n")[0][:200]
    return outcome


def silent(root, selected, known):
    """Return the chosen classes that left no report, for example because the test process died."""
    missing = []
    for module, classes in selected.items():
        # 按报告里写的类名找：类名太长时 Gradle 会缩短文件名
        reported = set()
        for report in (root / known[module] / "build/test-results/testDebugUnitTest").glob("TEST-*.xml"):
            suite = ET.parse(report).getroot()
            reported |= {(name or "").split("$")[0] for name in (suite.get("name"), *(case.get("classname") for case in suite.iter("testcase")))}
        missing += [name for name in classes if name not in reported]
    return missing


class Workspace:
    """Swap files of the checkout between two commits and put everything back."""

    def __init__(self, root):
        self.root = root
        self.touched = set()

    def put(self, path, commit):
        self.touched.add(path)
        target = self.root / path
        content = subprocess.run(["git", "-C", str(self.root), "cat-file", "blob", f"{commit}:{path}"],
                                 capture_output=True) if commit else None
        if content is None or content.returncode:
            target.unlink(missing_ok=True)
        else:
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(content.stdout)

    def restore(self, head):
        for path in sorted(self.touched):
            self.put(path, head)
        self.touched.clear()


def run_gradle(root, selected, extra):
    """Run the chosen test classes; return (exit code, output)."""
    command = [str(root / ("gradlew.bat" if os.name == "nt" else "gradlew")), "--continue", *extra]
    for module, classes in sorted(selected.items()):
        command.append(f"{module}:testDebugUnitTest")
        for name in classes:
            command += ["--tests", name]
    LOGS.mkdir(parents=True, exist_ok=True)
    log = LOGS / f"gradle-{len(list(LOGS.glob('gradle-*.log'))) + 1}.log"
    # 输出写进文件而不是管道：Gradle 常驻进程会一直占着管道，读取方等不到结束
    with log.open("w", encoding="utf-8") as output:
        code = subprocess.run(command, cwd=root, stdin=subprocess.DEVNULL, stdout=output, stderr=subprocess.STDOUT).returncode
    return code, log.read_text(encoding="utf-8", errors="replace")


def selection(root, paths, known):
    selected = {}
    for path in sorted(paths):
        module = module_of(path, known)
        source = root / path
        if module and UNIT_TEST.search(path) and source.is_file():
            selected.setdefault(module, []).extend(test_classes(source.read_text(encoding="utf-8")))
    return {module: sorted(set(classes)) for module, classes in selected.items() if classes}


def experiment(root, tests, known, leave_out, extra, gradle=run_gradle, say=print):
    """Run the tests; sources that do not compile against this version are left out and the rest runs again."""
    remaining, unusable, output = set(tests), [], ""
    for _ in range(ROUNDS):
        selected = selection(root, remaining, known)
        if not selected:
            break
        directories = [known[module] for module in selected]
        for directory in directories:
            shutil.rmtree(root / directory / "build/test-results/testDebugUnitTest", ignore_errors=True)
        say(f"Running {sum(map(len, selected.values()))} test classes in {', '.join(selected)}", flush=True)
        code, output = gradle(root, selected, extra)
        broken = set()
        for name in COMPILE_ERROR.findall(output) + JAVA_ERROR.findall(output):
            # Windows 上报的是 /D:/…，去掉前面的斜杠才是路径
            absolute = Path(re.sub(r'^/(?=[A-Za-z]:)', "", name.replace("%20", " ")))
            try:
                broken.add(absolute.resolve().relative_to(root.resolve()).as_posix())
            except ValueError:
                broken.add(absolute.as_posix())
        outcome = results(root, directories)
        if outcome.ran and not broken:
            outcome.unusable += unusable
            missing = silent(root, selected, known) if code else []
            if missing:
                outcome.problem = f"{len(missing)} test classes gave no result, for example {missing[0]}"
            return outcome
        ours = broken & remaining
        if not ours:
            reason = f"{len(broken)} other files do not compile" if broken else "Gradle failed before any test ran"
            return Outcome(unusable=unusable, problem=reason + "\n" + "\n".join(output.splitlines()[-30:]))
        for path in sorted(ours):
            leave_out(path)
            unusable.append(path)
        remaining -= ours
    return Outcome(unusable=unusable)


def judge(title, new_on_old, old_on_new, deleted_failures):
    """Return [(blocking, heading, explanation, names)]."""
    fix, refactor = bool(FIX.search(title)), bool(REFACTOR.search(title))
    findings = []
    if new_on_old is not None:
        if new_on_old.failed:
            findings.append((False, "Covered", "These tests fail without the change, so they notice when it breaks again.",
                             [f"{name}: {text}" for name, text in new_on_old.failed.items()]))
        # 编译不过的那几个可能正好是证明修复的，剩下的通过说明不了什么
        elif new_on_old.ran and not new_on_old.problem and not new_on_old.unusable:
            findings.append((fix, "The changed tests also pass without the change",
                             "They do not show that anything was fixed. Write a test that fails on the old code, at the "
                             "place where users meet the problem.", new_on_old.passed))
        elif new_on_old.unusable or new_on_old.problem:
            findings.append((False, "Not provable with these tests",
                             "They only fit the new code, so nobody has seen them fail. A test through an entry point "
                             "that already existed would prove the change.",
                             new_on_old.unusable or [new_on_old.problem.splitlines()[0]]))
    if old_on_new is not None and (old_on_new.problem or old_on_new.unusable and not old_on_new.ran):
        findings.append((False, "The old tests could not all be compared",
                         "Nobody knows whether they still pass. Read the Gradle log of this job.",
                         [old_on_new.problem.splitlines()[0]] if old_on_new.problem else old_on_new.unusable))
    if deleted_failures:
        findings.append((True, "Deleted tests that would fail now",
                         "The behavior they describe changed or broke. Restore them, or change the expected result.",
                         deleted_failures))
    if old_on_new is not None and old_on_new.failed:
        findings.append((refactor, "Behavior that changed",
                         "The previous version of these tests fails on the new code. "
                         + ("A refactor must not change behavior." if refactor else "Check that each change is intended."),
                         [f"{name}: {text}" for name, text in old_on_new.failed.items()]))
    return findings


def grouped(names, classes=12, tests=4):
    """List tests below their class; one cause often fails a whole class, and that should stay readable."""
    groups = {}
    for name in names:
        test, _, text = name.partition(": ")
        owner, _, method = test.rpartition(".")
        # 带空格的名字是反引号写法的用例，类名里不会有空格
        while " " in owner or "/" in owner:
            owner, _, first = owner.rpartition(".")
            method = f"{first}.{method}"
        groups.setdefault(owner.rsplit(".", 1)[-1], []).append(f"{method}: {text}" if text else method)
    lines = []
    for owner, found in list(groups.items())[:classes]:
        lines.append(f"- **{owner or 'Files'}** ({len(found)})")
        lines += [f"  - `{entry[:220].replace('`', chr(39))}`" for entry in found[:tests]]
        if len(found) > tests:
            lines.append(f"  - … and {len(found) - tests} more")
    if len(groups) > classes:
        lines.append(f"- … and {len(groups) - classes} more classes")
    return lines


def report(findings):
    lines = []
    for blocking, heading, explanation, names in findings:
        lines += [f"## {'❌ ' if blocking else ''}{heading}", "", explanation, "", *grouped(names), ""]
    return "\n".join(lines) or "No unit test and shipped code changed together, so there is nothing to compare.\n"


def deleted_tests(root, tests, base):
    """Return "Class.method" of the tests that no longer exist; a renamed or moved test still does."""
    before, after = [], []
    for old, new in tests:
        for commit, path, found in ((base, old, before), ("HEAD", new, after)):
            if path and UNIT_TEST.search(path):
                found += cases(path, git(root, "show", f"{commit}:{path}"))
    return {f"{Path(case.path).stem}.{case.name}" for case in pair(before, after)[1]}


def in_the_way(root, changes):
    """Return files that git does not know at a path this check would write to."""
    present = set(git(root, "ls-tree", "-r", "--name-only", "-z", "HEAD").split("\0"))
    return [path for change in changes for path in change if path and path not in present and (root / path).exists()]


def main(argv=None, gradle=run_gradle):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument("--base", default="origin/master")
    parser.add_argument("--title", default=os.environ.get("PR_TITLE", ""))
    parser.add_argument("--output", type=Path, help="write the findings as JSON")
    parser.add_argument("--plan", action="store_true", help="only print whether there is anything to compare")
    parser.add_argument("gradle", nargs="*", help="extra Gradle arguments after --")
    arguments = parser.parse_args(argv)
    root = arguments.root.resolve()
    base = merge_base(root, arguments.base, "HEAD")
    known = modules(root)
    changes = changed_files(root, base, "HEAD")
    shipped = [(old, new) for old, new in changes if SHIPPED.search(new or old)]
    tests = [(old, new) for old, new in changes if TEST_SOURCE.search(new or old)]
    if arguments.plan:
        print(f"compare={'true' if shipped and any(UNIT_TEST.search(new or old) for old, new in tests) else 'false'}")
        return 0
    unsaved = git(root, "status", "--porcelain", "--untracked-files=no").strip() or "\n".join(in_the_way(root, changes))
    if unsaved:
        print(f"Commit or move your own changes first; this check swaps files of the working tree:\n{unsaved}")
        return 2
    new_tests = {new for _, new in tests if new}
    old_tests = {old for old, _ in tests if old}
    new_on_old = old_on_new = None
    deleted_failures = []
    workspace = Workspace(root)
    try:
        if shipped and new_tests:
            for old, new in shipped:
                for path in {old, new} - {None}:
                    workspace.put(path, base)
            new_on_old = experiment(root, new_tests, known, lambda path: workspace.put(path, base), arguments.gradle, gradle)
            workspace.restore("HEAD")
        if shipped and old_tests:
            for old, new in tests:
                if old:
                    for path in {old, new} - {None}:
                        workspace.put(path, base)
            old_on_new = experiment(root, old_tests, known, lambda path: workspace.put(path, "HEAD"), arguments.gradle, gradle)
            gone = deleted_tests(root, tests, base)
            for name in list(old_on_new.failed):
                # 参数化用例的名字后面带着 [0]
                if any(re.search(rf"(?:^|[.$]){re.escape(test)}(?:\[|$)", name) for test in gone):
                    deleted_failures.append(f"{name}: {old_on_new.failed.pop(name)}")
    finally:
        workspace.restore("HEAD")
    findings = judge(arguments.title, new_on_old, old_on_new, deleted_failures)
    text = report(findings)
    print(text)
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with Path(os.environ["GITHUB_STEP_SUMMARY"]).open("a", encoding="utf-8") as summary:
            summary.write(text)
    if arguments.output:
        arguments.output.parent.mkdir(parents=True, exist_ok=True)
        arguments.output.write_text(json.dumps([dict(zip(("blocking", "heading", "explanation", "tests"), finding))
                                                for finding in findings], ensure_ascii=False, indent=1), encoding="utf-8")
    return 1 if any(blocking for blocking, *_ in findings) else 0


if __name__ == "__main__":
    # 中文 Windows 的控制台不认识摘要里的符号
    sys.stdout.reconfigure(errors="replace")
    sys.exit(main())
