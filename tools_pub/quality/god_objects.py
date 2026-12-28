"""Ratchet the state and extension surface of known god objects so they can only shrink."""

import argparse
from dataclasses import dataclass, fields
import json
from pathlib import Path
import re
import sys

from function_length import mask


CONFIG = Path("config/quality/god-objects.json")
SOURCE_GLOBS = ("app/src/main/**/*.kt", "modules/**/src/main/**/*.kt")
MODIFIERS = r'(?:(?:public|private|internal|protected|override|open|final|abstract|lateinit|const)\s+)*'
ANNOTATIONS = r'(?:@[\w.:]+(?:\([^()\n]*\))?\s+)*'
PROPERTY = re.compile(rf'^\s*{ANNOTATIONS}(?P<modifiers>{MODIFIERS})(?P<kind>var|val)\s+(?P<name>[A-Za-z_]\w*)')
# 非私有 val 若直接暴露可变容器，任何调用方都能改写状态，按可变状态计
MUTABLE_HOLDER = re.compile(
    r'\b(?:Mutable(?:State|Shared)Flow|MutableList|MutableMap|MutableSet|mutable(?:List|Map|Set)Of|'
    r'Concurrent(?:HashMap|LinkedQueue)|Atomic(?:Reference|Long|Integer|Boolean)|LruCache|Channel)\b'
)
ANNOTATION = r'@[\w.:]+(?:\((?:[^()]|\([^()]*\))*\))?'
CONSTRUCTOR_KEYWORD = rf'(?:{ANNOTATION}\s*)*(?:(?:public|private|internal|protected)\s+)*constructor\b'
# 声明头可以跨行：上一行以 , : . by where 结尾，或下一行以 : , { . ( < where by 或主构造函数开头时仍属于同一个声明；
# 单独的注解不算，它可能属于下一个声明
LINE_CONTINUES = re.compile(r'(?:[,:.]|\b(?:by|where))\s*$')
HEADER_CONTINUES = re.compile(rf'\s*(?:[:,{{.(<]|(?:where|by)\b|{CONSTRUCTOR_KEYWORD})')
# 主构造函数里直接声明的 var 和类体里的 var 一样是实例状态，挪进构造函数不能绕过预算
PRIMARY_CONSTRUCTOR = re.compile(rf'\s*(?:{CONSTRUCTOR_KEYWORD}\s*)?\(')
CONSTRUCTOR_VAR = re.compile(
    rf'\s*(?:{ANNOTATION}\s+)*(?:(?:public|private|internal|protected|override|open|final)\s+)*var\s+[A-Za-z_]'
)
METRICS = ("mutableProperties", "exposedMutableState", "extensionFiles", "extensionMembers", "lines")


@dataclass(frozen=True)
class Measurement:
    mutableProperties: int
    exposedMutableState: int
    extensionFiles: int
    extensionMembers: int
    lines: int


def scan_header(masked, start):
    """Return (offset, has_body): the declaration's '{', or where its header ends when it has no body."""
    parentheses = angles = 0
    for index in range(start, len(masked)):
        char = masked[index]
        if char == "(":
            parentheses += 1
        elif char == ")":
            parentheses -= 1
        elif parentheses:
            continue
        elif char == "<":
            angles += 1
        elif char == ">" and angles and masked[index - 1] != "-":
            # 函数类型上界里的 -> 不是类型参数的结束
            angles -= 1
        elif char == "{":
            return index, True
        elif char in ";}":
            return index, False
        elif char == "\n" and not (angles or LINE_CONTINUES.search(masked, start, index)
                                   or HEADER_CONTINUES.match(masked, index + 1)):
            # 声明头在这一行结束，后面的 { 属于下一个声明
            return index, False
    return len(masked), False


def body_open(masked, start):
    """Return the offset of the declaration's '{', skipping a constructor's default lambdas, or None without a body."""
    offset, has_body = scan_header(masked, start)
    return offset if has_body else None


