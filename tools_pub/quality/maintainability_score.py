"""Score how easy the code base is to change, from measured signals, and ratchet the score so it can only rise.

The score is a weighted average of five dimensions, each 0-100:

- godObjects: share of the god object coupling recorded in the reference that is gone. Coupling is the sum of
  extension members, `var` properties and non-private mutable holders of every object in god-objects.json.
- internalReach: share of the reference's explicit references from other production files to non-public properties
  and nested types of registered `object` singletons (`Manager.internalOwner`) that are gone. Calls to the
  object's functions are its API and do not count; reaching into its fields and owners does. The object's own
  file and its `<Name>*Port.kt` / `<Name>*Wiring.kt` adapter files form its composition root and do not count.
  A top-level property or function that only returns such a member (`val cancellation get() = Manager.cancellation`)
  is a service locator that hides the dependency from both readers and this count, so it fails the check outright.
- fileSize: share of production Kotlin lines that live in files of at most `fileLineLimit` lines.
- functionSize: share of production Kotlin function lines that live in functions within the function length limits.
- testIsolation: share of the reference's reflective lookups of non-public members in tests that are gone.
"""

import argparse
from dataclasses import dataclass
import json
from pathlib import Path
import re
import sys

import function_length
import god_objects
import reflection_budget
from function_length import mask


CONFIG = Path("config/quality/maintainability.json")
DIMENSIONS = ("godObjects", "internalReach", "fileSize", "functionSize", "testIsolation")
REFERENCES = ("godObjectCoupling", "internalReach", "testReflection")
DECLARATION = re.compile(
    r'^\s*(?:@[\w.:]+(?:\([^()\n]*\))?\s+)*(?P<modifiers>(?:(?:public|private|internal|protected|override|open|'
    r'final|abstract|lateinit|const|suspend|inline|data|sealed|enum|inner|annotation|value)\s+)*)'
    r'(?P<kind>fun\s+interface|fun|val|var|class|object|interface|typealias)\s+(?:<[^>\n]*>\s*)?'
    r'(?P<name>[A-Za-z_]\w*)'
)

# 顶层声明（不缩进）只返回某个注册对象的成员：服务定位器，把依赖藏在别名后面
REEXPORT = re.compile(
    r'^(?:(?:public|internal|private)\s+)?(?:val\s+(?P<property>[A-Za-z_]\w*)(?:\s*:\s*[^=\n]+?)?\s*(?:get\(\)\s*)?'
    r'|fun\s+(?P<function>[A-Za-z_]\w*)\s*\(\s*\)(?:\s*:\s*[^=\n]+?)?\s*)'
    r'=\s*(?P<owner>[A-Za-z_]\w*)\s*\.\s*(?P<member>[A-Za-z_]\w*)\s*;?\s*$',
    re.MULTILINE,
)


@dataclass(frozen=True)
class Signals:
    godObjectCoupling: int
    internalReach: int
    lines: int
    linesInSmallFiles: int
    functionLines: int
    functionLinesWithinLimit: int
    testReflection: int


def non_public_members(masked, name):
    """Return the object's non-public properties and nested types: its state and structure, not its functions."""
    body = god_objects.object_body(masked, name)
    if body is None:
        raise ValueError(f"object or class {name} not found")
    members = set()
    for line, _ in god_objects.member_lines(masked, *body):
        match = DECLARATION.match(line)
        if (match and match["kind"] != "fun"
                and {"internal", "private", "protected"} & set(match["modifiers"].split())):
            members.add(match["name"])
    return members


def is_object(masked, name):
    return re.search(rf'\bobject\s+{re.escape(name)}\b', masked) is not None


def composition_root(relative, name, own_path):
    """The object's own file and its `<Name>*Port.kt` / `<Name>*Wiring.kt` adapters may wire its internals."""
    basename = relative.rsplit("/", 1)[-1]
    return relative == own_path or (
        basename.startswith(name) and (basename.endswith("Port.kt") or basename.endswith("Wiring.kt"))
    )


def internal_reach(sources, config):
    """Count `Name.member` references to non-public properties and nested types of registered objects."""
    total = 0
    for name, entry in config.items():
        own = sources[entry["path"]]
        if not is_object(own, name):
            continue
        members = non_public_members(own, name)
        pattern = re.compile(rf'\b{re.escape(name)}\s*\.\s*(?P<member>[A-Za-z_]\w*)')
        for relative, masked in sources.items():
            if not composition_root(relative, name, entry["path"]):
                total += sum(1 for match in pattern.finditer(masked) if match["member"] in members)
    return total


def re_exports(sources, config):
    """Return `path:line: alias re-exports Name.member` for top-level aliases of registered objects' members."""
    found = []
    for relative, masked in sorted(sources.items()):
        for match in REEXPORT.finditer(masked):
            # 行尾的 $ 只看到本行，下一行以 . 或 ?. 接着调用时表达式还没结束，不是别名
            if (match["owner"] in config
                    and function_length.expression_end(masked, match.start("owner")) < match.end("member")):
                line = masked.count("\n", 0, match.start()) + 1
                alias = match["property"] or f'{match["function"]}()'
                found.append(f'{relative}:{line}: {alias} re-exports {match["owner"]}.{match["member"]}')
    return found


