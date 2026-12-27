"""Find tests that a change removed, switched off or weakened. Used by change_guard.py."""

import ast
from bisect import bisect_left, bisect_right
from collections import Counter
from dataclasses import dataclass, field
from difflib import SequenceMatcher
from itertools import takewhile
import re

from function_length import FUN, declaration, mask, match_braces


TEST = re.compile(r'@(?:Test|ParameterizedTest|RepeatedTest)\b')
# ManualInstrumentedTest 的用例在 CI 里不跑，加上它和 @Ignore 效果一样
SWITCHED_OFF = re.compile(r'@(?:org\.junit\.)?(Ignore|Disabled|ManualInstrumentedTest)\b')
CHECK = re.compile(
    r'\b(?:assert\w*|coVerify\w*|verify\w*|confirmVerified|expect\w*|fail|check|checkNotNull|require|requireNotNull)'
    r'\s*(?:<[^>()]*>)?\s*[({]'
)
# 等到某个状态出现，超时就失败，也算检查
WAIT = re.compile(r'\b(?:await\w*|waitUntil\w*|waitFor\w*|withTimeout|throwOnFailure|receive)\s*(?:<[^>()]*>)?\s*[({]')
EXPECTED = re.compile(r'\bexpected\s*=')
ASSUME = re.compile(r'\bassume(?:True|False|NoException|NotNull|That)\s*\(')
# 测试框架自己会调用的函数
SET_UP = re.compile(r'@Before\w*|\boverride\s+(?:\w+\s+)*$')
ALWAYS_TRUE = re.compile(r'\bassert(?:True\s*\(\s*true|False\s*\(\s*false|Null\s*\(\s*null|Equals\s*\(\s*(\w+)\s*,\s*\1)\s*\)')
# 只说明“有东西”“不等于某个值”或“在某个范围里”的断言，比写明期望值的断言宽得多
LOOSE = re.compile(
    r'\bassert(?:NotNull|NotEquals|NotSame|IsNotNull)\s*\(|\bassertFalse\s*\([^\n]*(?:==|\.isNullOr\w+\(\)|\.isEmpty\(\)|\.isBlank\(\))|'
    r'\bassertTrue\s*\((?![^\n]*==)[^\n]*(?:\.isNotEmpty\(\)|\.isNotBlank\(\)|\s(?:[<>]=?|!=|!?is|\|\|)\s)'
)
EXACT = re.compile(r'\bassert(?:Equals|Same|ArrayEquals|ContentEquals|Throws|FailsWith|Null|TextEquals)\s*(?:<[^>()]*>)?\s*[({]')
# 断言失败也被接住，测试就永远是绿的
CAUGHT = re.compile(r'\bcatch\s*\([^)]*:\s*(?:[\w.]*\.)?(?:AssertionError|AssertionFailedError|Throwable|Error)\s*\)|\brunCatching\s*\{[^{}]*\bassert')
# 条件不成立时断言根本不执行
CONDITION = re.compile(r'\bif\s*(?=\()|\?\.(?:let|also|run|apply)\s*(?=\{)')
ELSE = re.compile(r'\s*\belse\b\s*')
SPACE = re.compile(r'\s*')
LEAVES = re.compile(r'\breturn(?:@(\w+))?\s*(?:[;}\n]|$)')
KEPT_LAMBDA = re.compile(r'\bva[lr]\s+(\w+)\s*(?::[^=\n]+)?=\s*\{')
PASSED_ON = re.compile(r'::(\w+)\b(?!\s*\()')
WRITTEN_NAME = re.compile(r'fun\s+(?:<[^>]*>\s*)?`([^`\n]+)`')
# Swift 只核对测试名字有没有少、跳过有没有变多
NAMED_TESTS = {
    ".swift": re.compile(r'\bfunc (test\w+)|@Test\b[^\n]*\n?\s*func (\w+)'),
}
SKIPPED = {
    ".kt": ASSUME, ".java": ASSUME,
    ".swift": re.compile(r'\bXCTSkip\w*|\.disabled\(|\bXCTExpectFailure\b|\bwithKnownIssue\b'),
}
PYTHON_OFF = re.compile(r'\b(skip\w*|SkipTest|expectedFailure)\b')
PYTHON_FUNCTION = (ast.FunctionDef, ast.AsyncFunctionDef)
FAILURE = ("AssertionError", "failureException")
EXACT_NAME = re.compile(r'assert(?!Not|Almost|Greater|Less)\w*Equals?$|assertIs(?:None)?$|assertRaises(?:Regex)?$')
LOOSE_NAME = re.compile(r'assert(?:IsNotNone|NotEquals?|IsNot|Greater(?:Equal)?|Less(?:Equal)?)$')
DECLARED = re.compile(
    r'^ {0,8}(?:(?:public|private|internal|protected|open|final|abstract|sealed|data|enum|value|inline|suspend|'
    r'override|operator|infix|const|lateinit|tailrec|static)\s+)*'
    r'(?:class|interface|object|typealias|fun(?:\s+interface)?|val|var)\s+(?:<[^>]*>\s*)?(?:[\w<>?, *]+\.)?(\w{4,})',
    re.MULTILINE,
)
CALL = re.compile(r'(?<![\w@])(\w+)\s*(?:<[^>()]*>)?\s*[({]')
SAME_TEST = 0.6
# 让断言失效的写法，在测试自己的代码和它用到的同文件辅助函数里都数
SIGNS = {"caught": "now catches its own failures", "leaves": "may now end before its checks", "always_true": "compares a value with itself"}


