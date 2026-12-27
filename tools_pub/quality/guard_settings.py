"""Find quality settings that a change relaxed. Used by change_guard.py."""

from collections import Counter
from fnmatch import fnmatchcase
from itertools import takewhile
import json
import re

from function_length import mask, match_braces
from guard_workflows import LEFT_OUT, checks_run, excludes_pull_requests, matches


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
    (re.compile(r'mutationClasses\s*='), "mutates only some classes and no longer applies the floor"),
    (re.compile(r'--excluded(?:Classes|Methods)\b'), "leaves code out of mutation testing"),
    (re.compile(r'<issue\b[^>]*severity="(?:ignore|informational)"'), "switches lint findings off"),
)
CONDITION = re.compile(r'^(\s*(?:- )?)if:\s*(.*)')
# 没写 name 的任务用它的键区分
STEP = re.compile(r'^(?:\s*-?\s*name:\s*|  (?=[\w-]+:\s*$))(.+?):?\s*$', re.MULTILINE)
NUMBER = re.compile(r'\b(minimumDetected|maxRetries|maxFailures|INSTRUMENTATION_FLAKY_RETRY_LIMIT)\b\D{0,8}(\d+)')
HIGHER_IS_STRICTER = {"minimumDetected"}


TARGET_CLASSES = re.compile(r'\btargetClasses\s*(?:\.\s*(set|add|addAll)\s*\(|\+?=)')
# 这些行决定检查怎么跑、什么时候算失败
GATE_LINE = re.compile(r'minimumDetected|(?:commandLine|dependsOn|finalizedBy)\(.*(?:verify|crap|mutation)|'
                       r'\b(?:verify|crap|mutation)\w*\b.*\b(?:commandLine|dependsOn|finalizedBy|args|threshold|floor)\b', re.IGNORECASE)


def statements(text):
    """Return a Gradle script without comments and with every statement on the line where it starts.

    Wrapping a statement or adding a trailing comma changes nothing here. Code in braces keeps its own lines.
    """
    masked = mask(text)
    # mask 把注释变成空格、把字符串内容变成下划线；这里只去掉注释
    plain = "".join(" " if shown == " " else character for character, shown in zip(text, masked))
    found, brackets, start = [], [], None
    for number, (line, shown) in enumerate(zip(plain.split("\n"), masked.split("\n"))):
        line = line.strip()
        joined = start is not None and (brackets and brackets[-1] != "{" or found[start].endswith("=") or line.startswith((".", "?.")))
        found.append("" if joined else line)
        if joined:
            found[start] += " " + line
        elif line:
            start = number
        for bracket in re.findall(r'[(){}\[\]]', shown):
            if bracket in "({[":
                brackets.append(bracket)
            elif brackets:
                brackets.pop()
    return "\n".join(re.sub(r',(?=[)\]])', "", re.sub(r'(?<=[(\[]) | (?=[)\].]|\?\.)', "", " ".join(line.split()))) for line in found)


def rewired(before, after):
    """Return statements of a build script that decide how a check runs and that lost a part; additions are fine."""
    def lines(text):
        return [line for line in text.splitlines() if GATE_LINE.search(line)]

    def words(line):
        # 数值变大变小由 loosened 判断，这里只看写法有没有变
        return re.findall(r'\w+', NUMBER.sub(r'\1 NUMBER', line))

    now, found = [words(line) for line in lines(after)], []
    for line in dict.fromkeys(lines(before)):
        lost = min((set(words(line)) - set(other) for other in now), key=len, default=set())
        if words(line) not in now if NUMBER.search(line) else lost or not now:
            # 长命令会被截断，单独写出少了什么
            found.append(f"{line[:160]}{f' (without {chr(44).join(sorted(lost)[:4])} now)' if 0 < len(lost) <= 4 else ''}")
    return found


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


def expression_end(masked, start, inside):
    """Return where a value ends: at the bracket that closes it, or outside of brackets with its line."""
    depth = 0
    for match in re.compile(r'[()\n]').finditer(masked, start):
        depth += {"(": 1, ")": -1}.get(match[0], 0)
        if depth < 0 or match[0] == "\n" and depth == 0 and not inside:
            return match.start()
    return len(masked)


