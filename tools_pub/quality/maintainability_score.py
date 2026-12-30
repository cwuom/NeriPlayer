"""Score how easy the code base is to change in several dimensions, and ratchet each one so none can get worse.

Every dimension is 0-100 and has a floor of its own, so progress in one cannot hide a loss in another. A dimension
is the average of its measures; the total is the weighted average of the dimensions and only sums them up.

- size
  - fileSize: share of production Kotlin lines in files of at most `fileLines` lines.
  - functionSize: share of function lines in functions within the limits of function-length.json.
- complexity
  - functionComplexity: share of function lines in functions of at most `functionComplexity` cognitive complexity.
- coupling
  - godObjects: share of the reference's god object coupling that is gone: extension members, `var` properties and
    non-private mutable holders of every object in god-objects.json.
  - internalReach: share of the reference's explicit references from other production files to non-public properties
    and nested types of registered `object` singletons (`Manager.internalOwner`) that are gone. Calls to the
    object's functions are its API and do not count; reaching into its fields and owners does. The object's own
    file and its `<Name>*Port.kt` / `<Name>*Wiring.kt` adapter files form its composition root and do not count.
    A top-level property or function that only returns such a member (`val cancellation get() = Manager.cancellation`)
    is a service locator that hides the dependency from both readers and this count, so it fails the check outright.
  - globalState: share of the top-level `object` singletons that hold no `var` and expose no mutable holder.
  - parameterLists: share of all function parameters that sit in functions with at most `parameters` of them.
  - classDependencies: share of all constructor parameters that are within the first `classDependencies` of their
    class. Unlike parameterLists it moves with every single dependency that a crowded class loses. Classes that only
    carry data do not count.
- duplication
  - copiedCode: how far the share of code lines repeated elsewhere (`copiedLines` or more in a row) stays below
    `copiedShare` percent, where it scores 0.
- testability
  - testIsolation: share of the reference's reflective lookups of non-public members in tests that are gone.
  - checkedLogic: share of function lines outside Composables in files that the CRAP gate (crap-scope) watches.
- safety
  - riskyConstructs: how far the constructs in code_metrics.RISKS per 1000 code lines stay below
    `risksPerThousandLines`, where they score 0.
"""

import argparse
from dataclasses import dataclass, field
import json
import math
from pathlib import Path
import re
import sys

import code_metrics
import function_length
import god_objects
import quality_config
import reflection_budget
from function_length import mask


CONFIG = Path("config/quality/maintainability.json")
CRAP_SCOPE = Path("config/quality/crap-scope")
MEASURES = {
    "size": ("fileSize", "functionSize"),
    "complexity": ("functionComplexity",),
    "coupling": ("godObjects", "internalReach", "globalState", "parameterLists", "classDependencies"),
    "duplication": ("copiedCode",),
    "testability": ("testIsolation", "checkedLogic"),
    "safety": ("riskyConstructs",),
}
LIMITS = ("fileLines", "functionComplexity", "parameters", "classDependencies", "copiedLines", "copiedShare",
          "risksPerThousandLines")
REFERENCES = ("godObjectCoupling", "internalReach", "testReflection")
DECLARATION = re.compile(
    r'^\s*(?:@[\w.:]+(?:\([^()\n]*\))?\s+)*(?P<modifiers>(?:(?:public|private|internal|protected|override|open|'
    r'final|abstract|lateinit|const|suspend|inline|data|sealed|enum|inner|annotation|value)\s+)*)'
    r'(?P<kind>fun\s+interface|fun|val|var|class|object|interface|typealias)\s+(?:<[^>\n]*>\s*)?'
    r'(?P<name>[A-Za-z_]\w*)'
)

SINGLETON = re.compile(r'^(?:@[\w.:]+(?:\([^()\n]*\))?\s+)*(?:(?:public|private|internal|data)\s+)*object\s+(?P<name>[A-Za-z_]\w*)', re.MULTILINE)

# 顶层声明（不缩进）只返回某个注册对象的成员：服务定位器，把依赖藏在别名后面
REEXPORT = re.compile(
    r'^(?:(?:public|internal|private)\s+)?(?:val\s+(?P<property>[A-Za-z_]\w*)(?:\s*:\s*[^=\n]+?)?\s*(?:get\(\)\s*)?'
    r'|fun\s+(?P<function>[A-Za-z_]\w*)\s*\(\s*\)(?:\s*:\s*[^=\n]+?)?\s*)'
    r'=\s*(?P<owner>[A-Za-z_]\w*)\s*\.\s*(?P<member>[A-Za-z_]\w*)\s*;?\s*$',
    re.MULTILINE,
)