@dataclass(frozen=True)
class Case:
    """A test method. Its counts include the helpers of the same file, once per call."""
    name: str
    path: str
    line: int
    checks: int
    checked: bool
    off: str
    body: str
    asserts: int = 0
    # 其中不带条件就会执行的
    sure: int = 0
    loose: int = 0
    exact: int = 0
    assumptions: int = 0
    throws: bool = False
    signs: dict = field(default_factory=dict)
    helpers: frozenset = frozenset()
    # 同一个文件里每个函数的 signs
    file: dict = field(default_factory=dict)

    def total(self, sign):
        """How often a sign shows in the test and its helpers; more calls of the same helper make no test weaker."""
        return self.signs.get(sign, 0) + sum(self.file[name][sign] for name in self.helpers)


def gained(old, new, sign):
    """Return (whether a test has more of a sign now, helpers that brought it, whether this change wrote it)."""
    more = new.total(sign) - old.total(sign)
    brought = {name: new.file[name][sign] - (old.file[name][sign] if name in old.helpers else 0) for name in sorted(new.helpers)}
    # 辅助函数原来就这样写，只是这个测试刚开始用它
    known = sum(min(new.file[name][sign], old.file.get(name, {}).get(sign, 0)) for name in new.helpers - old.helpers)
    return more > 0, ", ".join(name for name, count in brought.items() if count > 0), more > known


def declared_names(text):
    return set(DECLARED.findall(mask(text)))


def line_of(starts, offset):
    return bisect_right(starts, offset)


def through_helpers(own, calls):
    """Count the checks of every helper together with those of the helpers it calls, once per call."""
    total = {}

    def weight(name):
        if name not in total:
            # 绕回自己的调用按 0 算；算过的结果留着，否则互相调用两次的辅助函数每多一层就多算一倍
            total[name] = 0
            total[name] = own[name] + sum(weight(called) for called in calls[name] if called in own)
        return total[name]

    return {name: weight(name) for name in own}


def reached(called, calls):
    """Return the names of all functions of the file that these calls run, also through each other."""
    found, waiting = set(), list(called)
    while waiting:
        name = waiting.pop()
        if name not in found:
            found.add(name)
            waiting += [other for other in calls[name] if other in calls]
    return frozenset(found)


def closing(masked, start):
    """Return the end of the bracket that opens at start."""
    depth = 0
    for match in re.compile(r'[(){}\[\]]').finditer(masked, start):
        depth += 1 if match[0] in "({[" else -1
        if depth <= 0:
            return match.end()
    return len(masked)


def conditional(masked):
    """Return a flag for every offset: whether the code there may be skipped because a condition does not hold.

    When both sides of a condition check something, a test always runs the checks of one of them; the shorter side counts.
    """
    def statement(start):
        if masked[start:start + 1] == "{":
            return closing(masked, start)
        while start < len(masked) and masked[start] not in "\n;})":
            start = closing(masked, start) if masked[start] in "({[" else start + 1
        return start

    skipped, ends = bytearray(len(masked) + 1), {}
    checks = [match.start() for match in CHECK.finditer(masked)]

    def certain(span):
        return sum(not skipped[offset] for offset in checks[bisect_left(checks, span[0]):bisect_left(checks, span[1])])

    # 从里到外算：外层比较两边时，里面的条件已经算好了
    for match in reversed(list(CONDITION.finditer(masked))):
        if masked[match.end()] == "{":
            sides = [(match.end(), closing(masked, match.end()))]
        else:
            start = SPACE.match(masked, closing(masked, match.end())).end()
            sides = [(start, statement(start))]
            other = ELSE.match(masked, sides[0][1])
            if other:
                sides.append((other.end(), ends.get(other.end()) or statement(other.end())))
        ends[match.start()] = sides[-1][1]
        start, end = max(sides, key=certain)
        skipped[start:end] = b"\1" * (end - start)
    return skipped


