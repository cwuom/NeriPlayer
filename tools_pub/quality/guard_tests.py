"""Find tests that a change removed, switched off or weakened. Used by change_guard.py."""

import ast
from bisect import bisect_right
from dataclasses import dataclass
from difflib import SequenceMatcher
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
CONDITIONAL = re.compile(r'\bif\s*\((?:[^()]|\((?:[^()]|\([^()]*\))*\))*\)\s*\{?\s*(?:assert|verify|expect)\w*\s*[({]|'
                         r'\?\.(?:let|also|run|apply)\s*\{[^{}\n]*\bassert')
LEAVES = re.compile(r'\breturn(?:@\w+)?\s*(?:[;}\n]|$)')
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
DECLARED = re.compile(
    r'^ {0,8}(?:(?:public|private|internal|protected|open|final|abstract|sealed|data|enum|value|inline|suspend|'
    r'override|operator|infix|const|lateinit|tailrec|static)\s+)*'
    r'(?:class|interface|object|typealias|fun(?:\s+interface)?|val|var)\s+(?:<[^>]*>\s*)?(?:[\w<>?, *]+\.)?(\w{4,})',
    re.MULTILINE,
)
CALL = re.compile(r'(?<![\w@])(\w+)\s*(?:<[^>()]*>)?\s*[({]')
SAME_TEST = 0.6


@dataclass(frozen=True)
class Case:
    name: str
    path: str
    line: int
    checks: int
    checked: bool
    assumptions: int
    always_true: int
    loose: int
    exact: int
    caught: int
    leaves: int
    conditional: int
    throws: bool
    off: str
    body: str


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


