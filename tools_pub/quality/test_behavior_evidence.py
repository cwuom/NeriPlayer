from contextlib import redirect_stdout
import io
import json
from pathlib import Path
import re
import subprocess
import tempfile
import unittest

import behavior_evidence


CODE = "modules/local/src/main/java/Queue.kt"
TESTS = "modules/local/src/test/java/"
RESULTS = "modules/local/build/test-results/testDebugUnitTest"


def test_class(name, *expected):
    """A fake test: it passes when the source contains every expected text, and does not compile without `needs`."""
    lines = "\n".join(f"    @Test fun t{index}() {{ check(\"{text}\") }}" for index, text in enumerate(expected))
    return f"class {name} {{\n{lines}\n}}\n"


class EvidenceTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name).resolve()
        self.runs = []
        self.git("init", "-q", "-b", "base")
        self.write({"gradle/owned-modules.txt": ":local\n", ".gitignore": "build/\nout.json\n", CODE: "next = wrong\nkeep = yes\n",
                    TESTS + "OldTest.kt": test_class("OldTest", "keep = yes")})
        self.commit()
        self.git("checkout", "-qb", "change")

    def git(self, *arguments):
        return subprocess.run(["git", "-C", str(self.root), "-c", "user.name=t", "-c", "user.email=t@example.org", *arguments],
                              check=True, capture_output=True, text=True).stdout

    def write(self, files):
        for path, text in files.items():
            target = self.root / path
            if text is None:
                target.unlink()
            else:
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_text(text, encoding="utf-8")

    def commit(self):
        self.git("add", "-A")
        self.git("commit", "-qm", "change")

    def gradle(self, root, selected, extra):
        """Stands in for Gradle: a test passes when the source of this moment contains the text it checks."""
        self.runs.append(selected)
        code = (root / CODE).read_text(encoding="utf-8")
        broken = [path for path in sorted((root / TESTS).glob("*.kt"))
                  for name in re.findall(r"uses (\w+)", path.read_text(encoding="utf-8")) if name not in code]
        if broken:
            return 1, "".join(f"e: file://{path}:3:5 Unresolved reference 'x'.\n" for path in broken)
        (root / RESULTS).mkdir(parents=True, exist_ok=True)
        failed = False
        for name in selected[":local"]:
            cases = []
            for test, text in re.findall(r'fun (\w+)\(\) \{ check\("([^"]+)"\)', (root / TESTS / f"{name}.kt").read_text(encoding="utf-8")):
                failed |= text not in code
                problem = "" if text in code else f'<failure message="missing {text}" type="AssertionError">at x</failure>'
                cases.append(f'<testcase classname="{name}" name="{test}">{problem}</testcase>')
            if "DyingTest" in name:
                # 测试进程半路没了：没有报告，Gradle 报失败
                failed = True
                continue
            # Gradle 会缩短太长的文件名，类名只在报告里是完整的
            (root / RESULTS / f"TEST-{name[:3]}-Q0O0.xml").write_text(f"<testsuite>{''.join(cases)}</testsuite>", encoding="utf-8")
        return int(failed), ""

    def judge(self, title, files):
        self.write(files)
        self.commit()
        output = self.root / "out.json"
        with redirect_stdout(io.StringIO()) as printed:
            code = behavior_evidence.main(["--root", str(self.root), "--base", "base", "--title", title, "--output", str(output)],
                                          gradle=self.gradle)
        self.assertEqual("", self.git("status", "--porcelain"), "the working tree was not put back")
        self.printed = printed.getvalue()
        return code, [finding["heading"] for finding in json.loads(output.read_text(encoding="utf-8"))]

    def test_a_fix_is_covered_when_its_test_fails_on_the_old_code(self):
        code, found = self.judge("fix: next song", {CODE: "next = right\nkeep = yes\n",
                                                    TESTS + "NewTest.kt": test_class("NewTest", "next = right")})
        self.assertEqual((0, ["Covered"]), (code, found))
        self.assertIn("- **NewTest** (1)\n  - `t0: missing next = right`", self.printed)

    def test_a_fix_whose_test_also_passes_on_the_old_code_is_stopped(self):
        files = {CODE: "next = right\nkeep = yes\n", TESTS + "NewTest.kt": test_class("NewTest", "keep = yes")}
        self.assertEqual((1, ["The changed tests also pass without the change"]), self.judge("fix: next song", files))

    def test_the_same_test_does_not_stop_a_feature(self):
        files = {CODE: "next = right\nkeep = yes\n", TESTS + "NewTest.kt": test_class("NewTest", "keep = yes")}
        self.assertEqual(0, self.judge("feat: next song", files)[0])

    def test_a_test_that_only_compiles_with_the_new_code_proves_nothing_but_does_not_fail(self):
        code, found = self.judge("fix: next song", {
            CODE: "next = right\nkeep = yes\nfun newHelper\n",
            TESTS + "NewTest.kt": test_class("NewTest", "next = right") + "// uses newHelper\n"})
        self.assertEqual((0, ["Not provable with these tests"]), (code, found))

    def test_tests_that_do_compile_still_run_next_to_one_that_does_not(self):
        code, found = self.judge("fix: next song", {
            CODE: "next = right\nkeep = yes\nfun newHelper\n",
            TESTS + "HelperTest.kt": test_class("HelperTest", "next = right") + "// uses newHelper\n",
            TESTS + "NewTest.kt": test_class("NewTest", "next = right")})
        self.assertEqual((0, ["Covered"]), (code, found))
        self.assertEqual([{":local": ["HelperTest", "NewTest"]}, {":local": ["NewTest"]}], self.runs)

    def test_a_passing_test_says_nothing_while_another_one_does_not_compile(self):
        code, found = self.judge("fix: next song", {
            CODE: "next = right\nkeep = yes\nfun newHelper\n",
            TESTS + "HelperTest.kt": test_class("HelperTest", "next = right") + "// uses newHelper\n",
            TESTS + "OldTest.kt": test_class("OldTest", "keep = yes", "keep = yes")})
        self.assertEqual((0, ["Not provable with these tests"]), (code, found))
        self.assertIn("HelperTest", self.printed)

    def test_a_refactor_that_changes_an_expected_result_is_stopped(self):
        files = {CODE: "next = wrong\nkeep = no\n", TESTS + "OldTest.kt": test_class("OldTest", "keep = no")}
        code, found = self.judge("refactor: tidy up", files)
        self.assertEqual((1, ["Covered", "Behavior that changed"]), (code, found))
        self.assertIn("A refactor must not change behavior.", self.printed)

    def test_a_feature_only_lists_the_behavior_it_changed(self):
        files = {CODE: "next = wrong\nkeep = no\n", TESTS + "OldTest.kt": test_class("OldTest", "keep = no")}
        self.assertEqual((0, ["Covered", "Behavior that changed"]), self.judge("feat: keep less", files))

    def test_deleting_a_test_that_the_change_broke_is_stopped(self):
        code, found = self.judge("feat: keep less", {CODE: "next = wrong\nkeep = no\n", TESTS + "OldTest.kt": None})
        self.assertEqual((1, ["Deleted tests that would fail now"]), (code, found))

    def test_deleting_one_test_of_a_class_is_stopped_too(self):
        self.write({TESTS + "OldTest.kt": test_class("OldTest", "keep = yes", "next = wrong")})
        self.git("checkout", "-q", "base")
        self.commit()
        self.git("branch", "-f", "change")
        self.git("checkout", "-q", "change")
        files = {CODE: "next = wrong\nkeep = no\n", TESTS + "OldTest.kt":
                 test_class("OldTest", "keep = yes", "next = wrong").replace('    @Test fun t0() { check("keep = yes") }\n', "")}
        self.assertEqual((1, ["The changed tests also pass without the change", "Deleted tests that would fail now"]),
                         (lambda code, found: (code, found))(*self.judge("perf: keep less", files)))
        self.assertIn("t0: missing keep = yes", self.printed)

    def test_a_dead_test_process_proves_nothing(self):
        files = {CODE: "next = right\nkeep = yes\n", TESTS + "NewTest.kt": test_class("NewTest", "keep = yes"),
                 TESTS + "DyingTest.kt": test_class("DyingTest", "next = right")}
        self.assertEqual((0, ["Not provable with these tests"]), self.judge("fix: next song", files))
        self.assertIn("1 test classes gave no result, for example DyingTest", self.printed)

    def test_binary_test_files_are_swapped_but_not_read(self):
        target = self.root / "modules/local/src/test/resources/base.zip"
        target.parent.mkdir(parents=True)
        target.write_bytes(bytes(range(256)))
        code, found = self.judge("fix: next song", {CODE: "next = right\nkeep = yes\n",
                                                    TESTS + "NewTest.kt": test_class("NewTest", "next = right")})
        self.assertEqual((0, ["Covered"]), (code, found))
        self.assertEqual(bytes(range(256)), target.read_bytes())

    def test_a_new_file_at_the_place_of_a_deleted_one_is_never_overwritten(self):
        self.write({CODE: None, TESTS + "NewTest.kt": test_class("NewTest", "next = right")})
        self.commit()
        self.write({CODE: "my draft\n"})
        with redirect_stdout(io.StringIO()) as printed:
            self.assertEqual(2, behavior_evidence.main(["--root", str(self.root), "--base", "base"], gradle=self.gradle))
        self.assertIn(CODE, printed.getvalue())
        self.assertEqual("my draft\n", (self.root / CODE).read_text(encoding="utf-8"))

    def test_the_plan_says_whether_there_is_something_to_compare(self):
        def plan():
            with redirect_stdout(io.StringIO()) as printed:
                self.assertEqual(0, behavior_evidence.main(["--root", str(self.root), "--base", "base", "--plan"]))
            return printed.getvalue().strip()

        self.write({CODE: "next = right\n"})
        self.commit()
        self.assertEqual("compare=false", plan())
        self.write({TESTS + "NewTest.kt": test_class("NewTest", "next = right")})
        self.commit()
        self.assertEqual("compare=true", plan())

    def test_changes_without_tests_or_without_code_need_no_run(self):
        self.assertEqual((0, []), self.judge("fix: next song", {CODE: "next = right\nkeep = yes\n"}))
        self.assertEqual([], self.runs)

    def test_uncommitted_work_is_never_touched(self):
        self.write({CODE: "unsaved work\n"})
        with redirect_stdout(io.StringIO()):
            self.assertEqual(2, behavior_evidence.main(["--root", str(self.root), "--base", "base"], gradle=self.gradle))
        self.assertEqual("unsaved work\n", (self.root / CODE).read_text(encoding="utf-8"))

    def test_the_checkout_is_put_back_when_gradle_cannot_start(self):
        def broken(*_):
            raise OSError("no such program")

        self.write({CODE: "next = right\n", TESTS + "NewTest.kt": test_class("NewTest", "next = right")})
        self.commit()
        with self.assertRaises(OSError), redirect_stdout(io.StringIO()):
            behavior_evidence.main(["--root", str(self.root), "--base", "base"], gradle=broken)
        self.assertEqual("next = right\n", (self.root / CODE).read_text(encoding="utf-8"))
        self.assertEqual("", self.git("status", "--porcelain"))


if __name__ == "__main__":
    unittest.main()