def written(pattern, masked, start, end, known):
    """Return the matches of a pattern except for calls of functions in the same file: what those do is counted, not their name."""
    return [match for match in pattern.finditer(masked, start, end) if re.match(r'\w+', match[0])[0] not in known]


def counted(masked, body, end, skipped, known):
    """Return the checks that a body has itself, and the names that it calls and that it calls in any case."""
    source, checks = masked[body:end], written(CHECK, masked, body, end, known)
    # require 和 check 多半是在核对辅助代码收到的参数，不是测试的断言
    asserts = [match.start() for match in checks if not match[0].startswith(("require", "check"))]
    # if (a != b) fail(…) 连同条件才是一个断言，所以 fail 不算“带条件才执行”
    sure = sum(match[0].startswith("fail") or not skipped[match.start()] for match in checks if match.start() in set(asserts))
    calls = [(match[1], match.start()) for match in CALL.finditer(masked, body, end)]
    return {"checks": len(checks), "asserts": len(asserts), "sure": sure, "loose": len(LOOSE.findall(source)),
            "exact": len(EXACT.findall(source))}, [name for name, _ in calls], [name for name, offset in calls if not skipped[offset]]


def early_leaves(masked, span, pairs, inner, checks):
    """Count the places where a function returns although it still has something to check, at one of these offsets.

    A return in a callback ends only this call of it: what matters is what it still had to check itself.
    """
    body, end = span
    return sum(any(match.end() <= offset < scope_end(masked, match, body, end, pairs, inner) for offset in checks)
               for match in LEAVES.finditer(masked, body, end))


def scope_end(masked, leaving, body, end, pairs, inner):
    """Return where the code ends that a return leaves: a lambda for return@label, otherwise the innermost function."""
    at, label = leaving.start(), leaving[1]
    around = min((last for _, name, first, last in inner if first <= at < last and label in (None, name)), default=end)
    if label:
        braces = [brace for brace in pairs if body <= brace < at < pairs[brace]]
        return next((pairs[brace] for brace in sorted(braces, reverse=True) if label_of(masked, brace) == label), around)
    return around


def label_of(masked, brace):
    """Return the label of the lambda at this brace: written before it, or the function that it is passed to."""
    before = masked[max(0, brace - 2000):brace].rstrip()
    if before.endswith("@"):
        return re.search(r'\w*@$', before)[0][:-1]
    # f(x) { … }、f { … } 和 f(name = { … })
    if before.endswith((")", "(", ",", "=")):
        depth, at = 0, len(before) - before.endswith(")")
        while at > 0:
            at -= 1
            depth += {")": 1, "(": -1}.get(before[at], 0)
            if depth < 0:
                break
        before = before[:at]
    named = re.search(r'(\w+)\s*(?:<[^()]*>)?\s*$', before)
    return named[1] if named else ""


def to_check(masked, span, skipped, known, checking, waits=False):
    """Return the offsets where a function checks something, itself or in a helper.

    A fail() without a condition stands for a result that never came: returning as soon as it is there is a check.
    """
    checks = [match.start() for match in written(CHECK, masked, *span, known) if not match[0].startswith("fail") or skipped[match.start()]]
    checks += [match.start() for match in written(WAIT, masked, *span, known)] if waits else []
    return checks + [match.start() for match in CALL.finditer(masked, *span) if match[1] in checking]


def running(masked, span, inner, pairs, ends):
    """Return the source with the code blanked that a function only declares, and the functions that it passes on.

    A local function counts where it is called or passed on. One with override belongs to an object that something else calls.
    """
    body, end = span
    hidden = [(start, last) for start, _, _, last in inner if not SET_UP.search(header_of(masked, ends, start))]
    for match in KEPT_LAMBDA.finditer(masked, body, end):
        brace = match.end() - 1
        last = pairs.get(brace, brace) + 1
        if not re.search(rf'\b{match[1]}\b', masked[body:match.start()] + masked[last:end]):
            hidden.append((match.start(), last))
    for start, last in hidden:
        masked = masked[:start] + re.sub(r'[^\n]', " ", masked[start:last]) + masked[last:]
    return masked, PASSED_ON.findall(masked, body, end)


