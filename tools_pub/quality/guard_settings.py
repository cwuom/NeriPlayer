"""Find quality settings that a change relaxed. Used by change_guard.py."""

from collections import Counter
from fnmatch import fnmatchcase
from itertools import takewhile
import json
import re


QUALITY = "config/quality/"
# 这些数字变大就是放宽；没有登记过的条目按 0 算，新加一条也是放宽
BUDGETS = ("domain-dependency-budget.json", "test-reflection-budget.json", "god-objects.json")
BUILD_FILES = re.compile(r'(?:\.gradle(?:\.kts)?|gradle\.properties|\.ya?ml|build-logic/.*\.kt|lint[\w-]*\.xml)$')
RELAXING = (
    (re.compile(r'continue-on-error:\s*true'), "lets a failing step pass"),
    (re.compile(r'\|\|\s*true\b'), "hides a failing command"),
    (re.compile(r'^\s*if:\s*(?:\$\{\{\s*)?false'), "switches a job or step off"),
    (re.compile(r'\b(?:isI|i)gnore(?:Failures|ExitValue)\s*(?:=|\.set\()\s*true'), "lets a failing check pass"),
    (re.compile(r'--report-only\b'), "only reports instead of failing"),
    (re.compile(r'\b(?:enabled\s*=\s*false|onlyIf\s*\{\s*false)'), "switches a task off"),
    (re.compile(r'\b(?:abortOnError|checkReleaseBuilds|checkTestSources|warningsAsErrors|allWarningsAsErrors|failOnPassedAfterRetry)'
                r'\s*(?:=|\.set\()\s*false'), "stops a check from failing the build"),
    (re.compile(r'\bignoreTestSources\s*=\s*true|\bdisable\s*\+=|\bbaseline\s*=\s*file'), "switches lint findings off"),
    (re.compile(r'\bexclude(?:TestsMatching)?\s*\(?\s*["\'][^"\']*Test'), "leaves tests out"),
    (re.compile(r'\bnot(?:Class|Annotation|Package)=|\bExcludedClass\d*='), "leaves emulator tests out"),
    (re.compile(r'<issue\b[^>]*severity="(?:ignore|informational)"'), "switches lint findings off"),
)
STEP = re.compile(r'^\s*-?\s*name:\s*(.+?)\s*$', re.MULTILINE)
NUMBER = re.compile(r'\b(minimumDetected|maxRetries|maxFailures|INSTRUMENTATION_FLAKY_RETRY_LIMIT)\b\D{0,8}(\d+)')
HIGHER_IS_STRICTER = {"minimumDetected"}


# 删掉一项检查和放宽它一样；只看任务和脚本的名字，换行、换文件都不算删除。
# 任务带着模块路径：少查一个模块也是少查
CHECK_NAME = re.compile(
    r'(?:(?::[\w-]+)+:)?\b(?:verify[A-Z]\w+|crapReport|\w*[tT]est\w*UnitTest|testSyncIntegration|lint(?:Debug|VitalRelease)|connected\w*AndroidTest|'
    r'mutationTest|unittest discover(?: -[sp] \S+)*|(?:usb-profile|dsp-sanitizer)[ =]\w[\w-]*|(?:[a-z]+_)*(?:check|gates|boundaries|budget|score|objects|ratchets|length|tests)\.py\b)')


LEFT_OUT = re.compile(r'(?<![\w-])-x\s+\S+')
# 注释、名字、说明、触发路径、打印的文字和“文件在不在”里提到一项检查，都不等于运行它
MENTIONS = re.compile(r'^\s*(?:#|//|\*|(?:-\s*)?(?:name|description):|-\s*["\']?[^\s"\']+\.py["\']?\s*$)')
PRINTED = re.compile(r'\b(?:echo|printf)\b(?:"[^"]*"|\'[^\']*\'|[^&|;"\'])*|\s-f\s+\S+')
MATRIX_MODULE = re.compile(r'\$\{\{\s*matrix\.module\s*\}\}')
ON_PULL_REQUEST = re.compile(r'^(?:[ \t]+(?:-[ \t]*)?|on:.*\b)pull_request\b', re.MULTILINE)


def checks_run(text):
    """Return the checks that a build script or workflow runs, with their module if one is given."""
    modules = re.findall(r'\bmodule:\s*["\']?(:[\w:-]+)', text or "")
    found = set()
    for line in (text or "").splitlines():
        if MENTIONS.match(line):
            continue
        # 命令写成带引号的列表时也认得出
        line = " ".join(re.sub(r'["\',()]', " ", PRINTED.sub("", line)).split())
        variants = [MATRIX_MODULE.sub(module, line) for module in modules] if MATRIX_MODULE.search(line) and modules else [line]
        for variant in variants:
            found.update(CHECK_NAME.findall(LEFT_OUT.sub("", variant)))
    return found


