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
import signal
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET

from change_scope import SHIPPED, TEST_SOURCE, UNIT_TEST, changed_files, git, merge_base, module_of, modules, \
    test_classes, test_scopes, users_in_module
from change_guard import FIX
from guard_tests import cases, pair


REFACTOR = re.compile(r'^\s*refactor\b', re.IGNORECASE)
COMPILE_ERROR = re.compile(r'^e: (?:file://)?(/?[^:\n]+(?::[\\/][^:\n]+)?\.(?:kt|java)):\d+', re.MULTILINE)
JAVA_ERROR = re.compile(r'^(/[^:\n]+\.java):\d+: error:', re.MULTILINE)
# 测试按名字去找类或方法时，另一个版本里没有就到运行期才报出来，和编译不过是一回事
MISSING = re.compile(r'NoSuchMethodE(?:rror|xception)|NoSuchFieldE(?:rror|xception)|NoClassDefFoundError|ClassNotFoundException')
OWN_FRAME = re.compile(r'\n\s*at (?:\S+/)?moe\.ouom\.[^(\n]+\(([\w$-]+\.(?:kt|java)):\d+\)')
# 除了产品代码，还有这些也会改变测试跑出来的结果
BUILD_INPUT = re.compile(r'(?:^|/)(?:src/debug|build-logic)/|^gradle/|\.gradle(?:\.kts)?$|(?:^|/)gradle\.properties$')
ROUNDS = 5
# 有的辅助文件被两百多个测试类用到，全跑两遍太久，Windows 的命令行也放不下；没跑的会写进结果
HELPER_LIMIT = 60
# 不能放进工作区：对比时会检查工作区是否干净
LOGS = Path(os.environ["RUNNER_TEMP"]) / "behavior-evidence" if os.environ.get("RUNNER_TEMP") \
    else Path(tempfile.gettempdir()) / f"behavior-evidence-{os.getpid()}"


@dataclass
class Outcome:
    passed: list = field(default_factory=list)
    failed: dict = field(default_factory=dict)
    unusable: list = field(default_factory=list)
    # 不同模块里会有同名的测试类
    failed_in: set = field(default_factory=set)
    problem: str = ""

    @property
    def ran(self):
        return bool(self.passed or self.failed)


def reports(root, directory):
    """Yield the test reports of a module; a test process that died can leave half a file."""
    for path in sorted((root / directory / "build/test-results/testDebugUnitTest").glob("TEST-*.xml")):
        try:
            yield ET.parse(path).getroot()
        except ET.ParseError:
            continue


def looked_up_by_the_test(text, test_files):
    """Whether a test failed because it asks for a class or member by name that this version does not have.

    The same error from the code of the app is a crash that users would meet too.
    """
    if not MISSING.search(text.split("\n\tat ", 1)[0]):
        return False
    first = OWN_FRAME.search(text)
    return first is None or first[1] in test_files


def results(root, directories, test_files):
    """Read the reports of these modules."""
    outcome = Outcome()
    for directory in directories:
        for suite in reports(root, directory):
            for case in suite.iter("testcase"):
                name = f"{case.get('classname')}.{case.get('name')}"
                problem = case.find("failure") if case.find("failure") is not None else case.find("error")
                if case.find("skipped") is not None:
                    continue
                if problem is None:
                    outcome.passed.append(name)
                    continue
                text = f"{problem.get('type') or ''} {problem.get('message') or ''}\n{problem.text or ''}"
                if case.get("name") == "initializationError" or looked_up_by_the_test(text, test_files):
                    outcome.unusable.append(name)
                else:
                    outcome.failed[name] = (problem.get("message") or problem.get("type") or "").strip().split("\n")[0][:200]
                    outcome.failed_in.add((directory, name))
    return outcome


def silent(root, selected, known):
    """Return the chosen classes that left no report, for example because the test process died."""
    missing = []
    for module, classes in selected.items():
        # 按报告里写的类名找：类名太长时 Gradle 会缩短文件名
        reported = set()
        for suite in reports(root, known[module]):
            reported |= {(name or "").split("$")[0] for name in (suite.get("name"), *(case.get("classname") for case in suite.iter("testcase")))}
        missing += [name for name in classes if name not in reported]
    return missing


def tracked(root, commit):
    return set(git(root, "ls-tree", "-r", "--name-only", "-z", commit).split("\0")) - {""}