def functions(masked, pairs):
    """Return [(start, name, start of the body, end)] for the functions of a Kotlin source."""
    found = []
    for match in FUN.finditer(masked):
        parsed = declaration(masked, match.start(), pairs)
        if parsed:
            found.append((match.start(), parsed[0].strip("`"), parsed[2], parsed[3]))
    return found


def header_of(masked, ends, start):
    """Return the annotations and modifiers before a function; ends are the sorted ends of all functions."""
    # 上一个函数可能是没有花括号的单行写法，注解只从它后面开始算
    previous = ends[bisect_right(ends, start) - 1] if ends[0] <= start else -1
    return masked[max(previous, *(masked.rfind(character, 0, start) for character in "{};")) + 1:start]


def cases(path, text):
    """Return the test methods of a Kotlin source; helpers of the same file that check something count as checks."""
    if path.endswith(".py"):
        return python_cases(path, text)
    if not TEST.search(text):
        return []
    masked = mask(text)
    pairs = match_braces(masked)
    starts = [0] + [match.end() for match in re.finditer(r'\n', masked)]
    bodies = functions(masked, pairs)
    bodies.sort()
    ends = sorted(end for _, _, _, end in bodies)
    inner = {start: list(takewhile(lambda other: other[0] < end, bodies[index + 1:])) for index, (start, _, _, end) in enumerate(bodies)}
    # 每个函数各有一份源码：里面只声明、没有用到的代码被遮住
    views = {start: running(masked, (body, end), inner[start], pairs, ends) for start, _, body, end in bodies}
    calls, always, waits, takes_code, skipped = {}, {}, set(), set(), conditional(masked)
    known = {name for _, name, _, _ in bodies}
    own = {kind: Counter() for kind in ("checks", "asserts", "sure", "loose", "exact")}
    for start, name, body, end in bodies:
        view, passed_on = views[start]
        counts, called, steady = counted(view, body, end, skipped, known)
        called, steady = called + passed_on, steady + passed_on
        for kind, count in counts.items():
            own[kind][name] += count
        calls.setdefault(name, []).extend(called)
        always.setdefault(name, []).extend(steady)
        if written(WAIT, view, body, end, known):
            waits.add(name)
        if "->" in masked[start:body]:
            takes_code.add(name)

    # 把断言挪进同文件的辅助函数不算减少，所以按辅助函数里实际的断言数算
    helpers = {kind: through_helpers({name: counts[name] for name in calls}, always if kind == "sure" else calls) for kind, counts in own.items()}
    checking = {name for name, count in helpers["checks"].items() if count}
    signs = {name: Counter() for name in calls}
    for start, name, body, end in bodies:
        view = views[start][0]
        source = view[body:end]
        # 自己不检查、也不替别人运行代码的辅助函数，接住异常不影响断言
        signs[name].update(caught=len(CAUGHT.findall(source)) if name in checking | takes_code else 0,
                           leaves=early_leaves(view, (body, end), pairs, inner[start], to_check(view, (body, end), skipped, known, checking)),
                           always_true=len(ALWAYS_TRUE.findall(source)))
    found = []
    class_off = {}
    for match in SWITCHED_OFF.finditer(masked):
        after = re.compile(r'\b(class|fun)\b').search(masked, match.end())
        if after and after[1] == "class":
            brace = masked.find("{", after.end())
            if brace in pairs:
                class_off[(brace, pairs[brace])] = match[1]
    assumed = {name: sum(len(ASSUME.findall(views[start][0], body, end)) for start, other, body, end in bodies if other == name) for name in calls}
    for start, name, body, end in bodies:
        header = header_of(masked, ends, start)
        if not TEST.search(header):
            continue
        view, passed_on = views[start]
        source = view[body:end]
        off = SWITCHED_OFF.search(header)
        enclosing = [reason for (first, last), reason in class_off.items() if first < start < last]
        counts, *run = counted(view, body, end, skipped, known)
        called, steady = ([other for other in names + passed_on if other in calls and other != name] for names in run)
        counts = {kind: count + sum(helpers[kind][other] for other in (steady if kind == "sure" else called)) for kind, count in counts.items()}
        run_by_it = reached(called, calls) - {name}
        quoted = WRITTEN_NAME.match(text, start)
        found.append(Case(
            name=quoted[1] if quoted else name, path=path, line=line_of(starts, start), **counts,
            checked=bool(counts["checks"] or written(WAIT, view, body, end, known) or waits & reached(called, calls) or EXPECTED.search(header)),
            assumptions=len(ASSUME.findall(source)) + sum(assumed[other] for other in run_by_it),
            throws=bool(EXPECTED.search(header)), helpers=run_by_it, file=signs,
            signs={"caught": len(CAUGHT.findall(source)), "always_true": len(ALWAYS_TRUE.findall(source)), "leaves": early_leaves(
                view, (body, end), pairs, inner[start], to_check(view, (body, end), skipped, known, checking, waits=True))},
            off=off[1] if off else enclosing[0] if enclosing else "", body=text[body:end],
        ))
    return found


