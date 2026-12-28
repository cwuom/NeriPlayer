"""Ratchet Kotlin function length in owned library and app main sources."""

import argparse
from bisect import bisect_right
from dataclasses import dataclass
from fnmatch import fnmatchcase
import json
from pathlib import Path
import re
import sys


CONFIG = Path("config/quality/function-length.json")
BASELINE_DIRECTORY = Path("config/quality/function-length-baseline")
CODE_TOKEN = re.compile(r'//|/\*|"""|"|\'|`|[{}]')
STRING_TOKEN = re.compile(r'\\|"|\$\{|\n')
RAW_STRING_TOKEN = re.compile(r'"""|\$\{')
BLOCK_COMMENT_TOKEN = re.compile(r'/\*|\*/')
FUN = re.compile(r'\bfun\b')
SCOPE = re.compile(r'(?<!::)\b(class|interface|object)\b')
IDENTIFIER = re.compile(r'\s*(`[^`\n]*`|[A-Za-z_]\w*)')
ANNOTATION = r'@(?:\w+:)?[\w.]+(?:\((?:[^()]|\([^()]*\))*\))?'
MODIFIER = (r'(?:public|private|internal|protected|override|open|final|abstract|suspend|inline|'
            r'operator|infix|tailrec|external|actual|expect)\b')
DECLARATION_PREFIX = re.compile(rf'\s*(?:(?:{ANNOTATION}|{MODIFIER})\s*)*')
COMPOSABLE = re.compile(r'@(?:[\w.]+\.)?Composable\b')
LINE_CONTINUES = re.compile(r'(?:[-+*/%=,.(\[&|?:!]|->|\b(?:as|is|in|else))\s*$')
NEXT_LINE_CONTINUES = re.compile(
    r'(?:\.|\?\.|\?:|&&|\|\||[-+*/%:]|=(?!=)|->|(?:else|catch|finally|as|is|in|!is|!in)\b)'
)
HEADER_CONTINUES = re.compile(r'(?:[{:,]|=(?!=)|where\b)')
CONDITION = re.compile(r'\bif\s*\(')
ANONYMOUS_OBJECT = re.compile(r'\s*[:{]')
RECEIVER_DOT = re.compile(r'\s*\.')
NON_SPACE = re.compile(r'\S')
# 遮住 ${ 和 } 的字符。它算空白，不会像下划线那样和旁边的标识符连成一个词；又和空格不同，认得出模板的边界
TEMPLATE_EDGE = "\x1f"


@dataclass(frozen=True)
class Function:
    key: str
    line: int
    lines: int
    composable: bool


def dollars_before(text, offset):
    """Count the `$` characters directly before offset."""
    count = 0
    while count < offset and text[offset - count - 1] == "$":
        count += 1
    return count


