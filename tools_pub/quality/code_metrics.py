"""Measure what makes Kotlin sources hard to change: decisions, long parameter lists, copies and risky constructs.

Used by maintainability_score.py. Everything is counted on source text masked with keep_template_code (see
function_length.mask), so comments and string contents never count but the code in string templates does.
"""

from collections import defaultdict
from dataclasses import dataclass
from itertools import takewhile
import re

from function_length import FUN, NON_SPACE, TEMPLATE_EDGE, header, match_braces, next_significant, parse, skip_balanced, split_top_level


DECISION = re.compile(r'\b(?P<word>if|else|for|while|when|catch|do)\b|(?P<operator>&&|\|\|)|[{};]')
ELSE_IF = re.compile(r'\s*if\b')
CONTINUES = re.compile(r'\s*(?:[.)\]]|\?[.:])')
# 括号后面紧跟着单词就是另一句了，例如 if (a && b) check(c && d)
NEXT_STATEMENT = re.compile(r'(?<=\))\s*[A-Za-z_]|->|\breturn\b')
CLASS = re.compile(r'\bclass\s+(?P<name>[A-Za-z_]\w*)\s*')
# 纯数据的载体有几个字段就有几个参数，不代表依赖多
DATA_CARRIER = re.compile(r'\b(?:data|annotation|enum|value)\s+(?:[a-z]+\s+)*$')
CONSTRUCTOR = re.compile(r'\s*(?:(?:@[\w.:]+(?:\([^()]*\))?\s*|(?:public|private|internal|protected)\s+)*constructor\s*)?\(')
IMPORT = re.compile(r'\s*(?:import|package)\s')
SECONDARY_CONSTRUCTOR = re.compile(r'\bconstructor\s*\(')
HIDDEN_OR_SPACE = re.compile(rf'(?P<hidden>[_{TEMPLATE_EDGE}]+)|[^\S{TEMPLATE_EDGE}]+')
WORD = re.compile(r'\w')
LOOP_PART = re.compile(r'(?P<open>[(\[{])|(?P<close>[)\]}])|\b(?P<word>do|while)\b')
# 出错时不容易发现，或者让别处的代码跟着变得不可靠的写法
RISKS = {
    "forcedNonNull": re.compile(r'!!'),
    "silentCatch": re.compile(r'\bcatch\s*\([^()]*\)\s*\{\s*\}'),
    "suppressedWarning": re.compile(r'@(?:file:)?Suppress(?:Lint|Warnings)?\b'),
    "globalVariable": re.compile(r'^(?:@\S+\s+)*(?:(?:private|internal|public|lateinit)\s+)*var\s', re.MULTILINE),
    "blockedThread": re.compile(r'(?<!@)\brunBlocking\b(?=\s*(?:<[^<>]*>)?\s*[({])|\bThread\s*\.\s*sleep\s*\('),
    "unscopedCoroutine": re.compile(r'\bGlobalScope\b(?=\s*[.,)])'),
}


@dataclass(frozen=True)
class FunctionFacts:
    name: str
    key: str
    line: int
    lines: int
    ownLines: int
    composable: bool
    complexity: int


def block_after(masked, index):
    """Return the offset of the '{' that directly follows a keyword and its condition, or None."""
    match = NON_SPACE.search(masked, index)
    if match and match[0] == "(":
        match = NON_SPACE.search(masked, skip_balanced(masked, match.start(), "(", ")"))
    return match.start() if match and match[0] == "{" else None


def closing_while(masked, index, end):
    """Return the offset of the `while` that ends the loop whose `do` stands before index, or None."""
    depth, loops = 0, 1
    for match in LOOP_PART.finditer(masked, index, end):
        depth += bool(match["open"]) - bool(match["close"])
        if depth < 0:
            break
        # 条件后面紧跟着大括号的是循环体里的普通 while
        if depth == 0 and (match["word"] == "do" or match["word"] and block_after(masked, match.end()) is None):
            loops += 1 if match["word"] == "do" else -1
            if loops == 0:
                return match.start()
    return None


def same_expression(between):
    """Tell whether the text between two logical operators stays inside one expression."""
    depth = 0
    for index, character in enumerate(between):
        if character in "([{":
            depth += 1
        elif character in ")]}":
            depth -= 1
        elif depth <= 0 and (character in ",;" or character == "\n" and not CONTINUES.match(between, index)
                             or NEXT_STATEMENT.match(between, index)):
            return False
    return True


