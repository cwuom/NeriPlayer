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

    def weight(name, seen=()):
        # 把断言挪进同文件的辅助函数不算减少，所以按辅助函数里实际的断言数算
        if name in seen or name not in own:
            return 0
        return own[name] + sum(weight(called, seen + (name,)) for called in calls[name] if called in own)

    helpers = {name: weight(name) for name in own}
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


def python_cases(path, text):
    """Test methods of a Python file. The text is parsed, never executed; a file that does not parse has no tests."""
    try:
        tree = ast.parse(text)
    except SyntaxError:
        return []
    lines = text.splitlines(keepends=True)
    found = []
    # unittest 只跑类里的方法，文件顶层的 test_ 函数是辅助函数
    methods = [node for owner in ast.walk(tree) if isinstance(owner, ast.ClassDef) for node in owner.body]
    for node in methods:
        if not isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef)) or not node.name.startswith("test"):
            continue
        source = "".join(lines[node.lineno:node.end_lineno])
        off = next((match[1] for decorator in node.decorator_list if (match := PYTHON_OFF.search(ast.unparse(decorator)))), "") \
            or ("skipTest" if "self.skipTest(" in source else "")
        checks = sum(isinstance(child, ast.Assert)
                     or isinstance(child, ast.Call) and "assert" in getattr(child.func, "attr", getattr(child.func, "id", "")).lower()
                     for child in ast.walk(node))
        found.append(Case(name=node.name, path=path, line=node.lineno, checks=checks, checked=bool(checks), assumptions=0,
                          always_true=0, loose=0, exact=0, caught=0, leaves=0, conditional=0, throws=False, off=off, body=source))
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