def mask(text, keep_template_code=False, templates=True):
    """Blank comments and string contents so braces and keywords only come from code; keep newlines.

    By default code inside string templates is blanked too; keep_template_code leaves it visible while
    string contents and comments stay blanked and the template delimiters become TEMPLATE_EDGE.
    templates=False treats ${...} as plain string text, as in Java.
    """
    out, stack, index, size = [], [["code", 0]], 0, len(text)

    def emit(segment, hidden):
        out.append(re.sub(r'[^\n]', "_", segment) if hidden else segment)

    while index < size:
        frame, nested = stack[-1], len(stack) > 1
        hide = nested and not keep_template_code
        if frame[0] == "code":
            match = CODE_TOKEN.search(text, index)
            if match is None:
                emit(text[index:], hide)
                break
            emit(text[index:match.start()], hide)
            token, index = match[0], match.end()
            if token == "//":
                end = text.find("\n", index)
                end = size if end < 0 else end
                out.append(" " * (end - match.start()))
                index = end
            elif token == "/*":
                level = 1
                while level:
                    inner = BLOCK_COMMENT_TOKEN.search(text, index)
                    if inner is None:
                        index = size
                        break
                    level += 1 if inner[0] == "/*" else -1
                    index = inner.end()
                out.append(re.sub(r'[^\n]', " ", text[match.start():index]))
            elif token in ('"""', '"'):
                emit(token, hide)
                # $$"..." 这类多美元字符串要连续这么多个 $ 才开始插值
                stack.append(["raw" if len(token) == 3 else "string", max(1, dollars_before(text, match.start()))])
            elif token == "'":
                cursor = index + 2 if text[index:index + 1] == "\\" else index + 1
                end = text.find("'", cursor)
                if end < 0 or "\n" in text[index:end]:
                    emit(token, hide)
                else:
                    emit("'", hide)
                    emit(text[index:end], True)
                    emit("'", hide)
                    index = end + 1
            elif token == "`":
                end = text.find("`", index)
                if end < 0 or "\n" in text[index:end]:
                    emit(token, hide)
                else:
                    emit("`" + re.sub(r'[(){}\[\]<>]', "_", text[index:end]) + "`", hide)
                    index = end + 1
            elif token == "{":
                frame[1] += 1
                emit(token, hide)
            elif nested and frame[1] == 0:
                stack.pop()
                out.append(TEMPLATE_EDGE if keep_template_code else "_")
            else:
                frame[1] -= 1
                emit(token, hide)
        else:
            pattern = STRING_TOKEN if frame[0] == "string" else RAW_STRING_TOKEN
            match = pattern.search(text, index)
            if match is None:
                emit(text[index:], True)
                break
            emit(text[index:match.start()], True)
            token, index = match[0], match.end()
            if token == "\\":
                emit(text[match.start():index + 1], True)
                index += 1
            elif token == "${":
                if templates and dollars_before(text, match.start()) + 1 >= frame[1]:
                    out.append(TEMPLATE_EDGE * 2 if keep_template_code else "__")
                    stack.append(["code", 0])
                else:
                    emit(token, True)
            elif token == "\n":
                # 普通字符串不会跨行，遇到换行说明源码不完整，回到代码状态避免吞掉后续内容
                stack.pop()
                out.append(token)
            else:
                if frame[0] == "raw":
                    while text[index:index + 1] == '"':
                        index += 1
                stack.pop()
                emit(text[match.start():index], len(stack) > 1 and not keep_template_code)
    return "".join(out)


def next_significant(masked, index):
    match = NON_SPACE.search(masked, index)
    return masked[match.start():match.start() + 8] if match else ""


def find_body(masked, start, expression):
    """Return (kind, index) for the body that follows a declaration header."""
    depth, index, size = 0, start, len(masked)
    while index < size:
        character = masked[index]
        if character in "([":
            depth += 1
        elif character in ")]":
            if depth == 0:
                return None, index
            depth -= 1
        elif depth == 0:
            if character == "{":
                return "block", index
            if character in ";}":
                return None, index
            if (expression and character == "=" and masked[index + 1:index + 2] != "="
                    and masked[index - 1:index] not in ("=", "!", "<")):
                return "expression", index
            if character == "\n":
                line_start = masked.rfind("\n", 0, index) + 1
                current = masked[line_start:index].rstrip()
                if not (current.endswith((",", ":", "(", "->")) or not current.strip()
                        or HEADER_CONTINUES.match(next_significant(masked, index))):
                    return None, index
        index += 1
    return None, size


def expression_end(masked, start):
    depth, index, size, last = 0, start, len(masked), None
    while index < size:
        character = masked[index]
        if character in "([{":
            depth += 1
        elif character in ")]}":
            if depth == 0:
                break
            depth -= 1
        elif depth == 0 and character == ";":
            break
        elif depth == 0 and character == "\n" and last is not None:
            line_start = masked.rfind("\n", 0, index) + 1
            current = masked[line_start:index]
            if current.strip() and not LINE_CONTINUES.search(current) and not ends_with_condition(
                    current) and not NEXT_LINE_CONTINUES.match(next_significant(masked, index)):
                break
        if not character.isspace():
            last = index
        index += 1
    return start if last is None else last


def ends_with_condition(line):
    """`if (flag)` 换行后分支还在下一行：任一 `if` 的条件括号收在行尾时表达式没有结束"""
    stripped = line.rstrip()
    return any(
        skip_balanced(stripped, condition.end() - 1, "(", ")") == len(stripped)
        for condition in CONDITION.finditer(stripped)
    )


def skip_balanced(masked, index, opening, closing):
    depth = 0
    while index < len(masked):
        character = masked[index]
        if character == opening:
            depth += 1
        elif character == closing and not (closing == ">" and masked[index - 1] == "-"):
            depth -= 1
            if depth == 0:
                return index + 1
        index += 1
    return index


