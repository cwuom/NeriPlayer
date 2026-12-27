"""Compare two commits and point out edits that make checks pass without making the code better.

Only reads git objects, needs no Android SDK and never runs code of the compared commits. "Decide" findings
fail the check: they relax a rule, switch a test off or hide a finding, which only the maintainer may accept.
"Look" findings are listed and do not fail.
"""

import argparse
from collections import Counter
from dataclasses import dataclass
import os
from pathlib import Path
import re
import secrets
import subprocess
import sys

from function_length import mask
from guard_settings import BUILD_FILES, QUALITY, lost_mutations, mutation_scope, relaxed_build, relaxed_config
from guard_tests import SIGNS, cases, declared_names, gained, named_tests, pair, shared_skips, words
from guard_workflows import checks_run, lost_checks


SOURCE = re.compile(r'\.(?:kt|java)$')
PRODUCT = re.compile(r'(?:^|/)src/(?:main|debug|release)/.*\.(?:kt|java|cpp|cc|c|h|xml)$|^ios/(?!.*Tests?/).*\.(?:kt|swift)$')
TESTS = re.compile(r'(?:^|/)(?:src/(?:test|androidTest|testFixtures|commonTest|jvmTest|iosTest|appleTest|engineTest)|tests?|\w+Tests)/|(?:^|/)test_\w+\.py$')
# 工作流和构建脚本靠内容判断有没有放宽，这里只管判断对错的脚本本身
GATES = re.compile(r'^(?:tools_pub/quality/(?!test_)\w+\.py$|\.github/(?:scripts/quality_ratchets\.py|workflows/change_guard\.yml)$|'
                   r'build-logic/(?!.*/src/test/).*(?i:quality|return-value|mutation|crap|coverage)[\w.-]*\.kts?$)')
# 构建用的代码也在 src/main 下面，但不会装到用户手机上
BUILD_CODE = re.compile(r'^(?:build-logic|buildSrc)/')
# 能启动检查的文件；测试脚本里提到任务名不算，工作流放在子文件夹里 GitHub 不会读
STARTERS = re.compile(r'^\.github/(?:workflows/[^/]*\.ya?ml|actions/.*\.ya?ml|scripts/(?!test_).*\.(?:py|sh|gradle))$')
READ = re.compile(r'\.(?:kts?|java|swift|cpp|cc|c|h|xml|json|ya?ml|gradle|properties|py)$')
SUPPRESSION = re.compile(r'@(?:file:)?Suppress(?:Lint|Warnings)?\s*\(([^)]*)\)')
NOINSPECTION = re.compile(r'//\s*noinspection\s+([\w, ]+)|tools:ignore="([^"]+)"')
QUOTED = re.compile(r'"([^"]+)"')
# 盖住它们会在运行时崩溃、出错或泄露数据；别的抑制只列出来
DANGEROUS = {
    "all", "ALL", "NewApi", "InlinedApi", "MissingPermission", "WrongThread", "WrongConstant", "ResourceType", "Range",
    "UnsafeOptInUsageError", "CheckResult", "RETURN_VALUE_NOT_USED", "UNUSED_RESULT", "Recycle", "NotificationPermission",
    "CoroutineCreationDuringComposition", "FlowOperatorInvokedInComposition", "StateFlowValueCalledInComposition",
    "RememberReturnType", "UnrememberedMutableState", "ProduceStateDoesNotAssignValue", "ForegroundServiceType",
    "SpecifyForegroundServiceType", "ForegroundServicePermission", "UnspecifiedRegisterReceiverFlag",
    "UnspecifiedImmutableFlag", "MutableImplicitPendingIntent", "MissingSuperCall", "Instantiatable", "MissingClass",
    "StringFormatInvalid", "StringFormatMatches", "StringFormatCount", "TrustAllX509TrustManager", "BadHostnameVerifier",
    "CustomX509TrustManager", "GetInstance", "ExportedContentProvider", "ExportedReceiver", "ExportedService",
    "SdCardPath", "UnsafeImplicitIntentLaunch", "INVISIBLE_MEMBER", "INVISIBLE_REFERENCE",
}
TARGET = re.compile(r'\b(class|interface|object|fun|val|var|constructor|get|set)\b|[;{}]')
PYTHON_NAME = re.compile(r'^\s*(?:def|class)\s+(\w{4,})', re.MULTILINE)
EMPTY_CATCH = re.compile(r'\bcatch\s*\(([^()]*(?:\([^()]*\))?[^()]*)\)\s*\{\s*\}')
TEST_ENVIRONMENT = re.compile(
    r'isRunningInTestHarness|isRunningInUserTestHarness|isRunning(?:In)?(?:Unit|Android)?Tests?\b|'
    r'"(?:org\.junit|org\.robolectric|androidx\.test)[\w.]*"|Build\.FINGERPRINT\s*==\s*"robolectric"'
)
SAME_SUBJECT = 0.7
# 这几类修的不是应用行为，没有测试可写
FIX = re.compile(r'^\s*(?:\[[^]]*\]\s*)?fix\b(?!\((?:lint|ci|docs?|build|i18n)\))', re.IGNORECASE)
RULES = {
    "relaxed-setting": ("A quality limit was relaxed",
                        "Meet the old limit instead: split the code or add the missing test, then restore the setting."),
    "relaxed-build": ("A check can no longer fail",
                      "Fix what the check reports and remove this line."),
    "test-off": ("A test was switched off",
                 "Fix the test or the code it covers; a test that is wrong should be corrected, not skipped."),
    "test-deleted": ("A test was deleted although what it covers is still there",
                     "Restore the test. If the behaviour changed on purpose, change its expected result instead."),
    "test-weaker": ("A test checks less than before",
                    "Put the removed checks back, or replace them with checks that are at least as strict."),
    "test-empty": ("A new test checks nothing",
                   "Assert the result; a test that only runs code raises coverage without protecting anything."),
    "suppressed": ("A finding was suppressed",
                   "Fix the finding and remove the suppression."),
    "swallowed": ("An error is swallowed silently",
                  "Handle it or log it; at least write in the block why nothing has to happen."),
    "test-detection": ("Production code asks whether it runs in a test",
                       "Pass the difference in from outside; the shipped path must be the tested path."),
    "own-judge": ("Gate code and product code change together",
                  "Move the gate change to its own pull request, so that nobody adjusts the gate to fit the code."),
    "fix-without-test": ("A fix without a test",
                         "Add a test that fails without the fix."),
    "test-replaced": ("Expected results of existing tests changed",
                      "Check that the new behaviour is wanted, not just what the code happens to do now."),
}