def decorated_off(node):
    return next((match[1] for decorator in node.decorator_list if (match := PYTHON_OFF.search(ast.unparse(decorator)))), "")


def name_of(node):
    return getattr(node, "attr", getattr(node, "id", ""))


def skips_itself(node):
    """Whether this code skips the test that runs it; naming SkipTest or expecting it with assertRaises does not."""
    if isinstance(node, (ast.With, ast.AsyncWith)) and any(
            isinstance(item.context_expr, ast.Call) and name_of(item.context_expr.func).startswith("assertRaises")
            and any(name_of(part) == "SkipTest" for argument in item.context_expr.args for part in ast.walk(argument))
            for item in node.items):
        return False
    raised = node.exc.func if isinstance(node, ast.Raise) and isinstance(node.exc, ast.Call) else getattr(node, "exc", None)
    return name_of(raised) == "SkipTest" or isinstance(node, ast.Call) and name_of(node.func) == "skipTest" \
        or any(skips_itself(child) for child in ast.iter_child_nodes(node))


class PythonNames:
    """Functions and classes of a Python file, keyed by where they stand: (class, method) or (function, inner function)."""

    def __init__(self, tree):
        self.functions, self.classes = {}, {}
        waiting = [((), tree)]
        while waiting:
            place, node = waiting.pop()
            for child in ast.iter_child_nodes(node):
                named = isinstance(child, (ast.ClassDef, *PYTHON_FUNCTION))
                key = (*place, child.name) if named else place
                if named:
                    (self.classes if isinstance(child, ast.ClassDef) else self.functions)[key] = child
                waiting.append((key, child))

    def method(self, owner, name, seen=()):
        """Find a method in a class or in the classes of this file that it extends."""
        if (*owner, name) in self.functions:
            return *owner, name
        for base in self.classes[owner].bases:
            for other in self.classes:
                if other[-1] == name_of(base) and other != owner and other not in seen:
                    found = self.method(other, name, (*seen, owner))
                    if found:
                        return found
        return None

    def loaded(self, owner):
        """Whether unittest runs the tests of a class: it stands at the top of the file and is a test case, or such a class extends it.

        A base class from elsewhere may well be a test case.
        """
        def family(key, seen=()):
            """Return (a class and those of this file that it extends, whether one of them extends something from elsewhere)."""
            keys, outside = {key}, False
            for base in self.classes[key].bases:
                known = [other for other in self.classes if other[-1] == name_of(base) and other not in (*seen, key)]
                outside |= not known and name_of(base) != "object"
                for other in known:
                    more, further = family(other, (*seen, key))
                    keys, outside = keys | more, outside or further
            return keys, outside

        return any(owner in keys and outside for keys, outside in (family(key) for key in self.classes if len(key) == 1))

    def only_declared(self, place):
        """Return the ids of the inner code that a function declares but does not run where it stands.

        An inner function counts where it is called or passed on. A lambda or class counts in place as soon as something uses it.
        """
        used = {node.id for node in ast.walk(self.functions[place]) if isinstance(node, ast.Name) and isinstance(node.ctx, ast.Load)}
        found, waiting = set(), [self.functions[place]]
        while waiting:
            node = waiting.pop()
            for child in ast.iter_child_nodes(node):
                if isinstance(child, PYTHON_FUNCTION):
                    # 类里的方法跟着类走；带装饰器的多半是在那里登记给别人调用
                    declared = not isinstance(node, ast.ClassDef) and not child.decorator_list
                elif isinstance(child, ast.ClassDef):
                    declared = child.name not in used and not child.decorator_list
                else:
                    declared = isinstance(child, ast.Assign) and isinstance(child.value, ast.Lambda) and all(
                        isinstance(target, ast.Name) and target.id not in used for target in child.targets)
                if declared:
                    found.add(id(child))
                else:
                    waiting.append(child)
        return found

    def called(self, place, func):
        """Return the key of the function that an expression inside the function at place names, or None if it is not in this file."""
        name, outer = name_of(func), [place[:length] for length in range(len(place), -1, -1)]
        owner = next((key for key in outer if key in self.classes), None)
        if isinstance(func, ast.Name):
            return next(((*key, name) for key in outer if key not in self.classes and (*key, name) in self.functions), None)
        value = getattr(func, "value", None)
        if owner and (name_of(value) in ("self", "cls") or isinstance(value, ast.Call) and name_of(value.func) == "super"):
            return self.method(owner, name)
        # 别的对象的方法只能按名字找；几个类都有时认不出是哪一个
        found = [key for key in self.functions if key[-1] == name and key[:-1] in self.classes]
        return found[0] if len(found) == 1 else None

    def parts(self, place, declared):
        """Return (checks written in a function, {id of a call: function of this file that it runs}) without what it only declares."""
        checks, calls, nodes = [], {}, [self.functions[place]]
        for node in nodes:
            nodes += [child for child in ast.iter_child_nodes(node) if id(child) not in declared]
            key = self.called(place, node.func) if isinstance(node, ast.Call) else None
            if key:
                calls[id(node)] = key
            elif fails(node) or isinstance(node, ast.Assert) or isinstance(node, ast.Call) and name_of(node.func) not in FAILURE and (
                    # 看不到内容的函数只能按名字算；把测试自己交给它，多半是让它来判断
                    "assert" in name_of(node.func).lower() or any(name_of(argument) == "self" for argument in node.args)):
                checks.append(node)
        for node in nodes:
            # 当作参数交出去的函数，由收到它的代码来调用
            key = self.called(place, node) if isinstance(node, ast.Name) and isinstance(node.ctx, ast.Load) else None
            if key and key not in calls.values():
                calls[id(node)] = key
        return checks, calls