INTERFACE = re.compile(r'interface\b')
# 注解的参数里什么都可能有，整个跳过；其余是类型参数里不会出现的符号，类型里只有单个 &（T & Any）
TYPE_TOKEN = re.compile(rf'(?P<skipped>{ANNOTATION}|->)|[<>]|(?P<not_a_type>&&|[=|{{}};])')


def opens_type_arguments(text, index):
    """Tell whether the `<` at index has its `>` before anything no type contains; otherwise it compares."""
    depth = 0
    for match in TYPE_TOKEN.finditer(text, index):
        if match["not_a_type"]:
            return False
        if not match["skipped"]:
            depth += 1 if match[0] == "<" else -1
            if depth == 0:
                return True
    return False


def outside_brackets(text):
    """Yield (index, character) of what no bracket surrounds in a parameter list."""
    around = []
    for index, character in enumerate(text):
        if character in "([{" or character == "<" and opens_type_arguments(text, index):
            around.append(character)
        elif character in ")]}":
            while around and around.pop() == "<":
                pass
        elif character == ">" and text[index - 1:index] != "-" and around[-1:] == ["<"]:
            around.pop()
        elif not around:
            yield index, character


def split_top_level(text):
    commas = [index for index, character in outside_brackets(text) if character == ","]
    parts = [text[start:end] for start, end in zip([0, *(index + 1 for index in commas)], [*commas, len(text)])]
    return [part for part in parts if part.strip()]


def normalize_type(text):
    text = re.sub(r'\s+', " ", text).strip()
    return re.sub(r'\s*([<>,().?:\[\]*])\s*', r'\1', text)


def parameter_types(text):
    types = []
    for parameter in split_top_level(text):
        parameter = re.sub(ANNOTATION, " ", parameter)
        parameter = re.sub(r'\b(?:vararg|noinline|crossinline|val|var)\b', " ", parameter)
        colon, default = None, len(parameter)
        for index, character in outside_brackets(parameter):
            if character == ":" and colon is None:
                colon = index
            elif character == "=" and colon is not None:
                default = index
                break
        types.append(normalize_type(parameter[colon + 1:default] if colon is not None else parameter))
    return ",".join(types)


def is_composable(masked, start):
    boundary = max(masked.rfind(character, 0, start) for character in "{};")
    lines = masked[boundary + 1:start].split("\n")
    prefix = ""
    for count in range(1, min(len(lines), 12) + 1):
        candidate = "\n".join(lines[-count:])
        if DECLARATION_PREFIX.fullmatch(candidate):
            prefix = candidate
    return bool(COMPOSABLE.search(prefix))


def header(masked, start):
    """Parse `fun` at start; return (receiver, name, start and end of its parameter list) or None."""
    index = start + 3
    while index < len(masked) and masked[index].isspace():
        index += 1
    if INTERFACE.match(masked, index):
        return None
    if masked[index:index + 1] == "<":
        index = skip_balanced(masked, index, "<", ">")
    while index < len(masked) and masked[index].isspace():
        index += 1
    receiver = ""
    if masked[index:index + 1] == "(":
        end = skip_balanced(masked, index, "(", ")")
        follow = RECEIVER_DOT.match(masked, end)
        if follow is None:
            return None
        receiver, index = masked[index:end] + ".", follow.end()
    open_paren, depth = None, 0
    for cursor in range(index, len(masked)):
        character = masked[cursor]
        if character == "<":
            depth += 1
        elif character == ">" and masked[cursor - 1] != "-":
            depth -= 1
        elif character == "(" and depth == 0:
            open_paren = cursor
            break
        elif character in "{}=;\n" and depth == 0:
            return None
    if open_paren is None:
        return None
    qualified = re.sub(r'\s+', "", receiver + masked[index:open_paren])
    receiver, _, name = qualified.rpartition(".")
    if not name or not IDENTIFIER.fullmatch(name):
        return None
    return receiver, name, open_paren + 1, skip_balanced(masked, open_paren, "(", ")") - 1


def declaration(masked, start, pairs):
    """Parse `fun` at start; return (name, signature, body start, body end), or None without a body."""
    found = header(masked, start)
    if found is None:
        return None
    receiver, name, first, last = found
    kind, body = find_body(masked, last + 1, expression=True)
    if kind == "block":
        end = pairs.get(body)
        if end is None:
            return None
    elif kind == "expression":
        end = expression_end(masked, body + 1)
    else:
        return None
    signature = f"{receiver + '.' if receiver else ''}{name}({parameter_types(masked[first:last])})"
    return name, signature, body, end