@dataclass(frozen=True)
class Finding:
    rule: str
    path: str
    line: int
    text: str
    decide: bool = True


class Repository:
    def __init__(self, root, base, head):
        self.root, self.base, self.head = root, base, head
        self.cache = {}
        raw = self.git("diff", "--no-ext-diff", "--no-textconv", "--name-status", "-M", "-z", base, head).split("\0")
        self.changes, index = [], 0
        while index < len(raw) and raw[index]:
            status = raw[index][0]
            if status in "RC":
                old, new = raw[index + 1], raw[index + 2]
                index += 3
            else:
                old = new = raw[index + 1]
                index += 2
            self.changes.append((None if status in "AC" else old, None if status == "D" else new))
        self.load([(commit, path) for change in self.changes for commit, path in zip((base, head), change)
                   if path and READ.search(path)])
        self.trees, self.shipped = {}, {}

    def git(self, *arguments):
        return subprocess.run(["git", "-C", str(self.root), *arguments], check=True, capture_output=True,
                              text=True, encoding="utf-8", errors="replace").stdout

    def load(self, wanted):
        """Read many files with one git process."""
        wanted = [key for key in dict.fromkeys(wanted) if key not in self.cache]
        if not wanted:
            return
        # 请求按行分隔，带换行的文件名会让后面的内容全部错位
        if any("\n" in path for _, path in wanted):
            raise ValueError("a changed file has a line break in its name")
        request = "".join(f"{commit}:{path}\n" for commit, path in wanted).encode()
        output = subprocess.run(["git", "-C", str(self.root), "cat-file", "--batch"], input=request, check=True,
                                capture_output=True).stdout
        position = 0
        for key in wanted:
            end = output.index(b"\n", position)
            header = output[position:end].rsplit(b" ", 2)
            position = end + 1
            if header[-1] == b"missing" or header[-2:-1] not in ([b"blob"],):
                self.cache[key] = None
                if header[-1].isdigit():
                    position += int(header[-1]) + 1
                continue
            size = int(header[-1])
            self.cache[key] = output[position:position + size].decode("utf-8", "replace")
            position += size + 1

    def read(self, commit, path):
        self.load([(commit, path)])
        return self.cache[(commit, path)]

    def folder(self, commit, directory, wanted=re.compile(r'\.json$')):
        names = [name for name in self.git("ls-tree", "-r", "--name-only", "-z", commit, directory).split("\0")
                 if wanted.search(name)]
        self.load([(commit, name) for name in names])
        return {name: self.cache[(commit, name)] for name in names}

    def runs(self, name, places):
        """Whether one of these files of the new commit still runs this check; its definition alone does not."""
        word = re.match(r'[\w.-]+', name.rsplit(":", 1)[-1])[0]
        found = subprocess.run(["git", "-C", str(self.root), "grep", "-hwF", "-e", word, self.head, "--", *places],
                               capture_output=True, text=True, errors="replace").stdout
        return any(name in checks_run(line) and not re.search(r'\b(?:register|named)\b', line) for line in found.splitlines())

    def build_scripts(self, commit):
        names = [name for name in self.tree(commit) if name.endswith(("build.gradle.kts", "build.gradle"))]
        self.load([(commit, name) for name in names])
        return {name: self.read(commit, name) or "" for name in names}

    def moved_sources(self):
        """Return {old: new} below the source root for shipped files that this change renamed."""
        return {old.split("/src/main/", 1)[1].split("/", 1)[-1]: new.split("/src/main/", 1)[1].split("/", 1)[-1]
                for old, new in self.changes if old and new and old != new and "/src/main/" in old and "/src/main/" in new}

    def tree(self, commit=None):
        """All files of a commit, the new one by default."""
        commit = commit or self.head
        if commit not in self.trees:
            self.trees[commit] = [name for name in self.git("ls-tree", "-r", "--name-only", "-z", commit).split("\0") if name]
        return self.trees[commit]

    def sources(self, commit=None):
        """Shipped files of a commit, each with its path below the source root; the new commit by default."""
        commit = commit or self.head
        if commit not in self.shipped:
            self.shipped[commit] = {name.split("/src/main/", 1)[1].split("/", 1)[-1]: name for name in self.tree(commit) if "/src/main/" in name}
        return self.shipped[commit]

    def touched(self, suffix):
        return any(path and path.endswith("/" + suffix) for change in self.changes for path in change)

    def head_source(self, suffix):
        match = self.sources().get(suffix)
        return self.read(self.head, match) if match else None