def mutation_scope(text):
    """Return the class patterns that a build script lists for mutation testing; comments do not count."""
    masked, found = mask(text or ""), []
    for match in TARGET_CLASSES.finditer(masked):
        end = expression_end(masked, match.end(), inside=match[0].endswith("("))
        # 再写一次 set 会盖掉前面的，add 才是补充
        found = found if match[1] and match[1].startswith("add") else []
        found += [pattern.strip() for quoted in re.finditer(r'"[^"\n]*"', masked[match.end():end])
                  for pattern in text[match.end() + quoted.start() + 1:match.end() + quoted.end() - 1].split(",")]
    return found


def mutated(builds, sources):
    """Return {(source below its source root, end of a class name): build script} of everything that mutation testing covers."""
    found = {}
    for path, text in builds.items():
        patterns, root = mutation_scope(text), path.rpartition("/")[0] + "/src/main/"
        for source in sources if patterns else ():
            if source.startswith(root) and source.endswith((".kt", ".java")):
                name = source[len(root):].split("/", 1)[-1]
                dotted = name.rpartition(".")[0].replace("/", ".")
                # 文件里的类、内部类和顶层函数所在的类
                found.update({(name, end): path for end in ("", "$1", "Kt") if any(fnmatchcase(dotted + end, one) for one in patterns)})
    return found


def lost_mutations(before, after, moved):
    """Return [(path, problem, decide)] for shipped code that mutation testing covered and no longer does.

    Both sides are ({build script: text}, [every file]); moved maps the old to the new place below the source root.
    """
    (old_builds, old_files), (new_builds, new_files) = before, after
    was, now = mutated(old_builds, old_files), mutated(new_builds, new_files)
    there = {name.split("/src/main/", 1)[1].split("/", 1)[-1] for name in new_files if "/src/main/" in name}
    lost = {}
    for (name, end), path in sorted(was.items()):
        place = moved.get(name, name)
        if place in there and (place, end) not in now:
            lost.setdefault(path, {})[place] = None
    found = [(path, f"mutation testing no longer covers {', '.join(list(places)[:3])}"
                    f"{f' and {len(places) - 3} more' if len(places) > 3 else ''}", True) for path, places in lost.items()]
    # 文件名对不上的类看不出还在不在，只列出来
    names = [name.rpartition(".")[0].replace("/", ".") + end for name, end in was]
    for path, text in sorted(old_builds.items()):
        kept = mutation_scope(new_builds.get(path))
        found += [(path, f"mutation testing no longer lists {pattern}", False) for pattern in mutation_scope(text)
                  if not any(fnmatchcase(pattern, one) for one in kept) and not any(fnmatchcase(name, pattern) for name in names)]
    return found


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
    dimensions = after.get("dimensions", {})
    for name, old in before.get("dimensions", {}).items():
        new = dimensions.get(name, {})
        if new.get("floor", 0) < old["floor"]:
            problems.append(f"maintainability {name} floor went from {old['floor']} to {new.get('floor')}")
        if new.get("weight") != old["weight"]:
            problems.append(f"maintainability {name} weight went from {old['weight']} to {new.get('weight')}")
    if after.get("tolerance", 0) > before.get("tolerance", 0):
        problems.append(f"maintainability tolerance went from {before.get('tolerance')} to {after.get('tolerance')}")
    if set(dimensions) - set(before.get("dimensions", {})):
        problems.append("maintainability dimensions were added, so the total can no longer be compared")
    for key in ("limits", "reference"):
        if after.get(key) != before.get(key):
            problems.append(f"maintainability {key} changed, so scores can no longer be compared")
    return problems


PROPERTY = re.compile(r'\bva[lr]\s+(?:<[^>]*>\s*)?(?:[\w<>?, *.]+\.)?(\w+)')
ACCESSOR = re.compile(r'\b(get|set)\s*\([^()]*\)\s*(?::\s*[\w<>?., ]+?\s*)?[={]')
FUNCTION = re.compile(r'\bfun\s+(?:<[^>]*>\s*)?(?:[\w<>?, *.]+\.)?(\w+)\s*\(')
# 编译器起的名字，源码里找不到
GENERATED = {"", "lambda", "default", "invoke", "invokeSuspend", "emit", "<init>", "<clinit>", "Companion", "WhenMappings"}