def match_braces(masked):
    pairs, stack = {}, []
    for match in re.finditer(r'[{}]', masked):
        if match[0] == "{":
            stack.append(match.start())
        elif stack:
            pairs[stack.pop()] = match.start()
    return pairs


def scopes(masked, pairs):
    found = []
    for match in SCOPE.finditer(masked):
        header = match.end()
        if match[1] == "object" and ANONYMOUS_OBJECT.match(masked, header):
            companion = masked[max(0, match.start() - 32):match.start()].rstrip().endswith("companion")
            name = "Companion" if companion else "<anonymous>"
        else:
            name_match = IDENTIFIER.match(masked, header)
            if name_match is None:
                continue
            name, header = name_match[1], name_match.end()
        kind, body = find_body(masked, header, expression=False)
        if kind == "block" and body in pairs:
            found.append((body, pairs[body], name))
    return found


def parse(masked):
    """Yield (Function, signature, start, body start, body end) for every function with a body in masked source."""
    pairs = match_braces(masked)
    line_starts = [0] + [match.end() for match in re.finditer(r'\n', masked)]
    code_lines = [bool(line.strip()) for line in masked.split("\n")]
    parsed, named_scopes = [], scopes(masked, pairs)
    for match in FUN.finditer(masked):
        result = declaration(masked, match.start(), pairs)
        if result is None:
            continue
        name, signature, body, end = result
        parsed.append((match.start(), signature, body, end))
        named_scopes.append((body, end, name))
    named_scopes.sort()
    stack, scope_index, seen = [], 0, {}
    for start, signature, body, end in parsed:
        while scope_index < len(named_scopes) and named_scopes[scope_index][0] < start:
            stack.append(named_scopes[scope_index])
            scope_index += 1
        stack = [scope for scope in stack if scope[0] < start < scope[1]]
        key = ".".join([scope[2] for scope in stack] + [signature])
        seen[key] = seen.get(key, 0) + 1
        if seen[key] > 1:
            key = f"{key}#{seen[key]}"
        first, last = bisect_right(line_starts, start), bisect_right(line_starts, end)
        found = Function(key, first, sum(code_lines[first - 1:last]), is_composable(masked, start))
        yield found, signature, start, body, end


def functions(text):
    return [function for function, *_ in parse(mask(text))]


def module_slug(module):
    return module.lstrip(":").replace(":", "-")


def source_roots(root):
    registry = root / "gradle/owned-modules.txt"
    modules = [line for line in registry.read_text(encoding="utf-8").splitlines() if line.strip()]
    roots = {":app": root / "app/src/main"}
    roots.update({module: root / "modules" / module[1:].replace(":", "/") / "src/main" for module in modules})
    return roots


def load_config(root):
    config = json.loads((root / CONFIG).read_text(encoding="utf-8"))
    limits = config.get("limits", {})
    if (not isinstance(limits.get("default"), int) or not isinstance(limits.get("composable"), int)
            or limits["default"] <= 0 or limits["composable"] <= 0):
        raise ValueError(f"{CONFIG}: limits.default and limits.composable must be positive integers")
    exempt = config.get("exempt", [])
    if not isinstance(exempt, list) or not all(
        isinstance(rule, dict) and isinstance(rule.get("path"), str) and isinstance(rule.get("reason"), str)
        and rule["reason"].strip() and isinstance(rule.get("functions", []), list)
        and all(isinstance(pattern, str) and pattern for pattern in rule.get("functions", []))
        and set(rule) <= {"path", "functions", "reason"}
        for rule in exempt
    ):
        raise ValueError(f"{CONFIG}: every exempt rule needs a path glob, optional function globs and a reason")
    return limits, exempt


def exempted(relative, key, exempt):
    return any(
        fnmatchcase(relative, rule["path"])
        and any(fnmatchcase(key, pattern) for pattern in rule.get("functions") or ["*"])
        for rule in exempt
    )