def settings(repository):
    changed = {path for change in repository.changes for path in change if path}
    before = lambda path: repository.read(repository.base, path) if path else None
    after = lambda path: repository.read(repository.head, path) if path else None
    found = [Finding("relaxed-setting", path, 0, problem, decide) for path, problem, decide in relaxed_config(
        changed, before, after, lambda directory: repository.folder(repository.base, directory),
        lambda directory: repository.folder(repository.head, directory), repository.head_source,
        repository.moved_sources(), lambda: repository.sources(repository.base), repository.sources, repository.touched)]
    for old, new in repository.changes:
        if new and not new.startswith(QUALITY):
            found += [Finding("relaxed-build", new, line, problem, decide)
                      for line, problem, decide in relaxed_build(new, before(old), after(new))]
    if any(mutation_scope(before(old)) != mutation_scope(after(new)) for old, new in repository.changes
           if (old or new).endswith((".gradle.kts", ".gradle"))):
        found += [Finding("relaxed-build", path, 0, problem, decide) for path, problem, decide in lost_mutations(
            *((repository.build_scripts(commit), repository.tree(commit)) for commit in (repository.base, repository.head)),
            repository.moved_sources())]
    if any(path.startswith(".github/") for path in changed):
        # 工作流里去掉的检查要由别的工作流接手；构建脚本里另有任务依赖它不算，那个任务可能没人跑
        found += [Finding("relaxed-build", path, 0, problem, decide) for path, problem, decide in lost_checks(
            *({path: text or "" for path, text in repository.folder(commit, ".github", STARTERS).items()}
              for commit in (repository.base, repository.head)), repository.tree())]
    scripts = [(old, new) for old, new in repository.changes
               if ((old or new).startswith("build-logic/") or BUILD_FILES.search(old or new)) and READ.search(old or new)
               and not (old or new).startswith(".github/") and not TESTS.search(old or new)]
    ran = {name: old for old, _ in scripts if old for name in checks_run(before(old))}
    still = {name for _, new in scripts for name in checks_run(after(new))}
    return found + [Finding("relaxed-build", ran[name], 0, f"{name} no longer runs") for name in sorted(set(ran) - still)
                    if not repository.runs(name, ["*.kts", "*.gradle", ".github"])]


