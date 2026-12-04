"""Ratchet reflective lookups of non-public members in test sources so they can only shrink."""

import argparse
import json
from pathlib import Path
import re
import sys

from function_length import mask


CONFIG = Path("config/quality/test-reflection-budget.json")
SOURCE_ROOTS = ("app", "modules/**")
SOURCE_SETS = ("test", "androidTest", "testFixtures")
EXTENSIONS = ("kt", "java")
# 按名字取私有成员或枚举声明成员都会绕过可见性，字段改名后要到运行时才失败
LOOKUP = re.compile(
    r'\bgetDeclared(?:Field|Method|Constructor)s?\s*\(|'
    r'\.declared(?:Fields|Methods|Constructors|Members|MemberProperties|MemberFunctions|Functions)\b'
)


def source_files(root):
    seen = set()
    for source_root in SOURCE_ROOTS:
        for source_set in SOURCE_SETS:
            for extension in EXTENSIONS:
                for path in root.glob(f"{source_root}/src/{source_set}/**/*.{extension}"):
                    relative = path.relative_to(root).as_posix()
                    if "/build/" in f"/{relative}" or relative in seen:
                        continue
                    seen.add(relative)
                    yield relative, path


def count_lookups(text, kotlin=True):
    # Kotlin 字符串模板 ${...} 里的代码同样会执行反射，计数时保留它；Java 没有模板，${...} 只是字符串文本
    return len(LOOKUP.findall(mask(text, keep_template_code=kotlin, templates=kotlin)))


def measure(root):
    """Return {module directory: lookups} for modules whose tests use reflection."""
    counts = {}
    for relative, path in sorted(source_files(root)):
        found = count_lookups(path.read_text(encoding="utf-8"), kotlin=path.suffix == ".kt")
        if found:
            module = relative.split("/src/", 1)[0]
            counts[module] = counts.get(module, 0) + found
    return counts


def load_config(root):
    config = json.loads((root / CONFIG).read_text(encoding="utf-8"))
    if not isinstance(config, dict) or not all(
            isinstance(module, str) and isinstance(budget, int) and not isinstance(budget, bool) and budget >= 0
            for module, budget in config.items()):
        raise ValueError(f"{CONFIG}: expected {{module directory: non-negative lookup budget}}")
    return config


def check(root, tighten=False):
    """Return (errors, notices, counts); unlisted modules have a budget of 0."""
    config = load_config(root)
    counts = measure(root)
    errors, notices = [], []
    for module in sorted(set(config) | set(counts)):
        value, allowed = counts.get(module, 0), config.get(module, 0)
        if value > allowed:
            errors.append(f"{module}: {value} reflective lookups in tests, budget {allowed}")
        elif value < allowed:
            notices.append(f"{module}: {value} reflective lookups in tests, budget {allowed}")
            if tighten:
                if value:
                    config[module] = value
                else:
                    del config[module]
    if tighten:
        (root / CONFIG).write_text(json.dumps(dict(sorted(config.items())), indent=2) + "\n", encoding="utf-8")
    return errors, notices, counts


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument("--tighten", action="store_true", help="lower budgets to the current counts; never raises one")
    args = parser.parse_args()
    try:
        errors, notices, counts = check(args.root, args.tighten)
    except (OSError, UnicodeDecodeError, ValueError) as error:
        print(f"Test reflection budget inputs invalid: {error}", file=sys.stderr)
        return 2
    for module, value in sorted(counts.items()):
        print(f"{module}: {value}")
    if notices and not args.tighten:
        print("Budgets can shrink; run python3 -B tools_pub/quality/reflection_budget.py --tighten")
        for notice in notices:
            print(f"  {notice}")
    for error in errors:
        print(error, file=sys.stderr)
    if errors:
        print("Give the class a @VisibleForTesting hook (for example replaceForTest) instead of reading or "
              "writing its private members; see docs/architecture/README.md.", file=sys.stderr)
        return 1
    print("Test reflection budget: passed")
    return 0


if __name__ == "__main__":
    sys.exit(main())