def started(files):
    """Return {check: path} for workflows that pull requests start, for all other workflows, and for scripts.

    files holds the text of everything below .github. A script only shows that a check may still run.
    """
    workflows = {path: text for path, text in files.items() if path.startswith((".github/workflows/", ".github/actions/"))}
    direct = "\n".join(text for text in workflows.values() if ON_PULL_REQUEST.search(text))
    found = {}, {}, {}
    for path, text in sorted(files.items()):
        if path in workflows:
            # 可复用的工作流和 action 由引用它的工作流启动
            used = ON_PULL_REQUEST.search(text) or "./" + re.sub(r'/action\.ya?ml$', "", path) in direct
            kind = 0 if used else 1
        else:
            kind = 2
        for name in checks_run(text):
            found[kind].setdefault(name, path)
    return found


def lost_checks(before, after):
    """Return [(path, problem, decide)] for checks that the files below .github no longer start."""
    was, now = started(before), started(after)

    def held(name, where):
        # 不带模块的任务名会在所有模块里跑
        return where.get(name) or where.get(name.rsplit(":", 1)[-1])

    found = []
    for name, path in sorted({**was[2], **was[1], **was[0]}.items()):
        if held(name, now[0]) or name not in was[0] and held(name, now[1]) or name not in {**was[0], **was[1]} and held(name, now[2]):
            continue
        if held(name, now[1]):
            found.append((path, f"{name} no longer runs for pull requests, only in {held(name, now[1])}", True))
        elif held(name, now[2]) and not held(name, was[2]):
            found.append((path, f"{name} is now only started by {held(name, now[2])}, if at all", False))
        else:
            found.append((path, f"{name} no longer runs", True))
    return found


# 这些行决定检查怎么跑、什么时候算失败
GATE_LINE = re.compile(r'minimumDetected|(?:commandLine|dependsOn|finalizedBy)\(.*(?:verify|crap|mutation)|'
                       r'\b(?:verify|crap|mutation)\w*\b.*\b(?:commandLine|dependsOn|finalizedBy|args|threshold|floor)\b', re.IGNORECASE)


def rewired(before, after):
    """Return lines of a build script that decide how a check runs and that lost a part; additions are fine."""
    def lines(text):
        return [re.sub(r' //.*', "", " ".join(line.split())) for line in (text or "").splitlines()
                if GATE_LINE.search(line) and not line.strip().startswith(("//", "*"))]

    def words(line):
        # 数值变大变小由 loosened 判断，这里只看写法有没有变
        return re.findall(r'\w+', NUMBER.sub(r'\1 NUMBER', line))

    now = [words(line) for line in lines(after)]
    return [line for line in dict.fromkeys(lines(before))
            if (words(line) not in now if NUMBER.search(line) else not any(set(words(line)) <= set(other) for other in now))]


def loosened(before, after):
    """Return the thresholds of a build script or workflow that moved in the lenient direction."""
    def values(text):
        found = {}
        for key, value in NUMBER.findall(text or ""):
            found.setdefault(key, []).append(int(value))
        return found

    old, new = values(before), values(after)
    problems = []
    for key in sorted(set(old) & set(new)):
        was, now = sorted(old[key]), sorted(new[key])
        if len(was) != len(now):
            weakest = min if key in HIGHER_IS_STRICTER else max
            was, now = [weakest(was)], [weakest(now)]
        problems += [f"{key} went from {first} to {second}" for first, second in zip(was, now)
                     if (second < first if key in HIGHER_IS_STRICTER else second > first)]
    return problems


def numbers(value, path=()):
    """Flatten nested JSON objects into {(key, ...): number}."""
    if isinstance(value, bool):
        return {}
    if isinstance(value, (int, float)):
        return {path: value}
    if isinstance(value, dict):
        merged = {}
        for key, item in value.items():
            merged.update(numbers(item, path + (key,)))
        return merged
    return {}


def raised(before, after, label):
    old, new = numbers(before), numbers(after)
    return [f"{label}: {' / '.join(key)} went from {old.get(key, 0)} to {value}"
            for key, value in sorted(new.items()) if value > old.get(key, 0)]


def relaxed_function_length(before, after):
    problems = raised(before.get("limits", {}), after.get("limits", {}), "function length limit")
    # function_length.py 把空列表也当成“全部函数”
    known = {(rule.get("path"), name) for rule in before.get("exempt", []) for name in rule.get("functions") or ["*"]}
    for rule in after.get("exempt", []):
        for name in rule.get("functions") or ["*"]:
            if not {(rule.get("path"), name), (rule.get("path"), "*")} & known:
                problems.append(f"new exemption from the function length limit: {rule.get('path')} {name}")
    return problems