def tests(repository):
    old_cases, new_cases = [], []
    before_names, after_names = set(), set()
    for old, new in repository.changes:
        for commit, path, names in ((repository.base, old, before_names), (repository.head, new, after_names)):
            if not path or not (SOURCE.search(path) or path.endswith(".py")):
                continue
            text = repository.read(commit, path) or ""
            if TESTS.search(path):
                (old_cases if commit == repository.base else new_cases).extend(cases(path, text))
            else:
                names |= set(PYTHON_NAME.findall(text)) if path.endswith(".py") else declared_names(text)
    gone = before_names - after_names
    pairs, deleted, added = pair(old_cases, new_cases)
    found = []
    for case in deleted:
        subject = sorted(gone & set(words(case.body)))
        replaced = not subject and replacement(case, deleted, added)
        text = case.name + (f" (went together with {', '.join(subject[:3])})" if subject
                            else " (new tests in this file check the same things)" if replaced else "")
        found.append(Finding("test-deleted", case.path, case.line, text, decide=not subject and not replaced))
    for old, new in pairs:
        if new.off and not old.off:
            found.append(Finding("test-off", new.path, new.line, switched_off(new)))
        if new.checks < old.checks:
            subject = gone & set(words(old.body))
            found.append(Finding("test-weaker", new.path, new.line,
                                 f"{new.name}: {old.checks} checks before, {new.checks} now",
                                 decide=new.checks * 2 < old.checks and not subject))
        elif old.checked and not new.checked and not old.throws:
            found.append(Finding("test-weaker", new.path, new.line, f"{new.name} no longer waits for a result and checks nothing now",
                                 decide=not gone & set(words(old.body))))
        elif new.exact < old.exact and new.loose - old.loose >= old.exact - new.exact:
            found.append(Finding("test-weaker", new.path, new.line,
                                 f"{new.name} no longer compares with an expected value, only checks that there is one"))
        elif new.checks == old.checks and changed_expectation(old.body, new.body):
            found.append(Finding("test-replaced", new.path, new.line, new.name, decide=False))
        for sign, meaning in SIGNS.items():
            more, helpers, decide = gained(old, new, sign)
            if more:
                found.append(Finding("test-weaker", new.path, new.line,
                                     f"{new.name} {meaning}{f', in {helpers}' if helpers else ''}", decide))
        if new.sure < old.sure and new.asserts - new.sure > old.asserts - old.sure:
            found.append(Finding("test-weaker", new.path, new.line, f"{new.name} now checks only when a condition holds"))
        if old.throws and not new.throws and new.checks <= old.checks:
            found.append(Finding("test-weaker", new.path, new.line, f"{new.name} no longer expects the exception"))
    found += lost_names(repository) + now_skipped(repository, pairs, new_cases)
    for case in added:
        if case.off and case.off not in ("ManualInstrumentedTest", "skipIf", "skipUnless"):
            found.append(Finding("test-off", case.path, case.line, switched_off(case)))
        elif not case.checked:
            found.append(Finding("test-empty", case.path, case.line, case.name))
        elif case.total("always_true"):
            found.append(Finding("test-empty", case.path, case.line, f"{case.name} compares a value with itself"))
    return found


def switched_off(case):
    return f"@{case.off} {case.name}" if case.off.isidentifier() else f"{case.name} {case.off}"


def replacement(case, deleted, added):
    """Whether the new tests of the file check as much as all deleted ones, and about the same things."""
    ours = [other for other in added if other.path == case.path]
    checks = sum(max(1, other.checks) for other in ours) >= sum(max(1, other.checks) for other in deleted if other.path == case.path)
    subject = {word for word in words(case.body) if len(word) > 3}
    known = {word for other in ours for word in words(other.body)}
    return checks and len(subject & known) >= SAME_SUBJECT * len(subject)