@dataclass
class Tally:
    """What one file, one module or all of them add up to."""
    lines: int = 0
    linesInSmallFiles: int = 0
    functionLines: int = 0
    functionLinesWithinSize: int = 0
    functionLinesWithinComplexity: int = 0
    logicLines: int = 0
    checkedLogicLines: int = 0
    parameters: int = 0
    parametersInShortLists: int = 0
    dependencies: int = 0
    dependenciesWithinLimit: int = 0
    singletons: int = 0
    singletonsWithoutState: int = 0
    codeLines: int = 0
    copiedLines: int = 0
    risks: int = 0

    def __iadd__(self, other):
        for name, value in vars(other).items():
            setattr(self, name, getattr(self, name) + value)
        return self


@dataclass
class Signals:
    """The debt counted against the reference, the tallies per file, and the offenders behind the numbers."""
    godObjectCoupling: int = 0
    internalReach: int = 0
    testReflection: int = 0
    files: dict = field(default_factory=dict)
    offenders: dict = field(default_factory=dict)

    @property
    def total(self):
        total = Tally()
        for tally in self.files.values():
            total += tally
        return total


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
    return texts, {relative: mask(text, keep_template_code=True) for relative, text in texts.items()}


def watched_files(root):
    """Return a predicate over repository paths: whether the CRAP gate checks the whole file."""
    if not (root / CRAP_SCOPE).is_dir():
        return lambda path: False
    patterns = "|".join(
        re.escape(pattern).replace(r"\*\*/", "(?:.*/)?").replace(r"\*", "[^/]*")
        for pattern in quality_config.load_scope(root / CRAP_SCOPE)["source_patterns"]
    )
    inside = re.compile(rf'.*?/src/main/(?:java|kotlin)/(?:{patterns})')
    return lambda path: inside.fullmatch(path) is not None


def measure(root, limits, loaded=None):
    texts, sources = loaded or load_sources(root)
    objects = god_objects.load_config(root)
    size_limits, exempt = function_length.load_config(root)
    watched = watched_files(root)
    code = {path: code_metrics.code(masked, texts[path]) for path, masked in sources.items()}
    copied = code_metrics.copied(code, limits["copiedLines"])
    signals = Signals(
        godObjectCoupling=sum(
            current.extensionMembers + current.mutableProperties + current.exposedMutableState
            for current in god_objects.measure(root, objects).values()
        ),
        internalReach=internal_reach(sources, objects),
        testReflection=sum(reflection_budget.measure(root).values()),
        offenders={name: [] for name in ("complexity", "size", "parameters", "dependencies", "state", "copies", "risks")},
    )
    offenders = signals.offenders
    for path, masked in sources.items():
        lines, risks = line_count(texts[path]), code_metrics.risks(masked)
        tally = signals.files[path] = Tally(
            lines=lines, linesInSmallFiles=lines if lines <= limits["fileLines"] else 0,
            codeLines=len(code[path]), copiedLines=len(copied.get(path, ())), risks=sum(risks.values()),
        )
        if lines > limits["fileLines"]:
            offenders["size"].append((lines, path))
        if tally.copiedLines:
            offenders["copies"].append((tally.copiedLines, f"{path}:{min(copied[path])}"))
        if tally.risks:
            offenders["risks"].append((tally.risks, f"{path} ({', '.join(f'{k} {v}' for k, v in risks.items() if v)})"))
        for match in SINGLETON.finditer(masked):
            state = sum(god_objects.count_masked_state(masked, match["name"]))
            tally.singletons += 1
            tally.singletonsWithoutState += not state
            if state:
                offenders["state"].append((state, f"{path}: {match['name']}"))
        for function in code_metrics.functions(masked):
            place = f"{path}:{function.line}: {function.name}"
            if not function.composable:
                tally.logicLines += function.ownLines
                tally.checkedLogicLines += function.ownLines if watched(path) else 0
            if function_length.exempted(path, function.key, exempt):
                continue
            tally.functionLines += function.ownLines
            if function.lines <= size_limits["composable" if function.composable else "default"]:
                tally.functionLinesWithinSize += function.ownLines
            else:
                offenders["size"].append((function.lines, place))
            if function.complexity <= limits["functionComplexity"]:
                tally.functionLinesWithinComplexity += function.ownLines
            else:
                offenders["complexity"].append((function.complexity, place))
        for name, line, count in code_metrics.parameter_lists(masked):
            tally.parameters += count
            if count <= limits["parameters"]:
                tally.parametersInShortLists += count
            else:
                offenders["parameters"].append((count, f"{path}:{line}: {name}"))
        for name, line, count in code_metrics.constructors(masked):
            tally.dependencies += count
            tally.dependenciesWithinLimit += min(count, limits["classDependencies"])
            if count > limits["classDependencies"]:
                offenders["dependencies"].append((count, f"{path}:{line}: {name}"))
    return signals


