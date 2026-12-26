"""Summarize a PIT report: which small code changes no unit test noticed."""

import argparse
from collections import Counter, defaultdict
from dataclasses import dataclass
from pathlib import Path
import sys
import xml.etree.ElementTree as ElementTree


NOTICED = {"KILLED", "TIMED_OUT", "MEMORY_ERROR"}
MISSED = {"SURVIVED", "NO_COVERAGE"}
CHANGES = {
    "BooleanFalseReturnValsMutator": "always returns false",
    "BooleanTrueReturnValsMutator": "always returns true",
    "ConditionalsBoundaryMutator": "moves the boundary (< to <=)",
    "EmptyObjectReturnValsMutator": "returns an empty value",
    "IncrementsMutator": "counts the other way",
    "InvertNegsMutator": "drops the minus sign",
    "MathMutator": "swaps the arithmetic operator",
    "NegateConditionalsMutator": "negates a condition",
    "NullReturnValsMutator": "returns null",
    "PrimitiveReturnsMutator": "returns 0",
    "VoidMethodCallMutator": "drops a call",
}


@dataclass(frozen=True)
class Mutation:
    source: str
    line: int
    change: str
    status: str
    code: str


def read(xml, source_root):
    """Keep changes that map to a line of this module's own source."""
    sources = {}
    mutations = []
    for node in ElementTree.parse(xml).getroot().iter("mutation"):
        status = node.get("status")
        if status not in NOTICED | MISSED:
            continue
        package = node.findtext("mutatedClass").rpartition(".")[0].replace(".", "/")
        source = f"{package}/{node.findtext('sourceFile')}"
        if source not in sources:
            path = source_root / source
            sources[source] = path.read_text(encoding="utf-8").splitlines() if path.is_file() else []
        line = int(node.findtext("lineNumber"))
        # 内联进来的标准库代码会映射到文件末尾之后的行号，改动它们说明不了本模块的测试
        if not 0 < line <= len(sources[source]):
            continue
        mutator = node.findtext("mutator").rpartition(".")[2]
        mutations.append(Mutation(source, line, CHANGES.get(mutator, mutator), status, sources[source][line - 1].strip()))
    return mutations


def detected(mutations):
    """Share of changes the tests noticed, rounded down so a floor is never met by rounding."""
    return 100 * sum(mutation.status in NOTICED for mutation in mutations) // len(mutations) if mutations else 0


def render(title, mutations):
    files = defaultdict(list)
    for mutation in mutations:
        files[mutation.source].append(mutation)
    missed = [mutation for mutation in mutations if mutation.status in MISSED]
    lines = [f"## Mutation testing {title}", "",
             f"The tests noticed {len(mutations) - len(missed)} of {len(mutations)} code changes ({detected(mutations)}%)."]
    if not missed:
        return "\n".join(lines) + "\n"
    lines += ["", "| File | Changes | Not noticed |", "| --- | ---: | ---: |"]
    counts = {source: sum(mutation.status in MISSED for mutation in found) for source, found in files.items()}
    ranked = [source for source, count in sorted(counts.items(), key=lambda item: (-item[1], item[0])) if count]
    lines += [f"| {source.rpartition('/')[2]} | {len(files[source])} | {counts[source]} |" for source in ranked]
    for source in ranked:
        lines += ["", f"### {source}", ""]
        repeated = Counter(mutation for mutation in files[source] if mutation.status in MISSED)
        for mutation, count in sorted(repeated.items(), key=lambda item: (item[0].line, item[0].change)):
            reason = "" if mutation.status == "SURVIVED" else ", no test runs this line"
            times = f" ({count}×)" if count > 1 else ""
            lines.append(f"- {mutation.line}: {mutation.change}{times}{reason}: `{mutation.code.replace('`', chr(39))}`")
    return "\n".join(lines) + "\n"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--xml", type=Path, required=True)
    parser.add_argument("--source-root", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--title", default="")
    parser.add_argument("--minimum-detected", type=int, default=0)
    arguments = parser.parse_args()
    mutations = read(arguments.xml, arguments.source_root)
    if not mutations:
        print("The report holds no change to this module's own source", file=sys.stderr)
        return 1
    summary = render(arguments.title, mutations)
    arguments.output.write_text(summary, encoding="utf-8")
    print(summary.split("\n### ", 1)[0].rstrip())
    print(f"Details: {arguments.output}")
    if detected(mutations) < arguments.minimum_detected:
        print(f"{arguments.title} noticed {detected(mutations)}%, below the required {arguments.minimum_detected}%", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