def visible_methods(text):
    """Return {(place, JVM name)} of the functions and written accessors of a Kotlin source, place being their class body."""
    masked = mask(text)
    pairs = sorted(match_braces(masked).items())

    def place(offset):
        return max((first for first, last in pairs if first < offset < last), default=-1)

    found = {(place(match.start()), match[1]) for match in FUNCTION.finditer(masked)}
    for match in ACCESSOR.finditer(masked):
        owner = next(reversed(list(PROPERTY.finditer(masked, 0, match.start()))), None)
        if owner:
            name = owner[1]
            already = re.match(r'is[^a-z]', name)
            found.add((place(match.start()), (name if match[1] == "get" else "set" + name[2:]) if already
                       else match[1] + name[0].upper() + name[1:]))
    return found


def in_source(name, text):
    """Whether a source still has this name; the JVM name of an accessor starts with get or set."""
    of_property = re.match(r'[gs]et([A-Z])(\w*)$', name)
    names = [name, of_property[1].lower() + of_property[2], "is" + of_property[1] + of_property[2]] if of_property else [name]
    return re.search(rf'\b(?:{"|".join(map(re.escape, names))})\b', text) is not None


def listed_methods(parts):
    return {(scope["source"], scope.get("class", ""), method) for part in parts
            for scope in part.get("method_scopes", []) for method in scope.get("methods", [])}


def every_method_listed(path, text, listed):
    """Whether single entries still name everything that can be seen in a source; nobody can tell for Java."""
    if path.endswith(".java"):
        return False
    # 两个类里的同名方法要各列一次
    seen = Counter(name for _, name in visible_methods(text))
    known = Counter(name for _, name in {(owner, method.split("$")[0]) for source, owner, method in listed if source == path})
    return bool(known) and all(known[name] >= count for name, count in seen.items())


def missing_methods(before, after, whole, source_of, touched):
    """Return [(problem, decide)] for single methods that are no longer listed although they are still there."""
    def numberless(entry):
        source, owner, method = entry
        return source, re.sub(r'\$\d+', "$", owner), re.sub(r'\$\d+', "$", method)

    def base(entry):
        return entry[0], entry[2].split("$")[0]

    old, new = listed_methods(before), listed_methods(after)
    # 编译器给协程和 lambda 编的号会变：同一处换个号不算删除
    renumbered = Counter(numberless(entry) for entry in new - old)
    kept = {base(entry) for entry in new}
    problems = []
    for entry in sorted(old - new):
        source, owner, method = entry
        text = None if whole(source) else source_of(source)
        if text is None:
            continue
        if renumbered[numberless(entry)] > 0:
            renumbered[numberless(entry)] -= 1
            continue
        names = {method.split("$")[0], *owner.rsplit(".", 1)[-1].split("$")[1:]} - GENERATED
        if touched(source) and not all(name.isdigit() or in_source(name, text) for name in names):
            continue
        # 源码没动，方法就一定还在；动过又是编译器生成的，看不出它是不是真的没了
        problems.append((f"no longer checked for CRAP: {source} {owner.rsplit('.', 1)[-1]}.{method}",
                         not touched(source) or base(entry) not in kept))
    return problems


def missing_scope(before, after, source_of, moved, sources, touched):
    """Return [(problem, decide)] for CRAP scope entries that disappeared although their source is still there.

    source_of returns the text of a source below any source root at the new commit, or None; moved maps the old to the
    new path of a source that this change renamed; sources lists all of them below their source roots; touched tells
    whether this change edits a source.
    """
    problems = []
    kept = {pattern for part in after for pattern in part.get("source_patterns", [])}
    listed = listed_methods(after)

    def whole(path):
        return any(matches(path, pattern) for pattern in kept)

    def lost(path, label):
        if whole(path):
            return []
        if not every_method_listed(path, source_of(path) or "", listed):
            return [(f"no longer checked for CRAP: {label}", True)]
        return [(f"only single methods are still checked for CRAP: {label}", False)]

    for pattern in sorted({pattern for part in before for pattern in part.get("source_patterns", [])} - kept):
        if pattern in moved:
            problems += lost(moved[pattern], f"{pattern}, now {moved[pattern]}")
        elif "*" in pattern:
            dropped = [found for path in sources() if matches(path, pattern) for found in lost(path, f"{pattern}, for example {path}")]
            problems += sorted(dropped, key=lambda found: not found[1])[:1]
        elif source_of(pattern) is not None:
            problems += lost(pattern, pattern)
    return problems + missing_methods(before, after, whole, source_of, touched)