def relaxed_baseline(before, after):
    """Baselines of all modules together, so that moving a long function to another file is not a new entry."""
    def entries(parts):
        merged = {}
        for part in parts:
            for path, functions in part.items():
                for name, lines in functions.items():
                    merged[(path, name)] = lines
        return merged

    old, new = entries(before), entries(after)
    gone = {}
    for (path, name), lines in old.items():
        if (path, name) not in new:
            gone.setdefault(name.split("(")[0].rsplit(".", 1)[-1], []).append(lines)
    problems = []
    for (path, name), lines in sorted(new.items()):
        allowed = old.get((path, name))
        if allowed is None:
            moved = gone.get(name.split("(")[0].rsplit(".", 1)[-1], [])
            allowed = max(moved, default=0)
        if lines > allowed:
            problems.append(f"function length baseline: {path} {name} went from {allowed} to {lines} lines")
    return problems


def relaxed_maintainability(before, after):
    problems = []
    if after.get("floor", 0) < before.get("floor", 0):
        problems.append(f"maintainability floor went from {before['floor']} to {after.get('floor')}")
    for key in ("tolerance", "fileLineLimit"):
        if after.get(key, 0) > before.get(key, 0):
            problems.append(f"maintainability {key} went from {before.get(key)} to {after.get(key)}")
    for key in ("weights", "reference"):
        if after.get(key) != before.get(key):
            problems.append(f"maintainability {key} changed, so scores can no longer be compared")
    return problems


def matches(path, pattern):
    """The rule of crap_report.py: "*" stays in one directory, "**/" covers any number of them."""
    expression = re.escape(pattern).replace(r'\*\*/', "(?:.*/)?").replace(r'\*\*', ".*").replace(r'\*', "[^/]*")
    return re.fullmatch(expression, path) is not None


FUNCTION = re.compile(r'\bfun\s+(?:<[^>]*>\s*)?(?:[\w<>?, *.]+\.)?(\w+)\s*\(')


def missing_scope(before, after, source_of, moved_to, sources):
    """Return CRAP scope entries that disappeared although their source is still there.

    source_of returns the text of a source below any source root at the new commit, or None; moved_to returns the new
    path of a source that this change renamed; sources lists all of them below their source roots.
    """
    problems = []
    kept = {pattern for part in after for pattern in part.get("source_patterns", [])}
    listed = {}
    for part in after:
        for scope in part.get("method_scopes", []):
            listed.setdefault(scope["source"], set()).update(method.split("$")[0] for method in scope.get("methods", []))

    def whole(path):
        return any(matches(path, pattern) for pattern in kept)

    def covered(path):
        # 只列了几个方法的文件，别的方法就没人检查了
        return whole(path) or path in listed and set(FUNCTION.findall(source_of(path) or "")) <= listed[path]

    for pattern in sorted({pattern for part in before for pattern in part.get("source_patterns", [])} - kept):
        moved = moved_to(pattern)
        if moved and not covered(moved):
            problems.append(f"no longer checked for CRAP: {pattern}, now {moved}")
        elif "*" in pattern:
            dropped = [path for path in sources() if matches(path, pattern) and not covered(path)]
            if dropped:
                problems.append(f"no longer checked for CRAP: {pattern}, for example {dropped[0]}")
        elif source_of(pattern) is not None and not covered(pattern):
            problems.append(f"no longer checked for CRAP: {pattern}")

    def methods(parts):
        return {(scope["source"], method.split("$")[0]) for part in parts
                for scope in part.get("method_scopes", []) for method in scope.get("methods", [])}

    for source, method in sorted(methods(before) - methods(after)):
        text = None if whole(source) else source_of(source)
        if text is not None and (method in ("invokeSuspend", "invoke", "<init>") or re.search(rf'\b{re.escape(method)}\b', text)):
            problems.append(f"no longer checked for CRAP: {source} {method}")
    return problems


def relaxed_domains(before, after):
    old = {rule["name"]: rule for part in before for rule in part}
    new = {rule["name"]: rule for part in after for rule in part}
    problems = [f"dependency rules removed for {name}" for name in sorted(set(old) - set(new))]
    for name in sorted(set(old) & set(new)):
        for key in ("excluded_packages", "excluded_classes"):
            for added in sorted(set(new[name].get(key, [])) - set(old[name].get(key, []))):
                problems.append(f"dependency rules of {name} no longer cover {added}")
        for key in sorted(key for key in new[name] if key.startswith("allowed")):
            known = set(old[name].get(key, []))
            for added in sorted(set(new[name][key]) - known):
                # 新放行自己的一个包是正常拆分；放行整个第三方库，或者把原来的一个类换成一整包，才是放宽
                if "*" in added and (not added.startswith("moe.ouom.neriplayer.") or any(fnmatchcase(one, added) for one in known)):
                    problems.append(f"dependency rules of {name} now allow everything in {added}")
    return problems