class Workspace:
    """Swap files of the checkout between two commits and put everything back."""

    def __init__(self, root):
        self.root = root
        self.touched = set()

    def swap(self, paths, commit):
        """Make these files the ones of a commit; without a commit they are removed."""
        paths = set(paths)
        self.touched |= paths
        present = paths & tracked(self.root, commit) if commit else set()
        # 先删后写：文件夹换成软链接时，旧内容不能沿着链接写到别处
        for path in sorted(paths - present, reverse=True):
            target = self.root / path
            if target.is_symlink() or target.is_file():
                target.unlink()
            for parent in target.parents:
                if parent == self.root or parent.is_symlink() or not parent.is_dir() or any(parent.iterdir()):
                    break
                parent.rmdir()
        if present:
            # 交给 git 写，软链接、执行位和换行符都和检出时一样；暂存区不变
            subprocess.run(["git", "-C", str(self.root), "--literal-pathspecs", "restore", "--worktree", f"--source={commit}",
                            "--pathspec-from-file=-", "--pathspec-file-nul"], input="\0".join(sorted(present)).encode("utf-8"), check=True)

    def restore(self):
        if self.touched:
            self.swap(self.touched, "HEAD")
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


def selection(root, paths, known, without=()):
    """Return ({module: test classes}, classes left out) for these files and for the tests that use their helpers.

    Tests in the files of `without` are not chosen: only their version from the other commit fits this code.
    """
    selected = {}
    for path in sorted(paths):
        module = module_of(path, known)
        source = root / path
        if module and UNIT_TEST.search(path) and source.is_file():
            selected.setdefault(module, set()).update(test_classes(source.read_text(encoding="utf-8")))
    # 断言可能写在辅助文件里，改了它，用到它的测试就都变了
    users = sorted((module, name) for module in known for path, text in users_in_module(root, module, known, paths).items()
                   if path not in without for name in test_classes(text) if name not in selected.get(module, ()))
    for module, name in users[:HELPER_LIMIT]:
        selected.setdefault(module, set()).add(name)
    return {module: sorted(classes) for module, classes in selected.items() if classes}, [name for _, name in users[HELPER_LIMIT:]]


def uncompiled(root, output):
    """Return the files that Gradle could not compile, relative to the checkout where possible."""
    broken = set()
    for name in COMPILE_ERROR.findall(output) + JAVA_ERROR.findall(output):
        # Windows 上报的是 /D:/…，去掉前面的斜杠才是路径
        absolute = Path(re.sub(r'^/(?=[A-Za-z]:)', "", name.replace("%20", " ")))
        try:
            broken.add(absolute.resolve().relative_to(root.resolve()).as_posix())
        except ValueError:
            broken.add(absolute.as_posix())
    return broken


def experiment(workspace, tests, known, other, extra, gradle=run_gradle, say=print):
    """Run the tests; those that do not compile against this version are left out and the rest runs again.

    Another test may need a helper from a file that was left out, so its version from the other commit takes its
    place first. When that does not compile either, the file goes.
    """
    root = workspace.root
    test_files = {Path(path).name for commit in ("HEAD", other) for path in tracked(root, commit) if TEST_SOURCE.search(path)}
    remaining, replaced, unusable, outcome = set(tests), set(), [], Outcome()
    for _ in range(ROUNDS):
        selected, left_out = selection(root, remaining, known, unusable)
        if not selected:
            return Outcome(unusable=unusable)
        directories = [known[module] for module in selected]
        for directory in directories:
            shutil.rmtree(root / directory / "build/test-results/testDebugUnitTest", ignore_errors=True)
        say(f"Running {sum(map(len, selected.values()))} test classes in {', '.join(selected)}", flush=True)
        code, output = gradle(root, selected, extra)
        broken = uncompiled(root, output)
        outcome = results(root, directories, test_files)
        ours = broken & (remaining | replaced)
        if not ours:
            missing = silent(root, selected, known) if code else []
            # 别的模块编译不过，不影响已经跑完的结果
            if broken:
                outcome.problem = f"{len(broken)} other files do not compile, for example {min(broken)}"
            elif not outcome.ran and not outcome.unusable:
                outcome.problem = "Gradle failed before any test ran\n" + "\n".join(output.splitlines()[-30:])
            elif missing:
                outcome.problem = f"{len(missing)} test classes gave no result, for example {missing[0]}"
            elif left_out:
                outcome.problem = f"{len(left_out)} more test classes use a changed test helper and were not run, for example {left_out[0]}"
            break
        workspace.swap(ours & remaining, other)
        workspace.swap(ours & replaced, None)
        unusable += sorted(ours & remaining)
        replaced = replaced - ours | ours & remaining
        remaining -= ours
    else:
        outcome.problem = f"Some tests still do not compile after {ROUNDS} attempts"
    outcome.unusable += unusable
    return outcome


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
                             new_on_old.problem.splitlines()[:1] + new_on_old.unusable))
    if old_on_new is not None and (old_on_new.problem or old_on_new.unusable):
        findings.append((False, "The old tests could not all be compared",
                         "Nobody knows whether these still pass: they only fit the old code, or something around them does "
                         "not compile. Check that their new version still expects the same results.",
                         old_on_new.problem.splitlines()[:1] + old_on_new.unusable))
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
        lines += [f"  - `{' '.join(entry.replace('`', chr(39)).split())[:220]}`" for entry in found[:tests]]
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