def line_count(text):
    return text.count("\n") + (0 if text.endswith("\n") or not text else 1)


def load_sources(root):
    texts = {relative: path.read_text(encoding="utf-8") for relative, path in god_objects.source_files(root)}
    return texts, {relative: mask(text) for relative, text in texts.items()}


def measure(root, file_line_limit, loaded=None):
    texts, sources = loaded or load_sources(root)
    config = god_objects.load_config(root)
    coupling = sum(
        current.extensionMembers + current.mutableProperties + current.exposedMutableState
        for current in god_objects.measure(root, config).values()
    )
    sizes = [line_count(text) for text in texts.values()]
    limits, exempt = function_length.load_config(root)
    function_lines = within = 0
    for _, _, function in function_length.scan(root, exempt):
        function_lines += function.lines
        limit = limits["composable"] if function.composable else limits["default"]
        if function.lines <= limit:
            within += function.lines
    return Signals(
        godObjectCoupling=coupling,
        internalReach=internal_reach(sources, config),
        lines=sum(sizes),
        linesInSmallFiles=sum(size for size in sizes if size <= file_line_limit),
        functionLines=function_lines,
        functionLinesWithinLimit=within,
        testReflection=sum(reflection_budget.measure(root).values()),
    )


def removed_share(current, reference):
    if reference <= 0:
        return 100.0
    return max(0.0, min(100.0, 100.0 * (1 - current / reference)))


def share(part, whole):
    return 100.0 if whole <= 0 else 100.0 * part / whole


def dimension_scores(signals, reference):
    return {
        "godObjects": removed_share(signals.godObjectCoupling, reference["godObjectCoupling"]),
        "internalReach": removed_share(signals.internalReach, reference["internalReach"]),
        "fileSize": share(signals.linesInSmallFiles, signals.lines),
        "functionSize": share(signals.functionLinesWithinLimit, signals.functionLines),
        "testIsolation": removed_share(signals.testReflection, reference["testReflection"]),
    }


def overall(scores, weights):
    return sum(scores[name] * weights[name] for name in DIMENSIONS) / sum(weights.values())


def load_config(root):
    config = json.loads((root / CONFIG).read_text(encoding="utf-8"))
    weights, reference = config.get("weights"), config.get("reference")
    numbers = (int, float)
    if (not isinstance(weights, dict) or set(weights) != set(DIMENSIONS)
            or not all(isinstance(value, numbers) and value > 0 for value in weights.values())
            or not isinstance(reference, dict) or set(reference) != set(REFERENCES)
            or not all(isinstance(value, int) and value >= 0 for value in reference.values())
            or not isinstance(config.get("fileLineLimit"), int) or config["fileLineLimit"] <= 0
            or not all(isinstance(config.get(key), numbers) and config[key] >= 0
                       for key in ("floor", "target", "tolerance"))):
        raise ValueError(f"{CONFIG}: needs weights for {', '.join(DIMENSIONS)}, reference counts for "
                         f"{', '.join(REFERENCES)}, a positive fileLineLimit, a floor, a tolerance and a target")
    return config


def check(root, tighten=False):
    """Return (errors, notices, signals, scores, total); a total more than the tolerance below the floor fails."""
    config = load_config(root)
    loaded = load_sources(root)
    signals = measure(root, config["fileLineLimit"], loaded)
    scores = dimension_scores(signals, config["reference"])
    total = round(overall(scores, config["weights"]), 2)
    errors, notices = [], []
    for found in re_exports(loaded[1], god_objects.load_config(root)):
        errors.append(f"{found}; inject the owner through a constructor or read the member where it is used")
    # 报错里不带当前分数，PR 与基线跌破同一下限时消息相同，quality_ratchets.py 才能按“基线已有”处理
    if total < config["floor"] - config["tolerance"]:
        errors.append(f"Maintainability score fell more than {config['tolerance']:.2f} below the floor "
                      f"{config['floor']:.2f}")
    elif total > config["floor"]:
        notices.append(f"Maintainability score {total:.2f} is above the floor {config['floor']:.2f}")
        if tighten:
            config["floor"] = total
            (root / CONFIG).write_text(json.dumps(config, indent=2) + "\n", encoding="utf-8")
    return errors, notices, signals, scores, total


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument("--tighten", action="store_true", help="raise the floor to the current score; never lowers it")
    args = parser.parse_args()
    try:
        errors, notices, signals, scores, total = check(args.root, args.tighten)
        target = load_config(args.root)["target"]
    except (OSError, ValueError) as error:
        print(f"Maintainability score inputs invalid: {error}", file=sys.stderr)
        return 2
    print(", ".join(f"{name}={value}" for name, value in vars(signals).items()))
    print(", ".join(f"{name}={scores[name]:.1f}" for name in DIMENSIONS))
    print(f"Maintainability score: {total:.2f} (target {target})")
    if notices and not args.tighten:
        print("The floor can rise; run python3 -B tools_pub/quality/maintainability_score.py --tighten")
        for notice in notices:
            print(f"  {notice}")
    for error in errors:
        print(error, file=sys.stderr)
    if errors:
        print("Split large files and move god object behavior into owner classes; "
              "see docs/architecture/maintainability.md.", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