def relaxed_config(changed, before, after, all_before, all_after, source_of, moved_to, sources):
    """Return [(path, problem)] for config/quality.

    before(path) and after(path) return the text of one file or None; all_before and all_after return
    {path: text} of every JSON file below a directory.
    """
    names = {path[len(QUALITY):] for path in changed if path.startswith(QUALITY) and path.endswith(".json")}
    found = []

    def parsed(text):
        return json.loads(text) if text else {}

    def both(name):
        return parsed(before(QUALITY + name)), parsed(after(QUALITY + name))

    def parts(directory):
        return [[json.loads(text) for _, text in sorted(side(QUALITY + directory).items())]
                for side in (all_before, all_after)]

    for name in sorted(names):
        # 刚加进来的登记表没有旧值可比，它本身就是新的限制
        if before(QUALITY + name) is None:
            continue
        if name in BUDGETS:
            old, new = both(name)
            if name == "god-objects.json":
                new = {key: value for key, value in new.items() if key in old}
            found += [(QUALITY + name, problem) for problem in raised(old, new, name.removesuffix(".json"))]
            if name == "god-objects.json":
                found += [(QUALITY + name, f"{key} is no longer limited") for key in sorted(set(old) - set(new))
                          if after(old[key].get("path", "")) is not None]
        elif name == "function-length.json":
            found += [(QUALITY + name, problem) for problem in relaxed_function_length(*both(name))]
        elif name == "maintainability.json":
            found += [(QUALITY + name, problem) for problem in relaxed_maintainability(*both(name))]
    for directory, compare in (("function-length-baseline", relaxed_baseline), ("domain-dependencies", relaxed_domains),
                               ("crap-scope", lambda old, new: missing_scope(old, new, source_of, moved_to, sources))):
        if any(name.startswith(directory + "/") for name in names):
            old, new = parts(directory)
            if not old:
                continue
            found += [(f"{QUALITY}{directory}/", problem) for problem in compare(old, new)]
    return found


def steps(text):
    """Return [(name, body)] of the named steps and jobs of a workflow; a body ends where the indentation does."""
    found, lines = [], text.splitlines()
    for index, line in enumerate(lines):
        named = STEP.match(line)
        if named:
            indent = len(line) - len(line.lstrip())
            body = takewhile(lambda later: not later.strip() or len(later) - len(later.lstrip()) > indent or not line.lstrip().startswith("-")
                             and len(later) - len(later.lstrip()) == indent, lines[index + 1:])
            found.append((named[1], "\n".join(body)))
    return found


def placed(text):
    """Return [(line number, step it belongs to, line with single spaces)]."""
    found, step = [], ""
    for number, line in enumerate((text or "").splitlines(), 1):
        named = STEP.match(line)
        step = named[1] if named else step
        found.append((number, step, " ".join(line.split())))
    return found


def relaxed_build(path, before, after):
    """Return [(line, problem, decide)] for new lines of a build script or workflow that keep a check from failing.

    A step that is new as a whole cannot weaken an existing check, so its findings are only listed.
    """
    if not BUILD_FILES.search(path):
        return []
    # 按步骤比较：前面多出一个同样写法的新步骤，不能让后面原有的一行变成“新增”
    known = Counter((step, text) for _, step, text in placed(before))
    old_steps = set(STEP.findall(before or ""))
    # 给步骤改个名字不能让它变成“新步骤”：里面跑着检查就按原有步骤算
    checking = {step for step, body in steps(after or "") if checks_run(body)}
    was = Counter(LEFT_OUT.findall(before or ""))
    # 按总数算：换行、拆命令不会多出一个被跳过的任务
    left_out = Counter(LEFT_OUT.findall(after or "")) - was
    found = []
    for number, step, text in placed(after):
        if known[(step, text)] > 0:
            known[(step, text)] -= 1
            continue
        if text.startswith(("#", "//")):
            continue
        decide = not step or step in old_steps or step in checking
        for task in LEFT_OUT.findall(text):
            if left_out[task] > 0:
                left_out[task] -= 1
                found.append((number, f"leaves out a Gradle task: {text[:160]}", decide))
        meaning = next((meaning for pattern, meaning in RELAXING if pattern.search(text)), None)
        if meaning:
            found.append((number, f"{meaning}: {text[:160]}", decide))
    if path.endswith((".kts", ".gradle")) and before and after:
        found += [(0, f"changed how a check runs: {line[:160]}", True) for line in rewired(before, after)]
    return found + [(0, problem, True) for problem in loosened(before, after)]