def source_cases(path, text):
    if path.endswith(".java"):
        # 换成 Kotlin 的写法，就能用同一套解析
        text = re.sub(r'\bvoid(?=\s+\w+\s*\()', "fun", re.sub(r'\)[ \t]*throws[ \t][\w., \t]+', ") ", text))
    return cases(path, text)


def deleted_tests(root, tests, base, known):
    """Return (module directory, pattern) for each test that no longer exists; a renamed or moved test still does."""
    sides = []
    for commit, paths in ((base, [old for old, _ in tests]), ("HEAD", [new for _, new in tests])):
        found = []
        for path in paths:
            if path and UNIT_TEST.search(path):
                text = git(root, "show", f"{commit}:{path}")
                scopes = test_scopes(text)
                # 文件名不一定是类名；写在抽象类里的用例由子类来跑，没有自己的类名
                directory = known.get(module_of(path, known))
                found += [((directory, next((name for name, first, last in scopes if first <= case.line <= last), None)), case)
                          for case in source_cases(path, text)]
        sides.append(found)
    # 同一个类里同名的先对上，别的类里也叫这个名字时才不会认错
    before, after = ([(owner, case) for owner, case in side if (owner, case.name) not in {(name, other.name) for name, other in others if name[1]}]
                     for side, others in (sides, sides[::-1]))
    owners = {id(case): owner for owner, case in before}
    patterns = []
    for case in pair([case for _, case in before], [case for _, case in after])[1]:
        directory, owner = owners[id(case)]
        prefix = rf"^{re.escape(owner)}(?:\$[^.]+)?\." if owner else r"\."
        # 参数化用例的名字后面带着 [0]
        patterns.append((directory, re.compile(rf"{prefix}{re.escape(case.name)}(?:\[|$)")))
    return patterns


def in_the_way(root, paths):
    """Return places this check would write to although git does not know what is there."""
    present = tracked(root, "HEAD")
    found = set()
    for path in paths:
        links = [parent for parent in Path(path).parents if (root / parent).is_symlink()]
        # 随改动一起换掉的软链接没关系，其他的会把内容引到别处
        found |= {link.as_posix() for link in links if link.as_posix() not in paths}
        if not links and path not in present and os.path.lexists(root / path):
            if not (root / path).is_dir() or (root / path).is_symlink():
                found.add(path)
    return sorted(found)


def flat(changes):
    return {path for change in changes for path in change if path}


def without_everything(workspace, outcome, changes, base, run):
    """Judge a fix again whose tests pass on the old code: the fix may be in a library version or a submodule."""
    if not outcome.ran or outcome.failed or outcome.unusable or outcome.problem:
        return outcome
    submodules = [new for _, new in changes if new and git(workspace.root, "ls-tree", "HEAD", "--", new).startswith("160000 ")]
    if submodules:
        outcome.problem = f"The change also moves {submodules[0]}, and this check cannot put a submodule back"
        return outcome
    inputs = flat(change for change in changes if any(path and BUILD_INPUT.search(path) for path in change))
    if not inputs:
        return outcome
    workspace.swap(inputs, base)
    return run()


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
        ours = any(UNIT_TEST.search(new or old) for old, new in tests) or selection(root, {new for _, new in tests if new}, known)[0]
        print(f"compare={'true' if shipped and ours else 'false'}")
        return 0
    unsaved = git(root, "status", "--porcelain", "--untracked-files=no").strip() or "\n".join(in_the_way(root, flat(changes)))
    if unsaved:
        print("Commit or move your own changes first; this check swaps files of the working tree. If an earlier run was "
              f"killed, these may be its leftovers: `git restore .` puts tracked files back, the others can go.\n{unsaved}")
        return 2
    new_tests = {new for _, new in tests if new}
    old_tests = {old for old, _ in tests if old}
    new_on_old = old_on_new = None
    deleted_failures = []
    workspace = Workspace(root)

    def run(selected, other):
        return experiment(workspace, selected, known, other, arguments.gradle, gradle)

    try:
        if shipped and new_tests:
            workspace.swap(flat(shipped), base)
            new_on_old = run(new_tests, base)
            if FIX.search(arguments.title):
                rest = [change for change in changes if change not in shipped and change not in tests]
                new_on_old = without_everything(workspace, new_on_old, rest, base, lambda: run(new_tests, base))
            workspace.restore()
        if shipped and old_tests:
            # 新加的测试文件也拿掉，否则它们和旧的辅助代码一起编译不过
            workspace.swap(flat(tests), base)
            old_on_new = run(old_tests, "HEAD")
            gone = deleted_tests(root, tests, base, known)
            for name in list(old_on_new.failed):
                if any(pattern.search(name) and (directory, name) in old_on_new.failed_in for directory, pattern in gone):
                    deleted_failures.append(f"{name}: {old_on_new.failed.pop(name)}")
    finally:
        workspace.restore()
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
    # 被结束时也要先还原工作区
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(143))
    # 中文 Windows 的控制台不认识摘要里的符号
    sys.stdout.reconfigure(errors="replace")
    sys.exit(main())