def removed_share(current, reference):
    if reference <= 0:
        return 100.0
    return max(0.0, min(100.0, 100.0 * (1 - current / reference)))


def share(part, whole):
    return 100.0 if whole <= 0 else 100.0 * part / whole


def measure_scores(tally, limits):
    """Return the measures that a single module has as well as the whole repository."""
    copied = 100.0 - share(tally.codeLines - tally.copiedLines, tally.codeLines)
    risks = 1000 * tally.risks / tally.codeLines if tally.codeLines else 0
    return {
        "fileSize": share(tally.linesInSmallFiles, tally.lines),
        "functionSize": share(tally.functionLinesWithinSize, tally.functionLines),
        "functionComplexity": share(tally.functionLinesWithinComplexity, tally.functionLines),
        "globalState": share(tally.singletonsWithoutState, tally.singletons),
        "parameterLists": share(tally.parametersInShortLists, tally.parameters),
        "classDependencies": share(tally.dependenciesWithinLimit, tally.dependencies),
        "copiedCode": removed_share(copied, limits["copiedShare"]),
        "checkedLogic": share(tally.checkedLogicLines, tally.logicLines),
        "riskyConstructs": removed_share(risks, limits["risksPerThousandLines"]),
    }


def dimension_scores(signals, config):
    """Return ({dimension: score}, {measure: score})."""
    reference = config["reference"]
    measures = {
        "godObjects": removed_share(signals.godObjectCoupling, reference["godObjectCoupling"]),
        "internalReach": removed_share(signals.internalReach, reference["internalReach"]),
        "testIsolation": removed_share(signals.testReflection, reference["testReflection"]),
        **measure_scores(signals.total, config["limits"]),
    }
    return {name: sum(measures[one] for one in parts) / len(parts) for name, parts in MEASURES.items()}, measures


def overall(scores, dimensions):
    return (sum(scores[name] * entry["weight"] for name, entry in dimensions.items())
            / sum(entry["weight"] for entry in dimensions.values()))


def title(name):
    return name[0].upper() + name[1:]


def load_config(root):
    config = json.loads((root / CONFIG).read_text(encoding="utf-8"))

    def number(value):
        # 1e309 会读成无穷大，那样容差就拦不住任何下降；true 在 Python 里也算整数 1，会把下限悄悄变成 1
        return type(value) in (int, float) and 0 <= value < math.inf

    def positive(values, names):
        return (isinstance(values, dict) and set(values) == set(names)
                and all(number(value) and value > 0 for value in values.values()))

    dimensions, reference = config.get("dimensions"), config.get("reference")
    if (not isinstance(dimensions, dict) or set(dimensions) != set(MEASURES)
            or not all(isinstance(entry, dict) and set(entry) == {"weight", "floor"}
                       and number(entry["weight"]) and entry["weight"] > 0 and number(entry["floor"])
                       for entry in dimensions.values())
            or not positive(config.get("limits"), LIMITS)
            or type(config["limits"]["copiedLines"]) is not int
            or not isinstance(reference, dict) or set(reference) != set(REFERENCES)
            or not all(type(value) is int and value >= 0 for value in reference.values())
            or not all(number(config.get(key)) for key in ("target", "tolerance"))):
        raise ValueError(f"{CONFIG}: needs a weight and a floor for {', '.join(MEASURES)}, limits for "
                         f"{', '.join(LIMITS)}, reference counts for {', '.join(REFERENCES)}, a tolerance and a target")
    return config


@dataclass
class Result:
    errors: list
    notices: list
    signals: Signals
    scores: dict
    measures: dict
    total: float