def now_skipped(repository, pairs, new_cases):
    """Conditions of a test or of the helpers it calls skip that test; those of the setup skip every test of the file."""
    was = {old: shared_skips(old, repository.read(repository.base, old) or "") for old, _ in repository.changes if old and TESTS.search(old)}
    now = {new: shared_skips(new, repository.read(repository.head, new) or "") for _, new in repository.changes if new and TESTS.search(new)}
    # 没有用例的文件可能是别的测试类的父类，单独比
    files = {new for old, new in repository.changes if old in was and new in now and now[new] > was[old]
             and not any(case.path == new for case in new_cases)}
    found = []
    for old, new in pairs:
        if new.assumptions + now[new.path] <= old.assumptions + was[old.path]:
            continue
        if new.assumptions > old.assumptions:
            found.append(Finding("test-off", new.path, new.line, f"{new.name} may now skip itself (assume…)"))
        else:
            files.add(new.path)
    return found + [Finding("test-off", path, 0, "all tests of this file may now be skipped by a condition") for path in sorted(files)]


def lost_names(repository):
    """Swift tests are only compared by name."""
    before, after = {}, set()
    for old, new in repository.changes:
        if old and TESTS.search(old):
            before.update({name: old for name in named_tests(old, repository.read(repository.base, old) or "")})
        if new and TESTS.search(new):
            after |= named_tests(new, repository.read(repository.head, new) or "")
    return [Finding("test-deleted", path, 0, name) for name, path in sorted(before.items()) if name not in after]


def changed_expectation(old, new):
    pattern = re.compile(r'\bassert\w*\([^\n]*')
    before, after = Counter(pattern.findall(old)), Counter(pattern.findall(new))
    return bool(before - after)


def suppressions(path, text):
    """Return [(id, line, wide)] of suppressed findings; a wide one covers a whole class or file.

    Annotations inside comments and strings do not count.
    """
    masked = mask(text) if SOURCE.search(path) else text
    found = []
    if SOURCE.search(path):
        for match in SUPPRESSION.finditer(masked):
            target = TARGET.search(masked, match.end())
            wide = match[0].startswith("@file:") or bool(target and target[1] in ("class", "interface", "object"))
            for name in QUOTED.findall(text[match.start():match.end()]):
                found.append((name, text.count("\n", 0, match.start()) + 1, wide))
    for match in NOINSPECTION.finditer(text):
        for name in re.split(r'[,\s]+', (match[1] or match[2]).strip()):
            if name:
                found.append((name, text.count("\n", 0, match.start()) + 1, False))
    return found


def product(repository):
    before, after, where = Counter(), Counter(), {}
    found = []
    for old, new in repository.changes:
        for commit, path, counter in ((repository.base, old, before), (repository.head, new, after)):
            if not path or not PRODUCT.search(path):
                continue
            text = repository.read(commit, path) or ""
            for name, line, wide in suppressions(path, text):
                for key in [("suppressed", name), *([("suppressed", f"{name} for a whole class")] if wide and name in DANGEROUS else [])]:
                    counter[key] += 1
                    if commit == repository.head:
                        where.setdefault(key, []).append((path, line))
            if not SOURCE.search(path):
                continue
            masked = mask(text)
            for match in EMPTY_CATCH.finditer(masked):
                block = text[masked.index("{", match.start() + len("catch")):match.end()]
                if re.search(r'//|/\*', block) or re.search(r'\bignored\b|\b_\s*:', match[1]):
                    continue
                key = ("swallowed", re.sub(r'\s+', " ", match[1].split(":")[-1]).strip())
                counter[key] += 1
                if commit == repository.head:
                    where.setdefault(key, []).append((path, text.count("\n", 0, match.start()) + 1))
            for match in TEST_ENVIRONMENT.finditer(text):
                # 注释被遮成空格，提到它不算
                if masked[match.start()].isspace():
                    continue
                key = ("test-detection", match[0])
                counter[key] += 1
                if commit == repository.head:
                    where.setdefault(key, []).append((path, text.count("\n", 0, match.start()) + 1))
    for key, count in (after - before).items():
        rule, name = key
        for path, line in where[key][-count:]:
            found.append(Finding(rule, path, line, name, decide=rule != "suppressed" or name.split(" ")[0] in DANGEROUS))
    return found