def complexity(masked, start, end, pairs, skipped=()):
    """Cognitive complexity of masked[start:end]: a decision costs one, plus one for each decision around it.

    `else`, `else if` and each run of one logical operator cost one flat. `else ->` and the branches of a `when`
    are free: the `when` itself was counted. A decision only surrounds others when it has braces. Ranges in
    skipped, the named functions inside this one, are left out because they are measured on their own.
    """
    score, around, last, paused, free_ifs, loop_ends = 0, [], None, [], set(), set()
    for match in DECISION.finditer(masked, start, end):
        position, word = match.start(), match["word"]
        if any(first <= position < last for first, last in skipped):
            continue
        while around and around[-1] <= position:
            around.pop()
        if match["operator"]:
            score += not (last and last[0] == match[0] and same_expression(masked[last.end():position].strip()))
            last = match
            continue
        if match[0] == "{":
            paused.append(last)
        # 夹在中间的 lambda 不打断外面这一串
        last = paused.pop() if match[0] == "}" and paused else None
        if word is None or position in loop_ends:
            continue
        if word == "else":
            if next_significant(masked, match.end()).startswith("->"):
                continue
            follow = ELSE_IF.match(masked, match.end())
            if follow:
                free_ifs.add(follow.end() - 2)
                continue
            score += 1
        else:
            score += 1 if position in free_ifs else 1 + len(around)
        if word == "do":
            loop_ends.add(closing_while(masked, match.end(), end))
        block = block_after(masked, match.end())
        if block is not None:
            around.append(pairs.get(block, end))
    return score


def functions(masked):
    pairs, parsed = match_braces(masked), list(parse(masked))
    own = [function.lines for function, *_ in parsed]
    found, outer = [], []
    for index, (function, _, start, body, end) in enumerate(parsed):
        while outer and parsed[outer[-1]][4] < start:
            outer.pop()
        if outer:
            # 每行只算给最里面的函数，不然嵌套的代码会重复计权
            own[outer[-1]] -= function.lines
        outer.append(index)
    for index, (function, signature, _, body, end) in enumerate(parsed):
        inner = [(start, last + 1) for _, _, start, _, last in takewhile(lambda one: one[2] <= end, parsed[index + 1:])]
        found.append(FunctionFacts(function_name(signature), function.key, function.line, function.lines, max(0, own[index]),
                                   function.composable, complexity(masked, body, end + 1, pairs, inner)))
    return found


def function_name(signature):
    """Return the name in `Receiver.name(types)`; the receiver may have parentheses too."""
    depth = 0
    for index in range(len(signature) - 1, -1, -1):
        depth += {")": 1, "(": -1}.get(signature[index], 0)
        if depth == 0:
            return signature[:index].rpartition(".")[2]
    return signature


def parameter_lists(masked):
    """Return [(name, line, parameter count)] of every function."""
    return counted(masked, [(found[1], match.start(), *found[2:])
                            for match in FUN.finditer(masked) if (found := header(masked, match.start()))])


def constructors(masked):
    """Return [(name, line, parameter count)] of the constructors that take collaborators."""
    lists, primary = [], set()
    for match in CLASS.finditer(masked):
        index = match.end()
        if masked[index:index + 1] == "<":
            index = skip_balanced(masked, index, "<", ">")
        opening = CONSTRUCTOR.match(masked, index)
        if opening:
            primary.add(opening.end())
            if not DATA_CARRIER.search(masked, max(0, match.start() - 60), match.start()):
                lists.append((match["name"], match.start(), opening.end(), skip_balanced(masked, opening.end() - 1, "(", ")") - 1))
    for match in SECONDARY_CONSTRUCTOR.finditer(masked):
        if match.end() not in primary:
            lists.append(("constructor", match.start(), match.end(), skip_balanced(masked, match.end() - 1, "(", ")") - 1))
    return counted(masked, lists)


def counted(masked, lists):
    return [(name, masked.count("\n", 0, start) + 1, len(split_top_level(masked[first:last])))
            for name, start, first, last in lists]


def risks(masked):
    return {name: sum(1 for _ in pattern.finditer(masked)) for name, pattern in RISKS.items()}


def compact(line, original):
    """Drop the spaces of a masked line and put its string contents and template delimiters back unchanged."""
    return HIDDEN_OR_SPACE.sub(lambda match: original[match.start():match.end()] if match["hidden"] else "", line)


def code(masked, text):
    """Return [(line number, compact line)] of the lines that say something; imports do not count.

    String contents are put back, so tables that only look alike once masked are not copies of each other.
    """
    lines = enumerate(zip(masked.split("\n"), text.split("\n")), 1)
    return [(number, compact(line, original)) for number, (line, original) in lines
            if WORD.search(line) and not IMPORT.match(line)]


def copied(sources, window):
    """Return {path: line numbers} of code that occurs more than once as `window` or more equal lines in a row."""
    seen = defaultdict(list)
    for path, lines in sorted(sources.items()):
        for index in range(len(lines) - window + 1):
            seen[tuple(text for _, text in lines[index:index + window])].append((path, index))
    found = defaultdict(set)
    for places in seen.values():
        if len(places) > 1:
            for path, index in places:
                found[path].update(number for number, _ in sources[path][index:index + window])
    return dict(found)