def fails(node):
    """Whether this code lets the test fail in any case, unlike a check that compares something."""
    if isinstance(node, ast.Raise):
        return node.exc is not None and any(name_of(part) in FAILURE for part in ast.walk(node.exc))
    return isinstance(node, ast.Call) and name_of(node.func) == "fail"


def certain(node, worth, declared):
    """Return the ids of the checks and calls that run whenever this code runs; worth is {id of a check or call: how much it checks}.

    As in conditional(), the shorter one of two sides counts. Code that is only declared does not run.
    """
    def run(nodes):
        return [one for child in nodes if id(child) not in declared for one in certain(child, worth, declared)]

    if isinstance(node, ast.BoolOp):
        return run(node.values[:1])
    if isinstance(node, ast.Try):
        return run([*node.body, *node.orelse, *node.finalbody])
    if isinstance(node, ast.If):
        first, sides = [node.test], [run(node.body), run(node.orelse)]
    elif isinstance(node, ast.IfExp):
        first, sides = [node.test], [run([node.body]), run([node.orelse])]
    elif isinstance(node, getattr(ast, "Match", ())):
        first, sides = [node.subject], [run(case.body) for case in node.cases]
    else:
        return [id(node)] * (id(node) in worth) + run(ast.iter_child_nodes(node))
    return run(first) + min(sides, key=lambda side: sum(worth[one] for one in side))


def strictness(node):
    """Return "exact" for a check that names the expected value, "loose" for one that is content with almost any."""
    name = name_of(node.func) if isinstance(node, ast.Call) else ""
    asked = node.test if isinstance(node, ast.Assert) else node.args[0] if name in ("assertTrue", "assertFalse") and node.args else None
    if EXACT_NAME.match(name):
        return "exact"
    if LOOSE_NAME.match(name) or isinstance(asked, (ast.Name, ast.Attribute, ast.Subscript)):
        return "loose"
    if isinstance(asked, ast.Compare):
        equal = all(isinstance(operator, (ast.Eq, ast.Is)) for operator in asked.ops)
        return "exact" if equal and name != "assertFalse" else "" if equal or isinstance(asked.ops[0], (ast.In, ast.NotIn)) else "loose"
    return ""


def always_true(node):
    """Whether a check cannot fail because it compares a value with itself or asks a constant."""
    if isinstance(node, ast.Assert):
        test = node.test
        if isinstance(test, ast.Compare):
            return len(test.comparators) == 1 and isinstance(test.ops[0], (ast.Eq, ast.Is)) and same(test.left, test.comparators[0])
        return isinstance(test, ast.Constant) and bool(test.value) or isinstance(test, ast.Tuple) and bool(test.elts)
    name, values = name_of(getattr(node, "func", None)), getattr(node, "args", [])
    if name in ("assertTrue", "assertFalse", "assertIsNone"):
        return bool(values) and isinstance(values[0], ast.Constant) and \
            (values[0].value is None if name == "assertIsNone" else bool(values[0].value) == (name == "assertTrue"))
    return bool(EXACT_NAME.match(name)) and len(values) > 1 and same(*values[:2])


