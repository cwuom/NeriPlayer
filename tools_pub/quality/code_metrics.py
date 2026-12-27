"""Measure what makes Kotlin sources hard to change: decisions, long parameter lists, copies and risky constructs.

Used by maintainability_score.py. Everything is counted on masked source text (see function_length.mask), so
comments and string contents never count.
"""

from collections import defaultdict
from dataclasses import dataclass
from itertools import takewhile
import re

from function_length import NON_SPACE, match_braces, next_significant, parse, skip_balanced, split_top_level


DECISION = re.compile(r'\b(?P<word>if|else|for|while|when|catch|do)\b|(?P<operator>&&|\|\|)|[{};,]|(?<![=!<>])=(?!=)|\breturn\b')
ELSE_IF = re.compile(r'\s*if\b')
CLASS = re.compile(r'\bclass\s+(?P<name>[A-Za-z_]\w*)')
# 纯数据的载体有几个字段就有几个参数，不代表依赖多
DATA_CARRIER = re.compile(r'\b(?:data|annotation|enum|value)\s+(?:[a-z]+\s+)*$')
CONSTRUCTOR = re.compile(r'\s*(?:(?:@[\w.:]+(?:\([^()]*\))?\s*|(?:public|private|internal|protected)\s+)*constructor\s*)?\(')
IMPORT = re.compile(r'\s*(?:import|package)\s')
WORD = re.compile(r'\w')
SPACE = re.compile(r'\s+')
# 出错时不容易发现，或者让别处的代码跟着变得不可靠的写法
RISKS = {
    "forcedNonNull": re.compile(r'!!'),
    "silentCatch": re.compile(r'\bcatch\s*\([^()]*\)\s*\{\s*\}'),
    "suppressedWarning": re.compile(r'@(?:file:)?Suppress(?:Lint|Warnings)?\b'),
    "globalVariable": re.compile(r'^(?:@\S+\s+)*(?:(?:private|internal|public|lateinit)\s+)*var\s', re.MULTILINE),
    "blockedThread": re.compile(r'\brunBlocking\b|\bThread\s*\.\s*sleep\s*\('),
    "unscopedCoroutine": re.compile(r'\bGlobalScope\b'),
}


@dataclass(frozen=True)
class FunctionFacts:
    name: str
    key: str
    line: int
    lines: int
    composable: bool
    complexity: int
    parameters: int


def block_after(masked, index):
    """Return the offset of the '{' that directly follows a keyword and its condition, or None."""
    match = NON_SPACE.search(masked, index)
    if match and match[0] == "(":
        match = NON_SPACE.search(masked, skip_balanced(masked, match.start(), "(", ")"))
    return match.start() if match and match[0] == "{" else None


def complexity(masked, start, end, pairs, skipped=()):
    """Cognitive complexity of masked[start:end]: a decision costs one, plus one for each decision around it.

    `else`, `else if` and each run of one logical operator cost one flat. `else ->` and the branches of a `when`
    are free: the `when` itself was counted. A decision only surrounds others when it has braces. Ranges in
    skipped, the named functions inside this one, are left out because they are measured on their own.
    """
    score, around, operator, free_ifs, loop_ends = 0, [], None, set(), set()
    for match in DECISION.finditer(masked, start, end):
        position, word = match.start(), match["word"]
        if any(first <= position < last for first, last in skipped):
            continue
        while around and around[-1] <= position:
            around.pop()
        if match["operator"]:
            score += match[0] != operator
            operator = match[0]
            continue
        operator = None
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
        block = block_after(masked, match.end())
        if block is None:
            continue
        closing = pairs.get(block, end)
        around.append(closing)
        if word == "do":
            condition = NON_SPACE.search(masked, closing + 1)
            if condition:
                loop_ends.add(condition.start())
    return score


def split_signature(signature):
    """Split `Receiver.name(types)` into the name and the number of types; the receiver may have parentheses too."""
    depth = 0
    for index in range(len(signature) - 1, -1, -1):
        depth += {")": 1, "(": -1}.get(signature[index], 0)
        if depth == 0:
            return signature[:index].rpartition(".")[2], len(split_top_level(signature[index + 1:-1]))
    return signature, 0


def functions(masked):
    pairs, parsed = match_braces(masked), list(parse(masked))
    found = []
    for index, (function, signature, _, body, end) in enumerate(parsed):
        inner = [(start, last + 1) for _, _, start, _, last in takewhile(lambda one: one[2] <= end, parsed[index + 1:])]
        name, parameters = split_signature(signature)
        found.append(FunctionFacts(name, function.key, function.line, function.lines, function.composable,
                                   complexity(masked, body, end + 1, pairs, inner), parameters))
    return found


def constructors(masked):
    """Return [(class name, line, parameter count)] of the primary constructors that take collaborators."""
    found = []
    for match in CLASS.finditer(masked):
        if DATA_CARRIER.search(masked, max(0, match.start() - 60), match.start()):
            continue
        index = match.end()
        if masked[index:index + 1] == "<":
            index = skip_balanced(masked, index, "<", ">")
        opening = CONSTRUCTOR.match(masked, index)
        if opening:
            close = skip_balanced(masked, opening.end() - 1, "(", ")")
            found.append((match["name"], masked.count("\n", 0, match.start()) + 1,
                          len(split_top_level(masked[opening.end():close - 1]))))
    return found


def risks(masked):
    return {name: sum(1 for _ in pattern.finditer(masked)) for name, pattern in RISKS.items()}


def code(masked):
    """Return [(line number, line without spaces)] of the lines that say something; imports do not count."""
    return [(number, SPACE.sub("", line)) for number, line in enumerate(masked.split("\n"), 1)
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
