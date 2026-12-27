"""Work out which modules and unit tests a change touches. Used by quick_check.py and behavior_evidence.py."""

from pathlib import Path
import re
import subprocess

from function_length import SCOPE, find_body, IDENTIFIER, mask, match_braces
from guard_tests import TEST


TEST_SOURCE = re.compile(r'(?:^|/)src/(?:test|testFixtures)/')
UNIT_TEST = re.compile(r'(?:^|/)src/test/.*\.(?:kt|java)$')
SHIPPED = re.compile(r'(?:^|/)src/main/')
# 单元测试跑的是 debug 构建，只有它才有的代码也会编译进去
COMPILED = re.compile(r'(?:^|/)src/(?:main|debug)/')
PACKAGE = re.compile(r'^\s*package\s+([\w.`]+)', re.MULTILINE)
TOP_LEVEL = re.compile(
    r'^(?:(?:public|internal|private|open|final|abstract|sealed|data|enum|value|inline|suspend|operator|infix|const|'
    r'annotation|fun)\s+)*(?:class|interface|object|typealias|fun|val|var)\s+(?:<[^>]*>\s*)?(?:[\w<>?, *]+\.)?(\w+)',
    re.MULTILINE,
)
# 名字太常见时会牵出一大片测试，这类交给完整的测试任务
COMMON_NAME = 25


def git(root, *arguments):
    return subprocess.run(["git", "-C", str(root), *arguments], check=True, capture_output=True, text=True,
                          encoding="utf-8", errors="replace").stdout


def merge_base(root, base, head):
    return git(root, "merge-base", base, head).strip()


def changed_files(root, base, head=None):
    """Return [(old path or None, new path or None)]; without head the working tree is compared."""
    raw = git(root, "diff", "--name-status", "-M", "-z", base, *([head] if head else [])).split("\0")
    changes, index = [], 0
    while index < len(raw) and raw[index]:
        status = raw[index][0]
        if status in "RC":
            changes.append((None if status == "C" else raw[index + 1], raw[index + 2]))
            index += 3
        else:
            path = raw[index + 1]
            changes.append((None if status == "A" else path, None if status == "D" else path))
            index += 2
    if head is None:
        for path in git(root, "ls-files", "--others", "--exclude-standard", "-z").split("\0"):
            if path:
                changes.append((None, path))
    return changes


def modules(root):
    registry = (root / "gradle/owned-modules.txt").read_text(encoding="utf-8")
    found = {":app": "app"}
    found.update({line.strip(): "modules" + line.strip().replace(":", "/")
                  for line in registry.splitlines() if line.strip()})
    return found


def module_of(path, known):
    return next((module for module, directory in known.items() if path.startswith(directory + "/src/")), None)


def test_scopes(text):
    """Return [(full class name, first line, last line)] of the classes in a source file that declare test methods."""
    if not TEST.search(text):
        return []
    masked = mask(text)
    pairs = match_braces(masked)
    package = PACKAGE.search(masked)
    prefix = package[1].replace("`", "") + "." if package else ""
    tests = [match.start() for match in TEST.finditer(masked)]
    found, covered = [], -1
    for match in SCOPE.finditer(masked):
        name = IDENTIFIER.match(masked, match.end())
        if match.start() < covered or not name or masked[masked.rfind("\n", 0, match.start()) + 1:match.start()].find("abstract") >= 0:
            continue
        kind, body = find_body(masked, name.end(), expression=False)
        if kind != "block" or body not in pairs:
            continue
        covered = pairs[body]
        if any(body < position < covered for position in tests):
            found.append((prefix + name[1], masked.count("\n", 0, match.start()) + 1, masked.count("\n", 0, covered) + 1))
    return found


def test_classes(text):
    return [name for name, _, _ in test_scopes(text)]


def declared(path, text):
    return {name for name in TOP_LEVEL.findall(mask(text)) if len(name) > 4} | {Path(path).stem}


def users_of_helpers(sources, helpers, resources):
    """Return the tests that need a changed test helper or test file, also through other helpers."""
    chosen, seen = set(), set(helpers)
    words = {path: set(re.findall(r'\w+', text)) for path, text in sources.items()}
    waiting = [(name, None) for path in helpers for name in declared(path, sources.get(path, ""))]
    waiting += [(None, Path(path).name) for path in resources]
    while waiting:
        name, file = waiting.pop()
        for path, text in sources.items():
            if path in seen or not (name in words[path] if name else file in text):
                continue
            seen.add(path)
            if TEST.search(text):
                chosen.add(path)
            else:
                waiting += [(other, None) for other in declared(path, text)]
    return chosen


def users_in_module(root, module, known, changed):
    """Return {path: text} of the test files of a module that use these changed helpers, test fixtures or test files.

    Everything is read from the checkout, which may hold another version of the changed files than HEAD.
    """
    def script_uses(other):
        script = root / known[module] / "build.gradle.kts"
        return script.is_file() and f'testFixtures(project("{other}"))' in script.read_text(encoding="utf-8")

    visible = [known[module] + "/src/test", *(directory + "/src/testFixtures" for other, directory in known.items()
                                              if other == module or script_uses(other))]
    ours = {path for path in changed if path.startswith(tuple(directory + "/" for directory in visible)) and (root / path).is_file()}
    if not ours:
        return {}
    sources = {path.relative_to(root).as_posix(): path.read_text(encoding="utf-8")
               for directory in visible for path in (root / directory).rglob("*") if path.suffix in (".kt", ".java")}
    helpers = {path for path in ours if path in sources and not TEST.search(sources[path])}
    return {path: sources[path] for path in users_of_helpers(sources, helpers, ours - set(sources))}


def related_tests(root, changes, module, directory):
    """Return the unit test classes of one module that are part of the change or mention what it touches."""
    names, chosen, helpers, resources = set(), set(), set(), set()
    for old, new in changes:
        path = new or old
        if new and UNIT_TEST.search(new) and new.startswith(directory + "/"):
            chosen.add(new)
        elif path.startswith(directory + "/src/test/"):
            resources.add(path)
        elif (COMPILED.search(path) or "/src/testFixtures/" in path) and path.endswith((".kt", ".java")) and new and (root / new).is_file():
            names |= declared(new, (root / new).read_text(encoding="utf-8"))
    sources = {path.relative_to(root).as_posix(): path.read_text(encoding="utf-8")
               for path in (root / directory / "src/test").rglob("*") if path.suffix in (".kt", ".java")}
    if names:
        word = re.compile(r'\w+')
        mentions = {}
        for path, text in sources.items():
            for name in names & set(word.findall(text)):
                mentions.setdefault(name, set()).add(path)
        for paths in mentions.values():
            if len(paths) <= COMMON_NAME:
                chosen |= paths
    helpers = {path for path in chosen if not TEST.search(sources.get(path, ""))}
    chosen |= users_of_helpers(sources, helpers, resources)
    classes = []
    for path in sorted(chosen):
        classes += test_classes(sources.get(path) or (root / path).read_text(encoding="utf-8"))
    return classes