def same(left, right):
    """Whether two expressions are written alike and call nothing: calling something twice may well be the point of a test."""
    return ast.dump(left) == ast.dump(right) and not any(isinstance(part, ast.Call) for part in ast.walk(left))


def swallowed(node, checking):
    """Whether this code catches the failure of a check in it and carries on."""
    def broad(raised):
        return raised is None or any(name_of(part) in (*FAILURE, "Exception", "BaseException") for part in ast.walk(raised))

    def inside(statements, wanted):
        return any(wanted(part) for statement in statements for part in ast.walk(statement))

    if isinstance(node, ast.Try):
        # 再抛一次，或者接住以后接着核对，就没有把失败吞掉
        return inside(node.body, lambda part: id(part) in checking) and any(
            broad(handler.type) and not inside(handler.body, lambda part: isinstance(part, ast.Raise) or id(part) in checking) for handler in node.handlers)
    return isinstance(node, (ast.With, ast.AsyncWith)) and inside(node.body, lambda part: id(part) in checking) and any(
        isinstance(item.context_expr, ast.Call) and name_of(item.context_expr.func) == "suppress"
        and any(broad(raised) for raised in item.context_expr.args) for item in node.items)


def python_signs(function, checks, checking, is_test):
    """Count what makes the checks of a function void, like the signs of a Kotlin test; checking holds the ids of checks and of calls that check."""
    own, waiting = [], list(ast.iter_child_nodes(function))
    while waiting:
        node = waiting.pop()
        own.append(node)
        # 里面的函数有自己的 return
        if not isinstance(node, (*PYTHON_FUNCTION, ast.Lambda, ast.ClassDef)):
            waiting += ast.iter_child_nodes(node)
    last = max(((node.lineno, node.col_offset) for node in own if id(node) in checking and not fails(node)), default=(0, 0))
    leaves = [node for node in own if isinstance(node, ast.Return) and (is_test or node.value is None) and (node.lineno, node.col_offset) < last]
    return Counter(caught=sum(swallowed(node, checking) for node in own), leaves=len(leaves), always_true=sum(always_true(node) for node in checks))


def python_counts(names):
    """Return ({function: its counts with those of its helpers}, {function: functions it runs}, {function: signs})."""
    declared = {place: names.only_declared(place) for place in names.functions}
    parts = {place: names.parts(place, declared[place]) for place in names.functions}
    calls = {place: list(called.values()) for place, (_, called) in parts.items()}
    total = through_helpers({place: len(checks) for place, (checks, _) in parts.items()}, calls)
    own, always, signs = {kind: {} for kind in ("sure", "loose", "exact")}, {}, {}
    for place, (checks, called) in parts.items():
        worth = {**{id(node): 1 for node in checks}, **{call: total[key] for call, key in called.items()}}
        steady = certain(names.functions[place], worth, declared[place])
        always[place] = [called[one] for one in steady if one in called]
        # 和 Kotlin 一样，fail 不算“带条件才执行”
        own["sure"][place] = sum(fails(node) or id(node) in steady for node in checks)
        kinds = Counter(strictness(node) for node in checks)
        own["loose"][place], own["exact"][place] = kinds["loose"], kinds["exact"]
        signs[place] = python_signs(names.functions[place], checks, {one for one, count in worth.items() if count}, place[-1].startswith("test"))
    counts = {kind: through_helpers(values, always if kind == "sure" else calls) for kind, values in own.items()}
    return {place: {"checks": total[place], "asserts": total[place], **{kind: values[place] for kind, values in counts.items()}} for place in parts}, \
        calls, signs