def find_declaration(masked, name):
    """Return the top-level `object`/`class` declaration of the name, else the first one, else None.

    A nested class of the same name inside another declaration is a different type.
    """
    first = None
    for match in re.finditer(rf'\b(?P<kind>object|class)\s+{re.escape(name)}\b', masked):
        line_start = masked.rfind("\n", 0, match.start()) + 1
        if not masked[line_start].isspace():
            return match
        first = first or match
    return first


def skip_type_parameters(header):
    """Return the offset just after the header's leading type parameter list, or 0 without one."""
    start = len(header) - len(header.lstrip())
    if not header.startswith("<", start):
        return 0
    depth = 0
    for index in range(start, len(header)):
        if header[index] == "<":
            depth += 1
        elif header[index] == ">" and header[index - 1] != "-":
            # 函数类型上界里的 -> 不是类型参数的结束
            depth -= 1
            if depth == 0:
                return index + 1
    return len(header)


def constructor_vars(masked, name):
    """Count `var` parameters of the class's primary constructor; supertype arguments are not parameters."""
    declaration = find_declaration(masked, name)
    if declaration is None or declaration["kind"] != "class":
        return 0
    header = masked[declaration.end():scan_header(masked, declaration.end())[0]]
    opening = PRIMARY_CONSTRUCTOR.match(header, skip_type_parameters(header))
    if opening is None:
        return 0
    depth, segment_start, segments = 0, opening.end(), []
    for index in range(opening.end() - 1, len(header)):
        char = header[index]
        if char in "([{":
            depth += 1
        elif char in ")]}":
            depth -= 1
            if depth == 0:
                segments.append(header[segment_start:index])
                break
        elif char == "," and depth == 1:
            segments.append(header[segment_start:index])
            segment_start = index + 1
    return sum(1 for segment in segments if CONSTRUCTOR_VAR.match(segment))


def object_body(masked, name):
    """Return (start, end) offsets of the object's or class's braces, or None when it is not declared.

    A declaration without a body yields an empty range, so it has no members instead of borrowing the next body.
    """
    declaration = find_declaration(masked, name)
    if declaration is None:
        return None
    opening = body_open(masked, declaration.end())
    if opening is None:
        return declaration.end(), declaration.end()
    depth = 0
    for index in range(opening, len(masked)):
        if masked[index] == "{":
            depth += 1
        elif masked[index] == "}":
            depth -= 1
            if depth == 0:
                return opening, index
    raise ValueError(f"object {name} has unbalanced braces")


def member_lines(masked, start, end):
    """Yield (masked line, offset) for lines that start directly inside the object body.

    Lines inside parentheses belong to a nested declaration's constructor or to a call, not to the body.
    """
    depth = parentheses = 0
    line_start, at_line_start = start + 1, True
    for index in range(start + 1, end):
        char = masked[index]
        if char == "\n":
            line_start, at_line_start = index + 1, True
            continue
        if at_line_start and not char.isspace():
            at_line_start = False
            if depth == 0 and parentheses == 0:
                line_end = masked.find("\n", index)
                yield masked[line_start:end if line_end < 0 else min(line_end, end)], line_start
        if char == "{":
            depth += 1
        elif char == "}":
            depth -= 1
        elif char == "(":
            parentheses += 1
        elif char == ")":
            parentheses -= 1


def declaration_text(masked, offset):
    """Return the declaration line, plus the next line when the initializer wraps after '='."""
    first_end = masked.find("\n", offset)
    first_end = len(masked) if first_end < 0 else first_end
    if not masked[offset:first_end].rstrip().endswith("="):
        return masked[offset:first_end]
    second_end = masked.find("\n", first_end + 1)
    return masked[offset:len(masked) if second_end < 0 else second_end]


def count_state(text, name):
    return count_masked_state(mask(text), name)