def check(root, tighten=False):
    """Score every dimension; one that falls more than the tolerance below its floor is an error.

    With tighten, floors rise to the current scores, but only when there is no error.
    """
    config = load_config(root)
    loaded = load_sources(root)
    signals = measure(root, config["limits"], loaded)
    scores, measures = dimension_scores(signals, config)
    errors = [f"{found}; inject the owner through a constructor or read the member where it is used"
              for found in re_exports(loaded[1], god_objects.load_config(root))]
    notices = []
    for name, entry in config["dimensions"].items():
        score, floor = round(scores[name], 2), entry["floor"]
        # 报错里不带当前分数，PR 与基线跌破同一下限时消息相同，quality_ratchets.py 才能按“基线已有”处理
        if score < floor - config["tolerance"]:
            errors.append(f"{title(name)} score fell more than {config['tolerance']:.2f} below the floor {floor:.2f}")
        elif score > floor:
            notices.append(f"{title(name)} score {score:.2f} is above the floor {floor:.2f}")
            if tighten:
                entry["floor"] = score
    if tighten and notices and not errors:
        (root / CONFIG).write_text(json.dumps(config, indent=2) + "\n", encoding="utf-8")
    return Result(errors, notices, signals, scores, measures, round(overall(scores, config["dimensions"]), 2))


def module_of(path):
    if path.startswith("app/"):
        return ":app"
    return ":" + path.split("/src/", 1)[0].replace("modules/", "", 1).replace("/", ":")


def module_rows(signals, limits):
    """Return [(module, lines, {measure: score})], the largest module first."""
    modules = {}
    for path, tally in signals.files.items():
        total = modules.setdefault(module_of(path), Tally())
        total += tally
    return sorted(((name, tally.lines, measure_scores(tally, limits)) for name, tally in modules.items()),
                  key=lambda row: -row[1])


def markdown(result, config):
    """Return the scores as Markdown tables, for the summary page of a CI run."""
    lines = [f"### Maintainability: {result.total:.2f} (target {config['target']})", "",
             "| Dimension | Score | Floor | Weight | Measures |", "| --- | ---: | ---: | ---: | --- |"]
    for name, entry in config["dimensions"].items():
        parts = ", ".join(f"{one} {result.measures[one]:.1f}" for one in MEASURES[name])
        lines.append(f"| {name} | {result.scores[name]:.2f} | {entry['floor']:.2f} | {entry['weight']} | {parts} |")
    rows = module_rows(result.signals, config["limits"])
    lines += ["", "| Module | Lines | " + " | ".join(rows[0][2]) + " |", "| --- | ---: |" + " ---: |" * len(rows[0][2])]
    lines += [f"| {name} | {count} | " + " | ".join(f"{value:.1f}" for value in values.values()) + " |"
              for name, count, values in rows]
    return "\n".join(lines) + "\n"


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument("--tighten", action="store_true",
                        help="raise every floor to its current score; never lowers one, changes nothing on failure")
    parser.add_argument("--worst", type=int, metavar="N", help="also list the N worst places behind every measure")
    parser.add_argument("--markdown", type=Path, metavar="FILE", help="also append the scores to FILE as Markdown")
    args = parser.parse_args(argv)
    try:
        result = check(args.root, args.tighten)
        config = load_config(args.root)
    except (OSError, ValueError) as error:
        print(f"Maintainability score inputs invalid: {error}", file=sys.stderr)
        return 2
    print(", ".join(f"{name}={getattr(result.signals, name)}" for name in REFERENCES))
    print(", ".join(f"{name}={value}" for name, value in vars(result.signals.total).items()))
    print(", ".join(f"{name}={value:.1f}" for name, value in result.measures.items()))
    for name, entry in config["dimensions"].items():
        print(f"{title(name)} score: {result.scores[name]:.2f} (floor {entry['floor']:.2f})")
    print(f"Maintainability score: {result.total:.2f} (target {config['target']})")
    for name, found in result.signals.offenders.items() if args.worst else ():
        print(f"Worst {name}, {min(args.worst, len(found))} of {len(found)}:")
        for count, place in sorted(found, key=lambda one: (-one[0], one[1]))[:args.worst]:
            print(f"  {count:>5}  {place}")
    if args.markdown:
        try:
            with args.markdown.open("a", encoding="utf-8") as output:
                output.write(markdown(result, config))
        except OSError as error:
            # 报告只给人看，写不进去不影响评分的结论；也不能写到 stderr，那里每一行都算一条违规
            print(f"Could not write the Markdown report: {error}")
    if result.notices and not args.tighten:
        print("Floors can rise; run python3 -B tools_pub/quality/maintainability_score.py --tighten")
        for notice in result.notices:
            print(f"  {notice}")
    for error in result.errors:
        print(error, file=sys.stderr)
    if result.errors:
        print("Run python3 -B tools_pub/quality/maintainability_score.py --worst 20 to see where the points are lost; "
              "see docs/architecture/maintainability.md.", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