def cases(path, text):
    """Return the test methods of a Kotlin source; helpers of the same file that check something count as checks."""
    if path.endswith(".py"):
        return python_cases(path, text)
    if not TEST.search(text):
        return []
    masked = mask(text)
    pairs = match_braces(masked)
    starts = [0] + [match.end() for match in re.finditer(r'\n', masked)]
    bodies = []
    for match in FUN.finditer(masked):
        parsed = declaration(masked, match.start(), pairs)
        if parsed:
            bodies.append((match.start(), parsed[0].strip("`"), parsed[2], parsed[3]))
    calls, own, waits = {}, {}, set()
    for _, name, body, end in bodies:
        source = masked[body:end]
        calls.setdefault(name, []).extend(CALL.findall(source))
        own[name] = own.get(name, 0) + len(CHECK.findall(source))
        if WAIT.search(source):
            waits.add(name)

    # 把断言挪进同文件的辅助函数不算减少，所以按辅助函数里实际的断言数算
    helpers = through_helpers(own, calls)
    found = []
    class_off = {}
    for match in SWITCHED_OFF.finditer(masked):
        after = re.compile(r'\b(class|fun)\b').search(masked, match.end())
        if after and after[1] == "class":
            brace = masked.find("{", after.end())
            if brace in pairs:
                class_off[(brace, pairs[brace])] = match[1]
    ends = sorted(end for _, _, _, end in bodies)
    for start, name, body, end in bodies:
        # 上一个函数可能是没有花括号的单行写法，注解只从它后面开始算
        previous = ends[bisect_right(ends, start) - 1] if ends[0] <= start else -1
        header = masked[max(previous, *(masked.rfind(character, 0, start) for character in "{};")) + 1:start]
        if not TEST.search(header):
            continue
        source = masked[body:end]
        off = SWITCHED_OFF.search(header)
        enclosing = [reason for (first, last), reason in class_off.items() if first < start < last]
        called = [other for other in CALL.findall(source) if other in own and other != name]
        checks = len(CHECK.findall(source)) + sum(helpers[other] for other in called)
        written = WRITTEN_NAME.match(text, start)
        found.append(Case(
            name=written[1] if written else name, path=path, line=line_of(starts, start), checks=checks,
            checked=bool(checks or WAIT.search(source) or waits & set(called) or EXPECTED.search(header)),
            assumptions=len(ASSUME.findall(source)), always_true=len(ALWAYS_TRUE.findall(source)),
            loose=len(LOOSE.findall(source)), exact=len(EXACT.findall(source)), caught=len(CAUGHT.findall(source)),
            leaves=len(LEAVES.findall(source)), conditional=len(CONDITIONAL.findall(source)), throws=bool(EXPECTED.search(header)),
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

    def called(self, place, call):
        """Return the key of the function that a call inside the function at place runs, or None if it is not in this file."""
        name, outer = name_of(call.func), [place[:length] for length in range(len(place), -1, -1)]
        owner = next((key for key in outer if key in self.classes), None)
        if isinstance(call.func, ast.Name):
            return next(((*key, name) for key in outer if key not in self.classes and (*key, name) in self.functions), None)
        value = getattr(call.func, "value", None)
        if owner and (name_of(value) in ("self", "cls") or isinstance(value, ast.Call) and name_of(value.func) == "super"):
            return self.method(owner, name)
        # 别的对象的方法只能按名字找；几个类都有时认不出是哪一个
        found = [key for key in self.functions if key[-1] == name and key[:-1] in self.classes]
        return found[0] if len(found) == 1 else None

    def checks(self, place):
        """Return (checks written in a function, functions of this file that it calls)."""
        node = self.functions[place]
        calls = [(name_of(child.func), self.called(place, child)) for child in ast.walk(node) if isinstance(child, ast.Call)]
        written = sum(isinstance(child, ast.Assert) for child in ast.walk(node))
        return written + sum("assert" in name.lower() or name == "fail" for name, key in calls if not key), \
            [key for _, key in calls if key]


def python_cases(path, text):
    """Test methods of a Python file. The text is parsed, never executed; a file that does not parse has no tests."""
    try:
        tree = ast.parse(text)
        names = PythonNames(tree)
        checks = {key: names.checks(key) for key in names.functions}
        helpers = through_helpers({key: written for key, (written, _) in checks.items()}, {key: called for key, (_, called) in checks.items()})
        # 整个文件在导入或 setUpModule 时跳过
        file_off = "SkipTest" if any(skips_itself(node) for node in tree.body if not isinstance(node, (ast.ClassDef, *PYTHON_FUNCTION))
                                     or getattr(node, "name", "") == "setUpModule") else ""
    except (SyntaxError, ValueError, RecursionError, MemoryError):
        return []
    lines = text.splitlines(keepends=True)
    found = []
    # unittest 只跑类里的方法，文件顶层的 test_ 函数是辅助函数
    for place, node in sorted(names.functions.items(), key=lambda item: item[1].lineno):
        owner = names.classes.get(place[:-1])
        if owner is None or not node.name.startswith("test"):
            continue
        setup = any(isinstance(other, PYTHON_FUNCTION) and other.name in ("setUp", "setUpClass", "asyncSetUp") and skips_itself(other)
                    for other in owner.body)
        off = decorated_off(node) or ("skipTest" if skips_itself(node) else "") or decorated_off(owner) or ("skipTest" if setup else "") or file_off
        written, called = checks[place]
        # 名字里写着 assert 的辅助函数至少算一次检查，它可能把判断交给了别的文件
        total = written + sum(max(helpers[key], "assert" in key[-1].lower()) for key in called if key != place)
        found.append(Case(name=node.name, path=path, line=node.lineno, checks=total, checked=bool(total), assumptions=0,
                          always_true=0, loose=0, exact=0, caught=0, leaves=0, conditional=0, throws=False, off=off,
                          body="".join(lines[node.lineno:node.end_lineno])))
    return found


def skips(path, text):
    """Conditions that can switch tests off, also those outside a test, for example in @Before."""
    pattern = SKIPPED.get(path[path.rfind("."):])
    return len(pattern.findall(mask(text) if path.endswith((".kt", ".java")) else text)) if pattern else 0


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