def count_masked_state(masked, name):
    body = object_body(masked, name)
    if body is None:
        raise ValueError(f"object or class {name} not found")
    mutable = exposed = 0
    for line, offset in member_lines(masked, *body):
        match = PROPERTY.match(line)
        if match is None:
            continue
        modifiers = match["modifiers"].split()
        if match["kind"] == "var":
            mutable += 1
        elif "private" not in modifiers and "const" not in modifiers:
            if MUTABLE_HOLDER.search(declaration_text(masked, offset)):
                exposed += 1
    return mutable + constructor_vars(masked, name), exposed


def extension_pattern(name):
    return re.compile(rf'\b(?:fun|val|var)\s+(?:<[^>\n]*>\s*)?{re.escape(name)}\s*\.\s*[`A-Za-z_]')


def source_files(root):
    seen = set()
    for pattern in SOURCE_GLOBS:
        for path in root.glob(pattern):
            relative = path.relative_to(root).as_posix()
            if "/build/" in f"/{relative}" or relative in seen:
                continue
            seen.add(relative)
            yield relative, path


def measure(root, config):
    sources = {relative: mask(path.read_text(encoding="utf-8")) for relative, path in source_files(root)}
    result = {}
    for name, entry in config.items():
        path = root / entry["path"]
        text = path.read_text(encoding="utf-8")
        mutable, exposed = count_state(text, name)
        pattern = extension_pattern(name)
        counts = [len(pattern.findall(masked)) for masked in sources.values()]
        result[name] = Measurement(
            mutableProperties=mutable,
            exposedMutableState=exposed,
            extensionFiles=sum(1 for count in counts if count),
            extensionMembers=sum(counts),
            lines=text.count("\n") + (0 if text.endswith("\n") else 1),
        )
    return result


def load_config(root):
    config = json.loads((root / CONFIG).read_text(encoding="utf-8"))
    if not isinstance(config, dict) or not config:
        raise ValueError(f"{CONFIG}: expected {{object name: {{path, budget}}}}")
    for name, entry in config.items():
        budget = entry.get("budget") if isinstance(entry, dict) else None
        if (not isinstance(entry, dict) or set(entry) != {"path", "budget"} or not isinstance(entry["path"], str)
                or not isinstance(budget, dict) or set(budget) != set(METRICS)
                or not all(isinstance(value, int) and value >= 0 for value in budget.values())):
            raise ValueError(f"{CONFIG} {name}: needs a path and a budget with {', '.join(METRICS)}")
    return config


def check(root, tighten=False):
    """Return (errors, notices, measurements); a metric above its budget fails, below it can be tightened."""
    config = load_config(root)
    measurements = measure(root, config)
    errors, notices = [], []
    for name, entry in config.items():
        current = measurements[name]
        for metric in METRICS:
            value, allowed = getattr(current, metric), entry["budget"][metric]
            if value > allowed:
                errors.append(f"{name}.{metric} grew to {value}, budget {allowed}")
            elif value < allowed:
                notices.append(f"{name}.{metric} shrank to {value}, budget {allowed}")
                if tighten:
                    entry["budget"][metric] = value
    if tighten:
        (root / CONFIG).write_text(json.dumps(config, indent=2) + "\n", encoding="utf-8")
    return errors, notices, measurements


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument("--tighten", action="store_true", help="lower budgets to the current values; never raises one")
    args = parser.parse_args()
    try:
        errors, notices, measurements = check(args.root, args.tighten)
    except (OSError, ValueError) as error:
        print(f"God object budget inputs invalid: {error}", file=sys.stderr)
        return 2
    for name, current in measurements.items():
        print(f"{name}: " + ", ".join(f"{field.name}={getattr(current, field.name)}" for field in fields(current)))
    if notices and not args.tighten:
        print("Budgets can shrink; run python3 -B tools_pub/quality/god_objects.py --tighten")
        for notice in notices:
            print(f"  {notice}")
    for error in errors:
        print(error, file=sys.stderr)
    if errors:
        print("Move new state into an owner class and new behavior into its methods; "
              "see docs/architecture/README.md.", file=sys.stderr)
        return 1
    print("God object budget: passed")
    return 0


if __name__ == "__main__":
    sys.exit(main())