def load_baseline(root, module):
    path = root / BASELINE_DIRECTORY / f"{module_slug(module)}.json"
    if not path.is_file():
        return {}
    baseline = json.loads(path.read_text(encoding="utf-8"))
    if not isinstance(baseline, dict) or not all(
        isinstance(entries, dict) and all(isinstance(lines, int) and lines > 0 for lines in entries.values())
        for entries in baseline.values()
    ):
        raise ValueError(f"{path.relative_to(root)}: expected {{file: {{function: lines}}}}")
    return baseline


def write_baseline(root, module, baseline):
    path = root / BASELINE_DIRECTORY / f"{module_slug(module)}.json"
    entries = {file: dict(sorted(functions.items())) for file, functions in sorted(baseline.items()) if functions}
    if not entries:
        if path.is_file():
            path.write_text("{}\n", encoding="utf-8")
        return
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(entries, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def scan(root, exempt):
    """Yield (module, relative path, Function) for every function that no exempt rule covers."""
    for module, source_root in source_roots(root).items():
        for language in ("java", "kotlin"):
            directory = source_root / language
            if not directory.is_dir():
                continue
            for source in sorted(directory.rglob("*.kt")):
                relative = source.relative_to(root).as_posix()
                for function in functions(source.read_text(encoding="utf-8")):
                    if not exempted(relative, function.key, exempt):
                        yield module, relative, function


def check(root, update=False):
    limits, exempt = load_config(root)
    errors, notices = [], []
    current = {}
    for module, relative, function in scan(root, exempt):
        current.setdefault(module, {}).setdefault(relative, {})[function.key] = function
    for module in source_roots(root):
        baseline = load_baseline(root, module)
        tightened = {}
        for relative, found in current.get(module, {}).items():
            for key, function in found.items():
                limit = limits["composable"] if function.composable else limits["default"]
                allowed = baseline.get(relative, {}).get(key)
                location = f"{relative}:{function.line}"
                if function.lines <= limit:
                    if allowed is not None:
                        notices.append(f"{location}: {key} is {function.lines} code lines, within {limit}; "
                                       "its baseline entry can be removed")
                    continue
                if allowed is None:
                    errors.append(f"{location}: {key} has {function.lines} code lines, limit {limit}")
                    continue
                if function.lines > allowed:
                    errors.append(f"{location}: {key} grew to {function.lines} code lines, baseline {allowed}")
                elif function.lines < allowed:
                    notices.append(f"{location}: {key} shrank to {function.lines} code lines, baseline {allowed}")
                tightened.setdefault(relative, {})[key] = min(function.lines, allowed)
        for relative, entries in baseline.items():
            for key in entries:
                if key not in current.get(module, {}).get(relative, {}):
                    notices.append(f"{relative}: baseline function {key} no longer exists")
        if update:
            write_baseline(root, module, tightened)
    return errors, notices


def percentile(values, fraction):
    ordered = sorted(values)
    return ordered[min(len(ordered) - 1, int(fraction * len(ordered)))] if ordered else 0


def stats(root):
    groups = {"all": [], "composable": [], "other": []}
    for _, _, function in scan(root, []):
        groups["all"].append(function.lines)
        groups["composable" if function.composable else "other"].append(function.lines)
    for name, values in groups.items():
        print(f"{name}: count={len(values)} p50={percentile(values, 0.5)} p90={percentile(values, 0.9)} "
              f"p95={percentile(values, 0.95)} p99={percentile(values, 0.99)} max={max(values, default=0)}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[2])
    action = parser.add_mutually_exclusive_group()
    action.add_argument("--update-baseline", action="store_true",
                        help="lower or drop baseline entries; never adds or raises one")
    action.add_argument("--stats", action="store_true", help="print the function length distribution")
    args = parser.parse_args()
    try:
        if args.stats:
            stats(args.root)
            return 0
        errors, notices = check(args.root, update=args.update_baseline)
    except (OSError, ValueError) as error:
        print(f"Function length inputs invalid: {error}", file=sys.stderr)
        return 2
    if notices and not args.update_baseline:
        print(f"{len(notices)} baseline entries can be tightened; run "
              "python3 -B tools_pub/quality/function_length.py --update-baseline")
        for notice in notices:
            print(f"  {notice}")
    for error in errors:
        print(error, file=sys.stderr)
    if errors:
        print("Split new long functions; baseline entries may only shrink.", file=sys.stderr)
        return 1
    print("Function length: passed")
    return 0


if __name__ == "__main__":
    sys.exit(main())