# 差不多每条规则都放行它们
STANDARD = ("java.lang.", "java.util.", "kotlin.")


def rule_for(name, rules):
    """Return the dependency rule that covers a class; domain_dependencies.py lets no two rules cover the same one."""
    return next((rule for rule in rules if name.startswith(rule["package"]) and not excluded(name, rule)), None)


def excluded(name, rule):
    return any(name == one or name.startswith(one + "$") for one in rule.get("excluded_classes", ())) \
        or any(name.startswith(prefix) for prefix in rule.get("excluded_packages", ()))


def opened(name, old, new):
    """Return classes of which only some members, or only their use in signatures, were allowed and now everything is."""
    limited = ({*rule.get("bridges", ()), *rule.get("descriptor_only", ())} for rule in (old, new))
    was, still = limited
    return [f"dependency rules of {name} now allow all of {owner}, not only some members or signatures" for owner in sorted(was - still)
            if any(fnmatchcase(owner, pattern) for pattern in new.get("allowed_classes", ()))]


def widened(name, old, new):
    """Return what a rule allows as a whole although its earlier version, or the rule that it was split from, did not."""
    found = opened(name, old, new)
    if old["name"] != name:
        # 拆出来的规则有自己的依赖，只看有没有借机放行整个第三方库
        return found + [f"dependency rules of {name}, split from {old['name']}, allow everything in {added}"
                for added in sorted(set(new.get("allowed_classes", [])) - set(old.get("allowed_classes", [])))
                if "*" in added and not added.startswith(("moe.ouom.neriplayer.", *STANDARD))]
    for key in sorted(key for key in new if key.startswith("allowed")):
        known = set(old.get(key, []))
        # 新放行自己的一个包是正常拆分；放行整个第三方库，或者把原来的一个类换成一整包，才是放宽
        found += [f"dependency rules of {name} now allow everything in {added}" for added in sorted(set(new[key]) - known)
                  if "*" in added and (not added.startswith("moe.ouom.neriplayer.") or any(fnmatchcase(one, added) for one in known))]
    return found


def relaxed_domains(before, after, old_sources, new_sources, moved):
    """Compare which shipped classes the rules cover, so that a rule may be split, renamed or removed with its package.

    The sources are places below a source root; moved maps the old to the new place of a renamed one.
    """
    old, new = ({rule["name"]: rule for part in side for rule in part} for side in (before, after))
    origin = {place: earlier for earlier, place in moved.items()}

    def classes(source):
        # 顶层函数所在的类多一个 Kt
        dotted = source.rpartition(".")[0].replace("/", ".")
        return dotted, dotted + "Kt"

    lost, successors = {}, {(name, name) for name in set(old) & set(new)}
    for source in sorted(new_sources):
        for name, earlier in zip(classes(source), classes(origin.get(source, source))):
            rule = rule_for(earlier, old.values())
            now = rule and rule_for(name, new.values())
            if rule and not now:
                lost.setdefault(rule["name"], {})[source] = None
            elif rule and now["name"] not in old:
                successors.add((rule["name"], now["name"]))
    problems = [f"dependency rules of {name} no longer cover {', '.join(list(places)[:2])}{f' and {len(places) - 2} more' if len(places) > 2 else ''}"
                for name, places in sorted(lost.items())]
    # 按文件名对不上任何类时，看不出规则是不是还管着什么，照旧由维护者决定
    known = {name for source in {*old_sources, *new_sources} for name in classes(source)}
    problems += [f"dependency rules removed for {name}" for name in sorted(set(old) - set(new))
                 if not any(rule_for(one, [old[name]]) for one in known)]
    for name in sorted(set(old) & set(new)):
        for key in ("excluded_packages", "excluded_classes"):
            problems += [f"dependency rules of {name} no longer cover {added}" for added in sorted(set(new[name].get(key, [])) - set(old[name].get(key, [])))
                         if not any(excluded(one, {key: [added]}) for one in known)]
    return problems + [problem for earlier, name in sorted(successors) for problem in widened(name, old[earlier], new[name])]