def together(repository, title):
    paths = [new or old for old, new in repository.changes]
    code = [path for path in paths if PRODUCT.search(path) and not BUILD_CODE.search(path)]
    gates = [path for path in paths if GATES.search(path)]
    found = []
    if code and gates:
        found.append(Finding("own-judge", gates[0], 0, ", ".join(gates[:4]) + (" …" if len(gates) > 4 else "")))
    logic = [path for path in code if not path.endswith(".xml")]
    if logic and FIX.search(title) and not any(TESTS.search(path) for path in paths):
        found.append(Finding("fix-without-test", logic[0], 0, title.strip()[:120]))
    return found


def compare(root, base, head, title=""):
    repository = Repository(root, base, head)
    return settings(repository) + tests(repository) + product(repository) + together(repository, title)


def plain(text):
    """One line without control characters: names and settings of a change may contain anything."""
    return " ".join(re.sub(r'[\x00-\x1f\x7f-\x9f\u2028\u2029\u202a-\u202e\u2066-\u2069]+', " ", str(text)).split())[:400]


def code(text):
    # 在代码样式里，HTML、链接和 @ 都只是文字
    return "`" + plain(text).replace("`", "'") + "`"


def property_of(text):
    return message(text).replace(":", "%3A").replace(",", "%2C")


def message(text):
    return plain(text).replace("%", "%25")


def report(findings):
    lines = []
    for decide, heading in ((True, "Needs the maintainer"), (False, "Worth a look")):
        chosen = [finding for finding in findings if finding.decide is decide]
        if not chosen:
            continue
        lines += [f"## {heading}", ""]
        for rule in dict.fromkeys(finding.rule for finding in chosen):
            title, way_out = RULES[rule]
            entries = [finding for finding in chosen if finding.rule == rule]
            lines += [f"**{title}** ({len(entries)}). {way_out}", ""]
            for finding in entries[:15]:
                lines.append(f"- {code(finding.path + (f':{finding.line}' if finding.line else ''))} {code(finding.text)}")
            if len(entries) > 15:
                lines.append(f"- … and {len(entries) - 15} more")
            lines.append("")
    return "\n".join(lines)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument("--base", default="origin/master", help="branch or commit the change goes into")
    parser.add_argument("--merge-base", help="commit to compare with, when the history between both sides is missing")
    parser.add_argument("--head", default="HEAD")
    parser.add_argument("--title", default=os.environ.get("PR_TITLE", ""), help="pull request title")
    arguments = parser.parse_args(argv)
    try:
        base = arguments.merge_base or subprocess.run(
            ["git", "-C", str(arguments.root), "merge-base", arguments.base, arguments.head],
            check=True, capture_output=True, text=True).stdout.strip()
        findings = compare(arguments.root, base, arguments.head, arguments.title)
    except (subprocess.CalledProcessError, ValueError, RecursionError) as error:
        print(f"::error title=Change guard::the comparison failed: {message(getattr(error, 'stderr', '') or error)}")
        return 2
    text = report(findings) or "No check was relaxed, switched off or hidden."
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with Path(summary).open("a", encoding="utf-8") as output:
            output.write(f"{text}\n\nCompared `{base[:12]}` with `{arguments.head[:12]}`.\n")
    decisions = [finding for finding in findings if finding.decide]
    if not os.environ.get("GITHUB_ACTIONS"):
        print(text)
        return 1 if decisions else 0
    # 报告里有 PR 带来的文字，打印期间让 Actions 不认任何命令；口令每次随机，PR 猜不到
    token = secrets.token_hex(16)
    print(f"::stop-commands::{token}\n{text}\n::{token}::")
    for finding in decisions[:20]:
        line = f",line={finding.line}" if finding.line else ""
        print(f"::error file={property_of(finding.path)}{line},title={property_of(RULES[finding.rule][0])}::{message(finding.text)}")
    return 1 if decisions else 0


if __name__ == "__main__":
    sys.exit(main())