def python_cases(path, text):
    """Test methods of a Python file. The text is parsed, never executed; a file that does not parse has no tests."""
    try:
        tree = ast.parse(text)
        names = PythonNames(tree)
        counts, calls, signs = python_counts(names)
        # 整个文件在导入或 setUpModule 时跳过
        file_off = "SkipTest" if any(skips_itself(node) for node in tree.body if not isinstance(node, (ast.ClassDef, *PYTHON_FUNCTION))
                                     or getattr(node, "name", "") == "setUpModule") else ""
    except (SyntaxError, ValueError, RecursionError, MemoryError):
        return []
    lines = text.splitlines(keepends=True)
    file = {".".join(place): count for place, count in signs.items()}
    found = []
    # unittest 只跑类里的方法，文件顶层的 test_ 函数是辅助函数
    for place, node in sorted(names.functions.items(), key=lambda item: item[1].lineno):
        owner = names.classes.get(place[:-1])
        if owner is None or not node.name.startswith("test"):
            continue
        setup = any(isinstance(other, PYTHON_FUNCTION) and other.name in ("setUp", "setUpClass", "asyncSetUp") and skips_itself(other)
                    for other in owner.body)
        loaded = names.loaded(place[:-1])
        if not loaded and not counts[place]["checks"]:
            # 替身里也可能有名字以 test 开头的方法
            continue
        off = "" if loaded else "is in a class that unittest does not run"
        off = off or decorated_off(node) or ("skipTest" if skips_itself(node) else "") or decorated_off(owner) or ("skipTest" if setup else "") or file_off
        found.append(Case(name=node.name, path=path, line=node.lineno, **counts[place], checked=bool(counts[place]["checks"]), off=off,
                          body="".join(lines[node.lineno:node.end_lineno]), signs=signs[place], file=file,
                          helpers=frozenset(".".join(other) for other in reached(calls[place], calls) if other != place)))
    return found


def skips(path, text):
    """Conditions that can switch tests off, also those outside a test, for example in @Before."""
    pattern = SKIPPED.get(path[path.rfind("."):])
    return len(pattern.findall(mask(text) if path.endswith((".kt", ".java")) else text)) if pattern else 0


def shared_skips(path, text):
    """Count the conditions that can skip every test of a file: in its setup, rules and properties, and in the functions these call.

    A function that only tests of this file call skips no other test. One that nothing here calls may be for a class that extends this one.
    """
    total = skips(path, text)
    if not total or not path.endswith(".kt"):
        return total
    masked = mask(text)
    bodies = functions(masked, match_braces(masked))
    ends = sorted(end for _, _, _, end in bodies)
    outer, tests, shared, calls, own = masked, set(), set(), {}, Counter()
    for start, name, body, end in bodies:
        outer = outer[:body] + " " * (end - body) + outer[end:]
        calls.setdefault(name, []).extend(CALL.findall(masked, body, end))
        own[name] += len(ASSUME.findall(masked, body, end))
        header = header_of(masked, ends, start)
        if TEST.search(header):
            tests.add(name)
        elif SET_UP.search(header):
            shared.add(name)
    called = {other for name, names in calls.items() for other in names if other != name}
    # 函数声明本身也长得像调用，去掉 fun 后面的名字
    shared |= {match[1] for match in CALL.finditer(outer) if not re.search(r'\bfun\s+(?:<[^>]*>\s*)?(?:[\w.<>?]+\.)?$', outer[:match.start()][-120:])}
    shared |= set(calls) - tests - called
    return len(ASSUME.findall(outer)) + sum(own[name] for name in reached(shared & set(calls), calls) - tests)


def named_tests(path, text):
    pattern = NAMED_TESTS.get(path[path.rfind("."):])
    return {name for match in pattern.finditer(text) for name in match.groups() if name} if pattern else set()


def alike(left, right):
    matcher = SequenceMatcher(None, left, right, autojunk=False)
    return matcher.real_quick_ratio() >= SAME_TEST and matcher.quick_ratio() >= SAME_TEST \
        and matcher.ratio() >= SAME_TEST


def words(body):
    return re.findall(r'\w+', body)


def pair(before, after):
    """Match every old test with its new version: same place, then same name anywhere, then a similar body."""
    pairs, left, right = [], list(before), list(after)

    def take(key):
        index = {}
        for case in right:
            index.setdefault(key(case), []).append(case)
        for case in list(left):
            candidates = index.get(key(case))
            if candidates:
                other = candidates.pop(0)
                pairs.append((case, other))
                left.remove(case)
                right.remove(other)

    take(lambda case: (case.path, case.name))
    take(lambda case: (case.path.rsplit("/", 1)[-1], case.name))
    take(lambda case: case.name)
    for case in list(left):
        tokens = words(case.body)
        near = sorted(right, key=lambda other: other.path != case.path)
        match = next((other for other in near if alike(tokens, words(other.body))), None)
        if match:
            pairs.append((case, match))
            left.remove(case)
            right.remove(match)
    return pairs, left, right
