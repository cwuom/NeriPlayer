import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

from domain_dependency_budget import check


SCRIPT = Path(__file__).with_name("domain_dependency_budget.py")


def domain(name, allowed, bridges=None, reasons=None):
    value = {
        "name": name, "package": f"sample.{name}.", "allowed_classes": allowed,
        "bridges": bridges or {}, "descriptor_only": [],
    }
    if reasons is not None:
        value["reasons"] = reasons
    return value


class DomainDependencyBudgetTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.configs = self.root / "config/quality/domain-dependencies"
        self.configs.mkdir(parents=True)
        self.budget = self.root / "config/quality/domain-dependency-budget.json"
        self.write_budget({"lib.json": {"alpha": 3}})

    def write_domains(self, *domains, file="lib.json"):
        (self.configs / file).write_text(json.dumps(list(domains)))

    def write_budget(self, budget):
        self.budget.write_text(json.dumps(budget))

    def test_counts_bridge_owners_and_members_within_budget(self):
        self.write_domains(domain("alpha", ["java.lang.*"], {"sample.Host": ["Methodref run:()V"]}))
        errors, notices, totals = check(self.root)
        self.assertEqual(([], []), (errors, notices))
        self.assertEqual({"entries": 3, "reasoned": 0, "budget": 3}, totals)

    def test_new_entry_without_reason_fails(self):
        self.write_domains(domain("alpha", ["java.lang.*", "java.util.*", "kotlin.*", "java.io.*"]))
        errors, _, _ = check(self.root)
        self.assertEqual(1, len(errors))
        self.assertIn("4 entries without a reason exceed the budget 3", errors[0])

    def test_new_domain_starts_with_zero_budget(self):
        self.write_domains(domain("alpha", ["java.lang.*"]), domain("beta", ["java.io.*"]))
        errors, _, _ = check(self.root)
        self.assertEqual(["lib.json beta: 1 entries without a reason exceed the budget 0; "
                          "explain each new entry under \"reasons\" in that domain"], errors)

    def test_new_entry_with_reason_passes_and_is_counted(self):
        self.write_domains(domain("alpha", ["java.lang.*", "java.util.*", "kotlin.*", "java.io.*"],
                                  reasons={"java.io.*": "Reads the cached manifest stream."}))
        errors, notices, totals = check(self.root)
        self.assertEqual(([], []), (errors, notices))
        self.assertEqual(1, totals["reasoned"])

    def test_reasons_must_name_existing_entries_and_carry_text(self):
        for reasons in ({"java.io.*": "Removed entry"}, {"java.lang.*": " "}):
            with self.subTest(reasons=reasons):
                self.write_domains(domain("alpha", ["java.lang.*"], reasons=reasons))
                with self.assertRaises(ValueError):
                    check(self.root)

    def test_removed_entries_prompt_tightening_and_tighten_never_raises(self):
        self.write_budget({"lib.json": {"alpha": 3, "gone": 2}})
        self.write_domains(domain("alpha", ["java.lang.*"]), domain("beta", ["java.io.*"]))
        errors, notices, _ = check(self.root, tighten=True)
        self.assertEqual(1, len(errors))
        self.assertEqual(2, len(notices))
        self.assertEqual({"lib.json": {"alpha": 1}}, json.loads(self.budget.read_text()))

    def test_budget_follows_the_split_file(self):
        self.write_domains(domain("alpha", ["java.lang.*"]), file="other.json")
        errors, notices, _ = check(self.root)
        self.assertEqual(1, len(errors))
        self.assertIn("lib.json alpha: budget has no matching domain", notices)

    def test_command_exit_codes(self):
        self.write_domains(domain("alpha", ["java.lang.*", "java.util.*", "kotlin.*", "java.io.*"]))
        command = [sys.executable, str(SCRIPT), "--root", str(self.root)]
        self.assertEqual(1, subprocess.run(command, capture_output=True).returncode)
        self.budget.write_text(json.dumps({"lib.json": {"alpha": 0}}))
        self.assertEqual(2, subprocess.run(command, capture_output=True).returncode)


if __name__ == "__main__":
    unittest.main()