def relaxed_config(changed, before, after, all_before, all_after, source_of, moved, old_sources, sources, touched):
    """Return [(path, problem, decide)] for config/quality.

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
        # 检查只读这一层的文件，挪进子文件夹的规则就不再生效
        return [[json.loads(text) for path, text in sorted(side(QUALITY + directory).items()) if path.rpartition("/")[0] == QUALITY + directory]
                for side in (all_before, all_after)]

    for name in sorted(names):
        # 刚加进来的登记表没有旧值可比，它本身就是新的限制
        if before(QUALITY + name) is None:
            continue
        if name in BUDGETS:
            old, new = both(name)
            if name == "god-objects.json":
                new = {key: value for key, value in new.items() if key in old}
            found += [(QUALITY + name, problem, True) for problem in raised(old, new, name.removesuffix(".json"))]
            if name == "god-objects.json":
                found += [(QUALITY + name, f"{key} is no longer limited", True) for key in sorted(set(old) - set(new))
                          if after(old[key].get("path", "")) is not None]
        elif name == "function-length.json":
            found += [(QUALITY + name, problem, True) for problem in relaxed_function_length(*both(name))]
        elif name == "maintainability.json":
            found += [(QUALITY + name, problem, True) for problem in relaxed_maintainability(*both(name))]
    for directory, compare in (("function-length-baseline", relaxed_baseline), 
                               ("domain-dependencies", lambda old, new: relaxed_domains(old, new, old_sources(), sources(), moved)),
                               ("crap-scope", lambda old, new: missing_scope(old, new, source_of, moved, sources, touched))):
        if any(name.startswith(directory + "/") for name in names):
            old, new = parts(directory)
            if not old:
                continue
            found += [(f"{QUALITY}{directory}/", *(problem if isinstance(problem, tuple) else (problem, True))) for problem in compare(old, new)]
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


def folded(text):
    """Return a workflow with every if: on one line, also when its condition goes on below; the other lines keep their place."""
    lines, start, column = text.splitlines(), None, 0
    for number, line in enumerate(lines):
        condition = CONDITION.match(line)
        if condition:
            start, column = number, len(condition[1])
            lines[number] = condition[1] + "if: " + re.sub(r'^[>|][+-]?\s*$', "", condition[2])
        elif start is not None and line.strip():
            if len(line) - len(line.lstrip()) > column:
                lines[start] += " " + line.strip()
                lines[number] = ""
            else:
                start = None
    return "\n".join(lines)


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
    script = path.endswith((".kts", ".gradle", ".kt"))
    if script:
        before, after = (text and statements(text) for text in (before, after))
    elif path.endswith((".yml", ".yaml")):
        before, after = (text and folded(text) for text in (before, after))

    def relaxing(text):
        return [(match[0], meaning) for pattern, meaning in RELAXING for match in pattern.finditer(text or "")]

    # 脚本里一条语句可能很长，改了别处不能让里面原有的写法变成“新增”
    fresh = Counter(part for part, _ in relaxing(after)) - Counter(part for part, _ in relaxing(before))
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
        part, meaning = next((one for one in relaxing(text) if not script or fresh[one[0]] > 0), (None, None))
        fresh[part] -= 1
        condition = CONDITION.match(text)
        if not meaning and step in checking and condition and excludes_pull_requests(condition[2], after):
            meaning = "no longer runs a check for pull requests"
        if meaning:
            found.append((number, f"{meaning}: {text[:160]}", decide))
    if path.endswith((".kts", ".gradle")) and before and after:
        found += [(0, f"changed how a check runs: {line}", True) for line in rewired(before, after)]
    return found + [(0, problem, True) for problem in loosened(before, after)]
