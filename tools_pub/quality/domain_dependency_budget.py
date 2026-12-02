"""Keep the domain dependency allowlist from growing without a written reason per new entry."""

import argparse
import json
from pathlib import Path
import sys

from domain_dependencies import domain_entries, load_domains
from quality_config import json_parts


CONFIG_DIRECTORY = Path("config/quality/domain-dependencies")
BUDGET = Path("config/quality/domain-dependency-budget.json")


def load_budget(path):
    budget = json.loads(path.read_text(encoding="utf-8"))
    if not isinstance(budget, dict) or not all(
        isinstance(domains, dict) and all(isinstance(count, int) and count > 0 for count in domains.values())
        for domains in budget.values()
    ):
        raise ValueError(f"{path.name}: expected {{config file: {{domain: positive count}}}}")
    return budget


def check(root, tighten=False):
    """Return (errors, notices, totals); entries without reasons may only shrink below the recorded budget."""
    directory = root / CONFIG_DIRECTORY
    load_domains(directory)
    budget = load_budget(root / BUDGET)
    errors, notices, tightened = [], [], {}
    totals = {"entries": 0, "reasoned": 0, "budget": sum(sum(domains.values()) for domains in budget.values())}
    present = set()
    for file, domains in json_parts(directory):
        recorded = budget.get(file.name, {})
        for domain in domains:
            name = domain["name"]
            present.add((file.name, name))
            entries = domain_entries(domain)
            reasons = domain.get("reasons", {})
            unexplained = sum(entry not in reasons for entry in entries)
            allowed = recorded.get(name, 0)
            totals["entries"] += len(entries)
            totals["reasoned"] += len(entries) - unexplained
            if unexplained > allowed:
                errors.append(f"{file.name} {name}: {unexplained} entries without a reason exceed the budget "
                              f"{allowed}; explain each new entry under \"reasons\" in that domain")
            elif unexplained < allowed:
                notices.append(f"{file.name} {name}: budget {allowed} can shrink to {unexplained}")
            if min(unexplained, allowed):
                tightened.setdefault(file.name, {})[name] = min(unexplained, allowed)
    for file_name, domains in budget.items():
        for name in domains:
            if (file_name, name) not in present:
                notices.append(f"{file_name} {name}: budget has no matching domain")
    if tighten:
        output = {file: dict(sorted(domains.items())) for file, domains in sorted(tightened.items())}
        (root / BUDGET).write_text(json.dumps(output, indent=2) + "\n", encoding="utf-8")
    return errors, notices, totals


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument("--tighten", action="store_true", help="lower budgets to the current counts; never raises one")
    args = parser.parse_args()
    try:
        errors, notices, totals = check(args.root, args.tighten)
    except (OSError, ValueError) as error:
        print(f"Domain dependency budget inputs invalid: {error}", file=sys.stderr)
        return 2
    print(f"Domain dependency allowlist: {totals['entries']} entries, {totals['reasoned']} with reasons, "
          f"budget {totals['budget']} without reasons")
    if notices and not args.tighten:
        print("Entries were removed; tighten the budget with "
              "python3 -B tools_pub/quality/domain_dependency_budget.py --tighten")
        for notice in notices:
            print(f"  {notice}")
    for error in errors:
        print(error, file=sys.stderr)
    return int(bool(errors))


if __name__ == "__main__":
    sys.exit(main())
