from contextlib import redirect_stdout
import io
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import behavior_evidence


CODE = "modules/local/src/main/java/Queue.kt"
TESTS = "modules/local/src/test/java/"
RESULTS = "modules/local/build/test-results/testDebugUnitTest"
VERSIONS = "gradle/libs.versions.toml"


def test_class(name, *expected):
    """A fake test: it passes when the source contains every expected text, and does not compile without `needs`."""
    lines = "\n".join(f"    @Test fun t{index}() {{ check(\"{text}\") }}" for index, text in enumerate(expected))
    return f"class {name} {{\n{lines}\n}}\n"


def helper(name, expected):
    """A fake helper that holds the assertion of the tests that call it."""
    return f'fun {name}() = check("{expected}")\n'


def calling(name, called):
    return f"class {name} {{\n    @Test fun t() {{ {called}() }}\n}}\n"


class EvidenceTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        directory = tempfile.TemporaryDirectory()
        cls.addClassCleanup(directory.cleanup)
        cls.template = Path(directory.name) / "template"
        cls.template.mkdir()
        cls("prepare").prepare(cls.template)

    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name).resolve() / "checkout"
        shutil.copytree(self.template, self.root)
        self.runs = []

    def prepare(self, root):
        self.root = root
        self.git("init", "-q", "-b", "base")
        for setting in ("commit.gpgsign=false", "gc.auto=0", "maintenance.auto=false", "core.fsync=none"):
            self.git("config", *setting.split("="))
        self.write({"gradle/owned-modules.txt": ":local\n:sync\n", ".gitignore": "build/\nout.json\n", CODE: "next = wrong\nkeep = yes\n",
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
        code = "".join((root / path).read_text(encoding="utf-8") for path in (CODE, VERSIONS) if (root / path).is_file())
        output, failed = "", False
        for module, names in selected.items():
            directory = root / "modules" / module[1:]
            sources = {path: path.read_text(encoding="utf-8") for path in sorted((directory / "src/test/java").glob("*.*"))}
            helpers = re.findall(r"helper (\w+)", "".join(sources.values()))
            broken = [path for path, text in sources.items()
                      if any(name not in code and name not in helpers for name in re.findall(r"uses (\w+)", text))
                      or any(helpers.count(name) > 1 for name in re.findall(r"helper (\w+)", text))]
            if broken:
                output += "".join(f"e: file://{path}:3:5 Unresolved reference 'x'.\n" for path in broken)
                failed = True
                continue
            reports = directory / "build/test-results/testDebugUnitTest"
            reports.mkdir(parents=True, exist_ok=True)
            shared = dict(re.findall(r'^fun (\w+)\(\) = check\("([^"]+)"\)', "\n".join(
                path.read_text(encoding="utf-8") for path in sorted(root.glob("modules/*/src/test*/java/*.kt"))), re.MULTILINE))
            for name in names:
                source = next(text.split(f"class {name} ")[1].split("\nclass ")[0] for text in sources.values() if f"class {name} " in text)
                cases = []
                for test, text, called in re.findall(r'(?:fun|void) (\w+)\(\) \{ (?:check\("([^"]+)"\)|(\w+)\(\))', source):
                    text = text or shared[called]
                    failed |= text not in code
                    problem = "" if text in code else f'<failure message="missing {text}" type="AssertionError">at x</failure>'
                    cases.append(f'<testcase classname="{name}" name="{test}">{problem}</testcase>')
                if "DyingTest" in name:
                    # 测试进程半路没了：没有报告，或者只写了一半，Gradle 报失败
                    failed = True
                    (reports / "TEST-half.xml").write_text("<testsuite><testcase", encoding="utf-8")
                    continue
                # Gradle 会缩短太长的文件名，类名只在报告里是完整的
                (reports / f"TEST-{name[:3]}-Q0O{len(name)}.xml").write_text(f"<testsuite>{''.join(cases)}</testsuite>", encoding="utf-8")
        return int(failed), output

    def base(self, files):
        """Change the version that the pull request starts from."""
        self.git("checkout", "-q", "base")
        self.write(files)
        self.commit()
        self.git("branch", "-f", "change")
        self.git("checkout", "-q", "change")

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
        self.base({TESTS + "OldTest.kt": test_class("OldTest", "keep = yes", "next = wrong")})
        files = {CODE: "next = wrong\nkeep = no\n", TESTS + "OldTest.kt":
                 test_class("OldTest", "keep = yes", "next = wrong").replace('    @Test fun t0() { check("keep = yes") }\n', "")}
        self.assertEqual((1, ["The changed tests also pass without the change", "Deleted tests that would fail now"]),
                         (lambda code, found: (code, found))(*self.judge("perf: keep less", files)))
        self.assertIn("t0: missing keep = yes", self.printed)

    def test_a_helper_that_moves_to_a_new_file_does_not_keep_the_old_tests_from_running(self):
        self.base({TESTS + "OldTest.kt": test_class("OldTest", "keep = yes") + "// helper expected\n"})
        code, found = self.judge("refactor: tidy up", {CODE: "next = wrong\nkeep = no\n", TESTS + "Helper.kt": "// helper expected\n",
                                                       TESTS + "OldTest.kt": test_class("OldTest", "keep = no")})
        self.assertEqual((1, True), (code, "Behavior that changed" in found))

    def test_a_new_test_that_needs_a_changed_helper_does_not_keep_the_old_tests_from_running(self):
        self.base({TESTS + "Helper.kt": "// helper expected\n", TESTS + "OldTest.kt": test_class("OldTest", "keep = yes") + "// uses expected\n"})
        code, found = self.judge("refactor: tidy up", {
            CODE: "next = wrong\nkeep = no\n", TESTS + "Helper.kt": "// helper replacement\n",
            TESTS + "OldTest.kt": test_class("OldTest", "keep = no") + "// uses replacement\n",
            TESTS + "NewTest.kt": test_class("NewTest", "next = wrong") + "// uses replacement\n"})
        self.assertEqual((1, True), (code, "Behavior that changed" in found))

    def test_an_old_test_that_does_not_compile_is_listed_and_the_others_still_run(self):
        self.base({CODE: "next = wrong\nkeep = yes\nfun oldName\n", TESTS + "NameTest.kt": test_class("NameTest", "keep = yes") + "// uses oldName\n"})
        code, found = self.judge("refactor: rename", {
            CODE: "next = wrong\nkeep = yes\nfun newName\n", TESTS + "NameHelper.kt": "// helper shared\n",
            TESTS + "NameTest.kt": test_class("NameTest", "keep = yes") + "// uses newName uses shared\n",
            TESTS + "OldTest.kt": test_class("OldTest", "keep = yes", "next = wrong")})
        self.assertEqual((0, True), (code, "The old tests could not all be compared" in found))
        self.assertIn("NameTest.kt", self.printed)
        self.assertEqual({":local": ["OldTest"]}, self.runs[-1])

    def test_failures_count_although_another_module_does_not_compile(self):
        other = "modules/sync/src/test/java/"
        self.base({CODE: "next = wrong\nkeep = yes\nfun oldName\n", other + "Helper.kt": "// uses oldName\n",
                   other + "SyncTest.kt": test_class("SyncTest", "keep = yes")})
        code, found = self.judge("refactor: tidy up", {
            CODE: "next = wrong\nkeep = no\n", TESTS + "OldTest.kt": test_class("OldTest", "keep = no"),
            other + "SyncTest.kt": test_class("SyncTest", "keep = no")})
        self.assertEqual(1, code)
        self.assertEqual(["The old tests could not all be compared", "Behavior that changed"], found[-2:])

    def test_a_deleted_test_is_found_by_its_class_and_not_by_its_file(self):
        self.base({TESTS + "OldTest.kt": None, TESTS + "Checks.kt": test_class("QueueTest", "keep = yes")})
        self.assertEqual((1, ["Deleted tests that would fail now"]),
                         self.judge("feat: keep less", {CODE: "next = wrong\nkeep = no\n", TESTS + "Checks.kt": None}))

    def test_a_test_with_the_name_of_a_deleted_one_is_not_taken_for_it(self):
        self.base({TESTS + "OldTest.kt": test_class("OldTest", "next = wrong") + test_class("KeepTest", "keep = yes")})
        code, found = self.judge("feat: keep less", {CODE: "next = wrong\nkeep = no\n", TESTS + "OldTest.kt": test_class("KeepTest", "keep = no")})
        self.assertEqual((0, ["Covered", "Behavior that changed"]), (code, found))

    def test_a_deleted_test_is_not_mistaken_for_one_of_another_module(self):
        other = "modules/sync/src/test/java/"
        self.base({TESTS + "OldTest.kt": test_class("SameTest", "next = wrong"), other + "SameTest.kt": test_class("SameTest", "keep = yes")})
        code, found = self.judge("feat: keep less", {CODE: "next = wrong\nkeep = no\n", TESTS + "OldTest.kt": None,
                                                     other + "SameTest.kt": test_class("SameTest", "keep = no")})
        self.assertEqual((0, ["Covered", "Behavior that changed"]), (code, found))

    def test_a_deleted_test_is_not_excused_by_one_of_another_module(self):
        other = "modules/sync/src/test/java/"
        self.base({TESTS + "OldTest.kt": test_class("SameTest", "keep = yes"), other + "SameTest.kt": test_class("SameTest", "next = ")})
        code, found = self.judge("feat: keep less", {CODE: "next = wrong\nkeep = no\n", TESTS + "OldTest.kt": None,
                                                     other + "SameTest.kt": test_class("SameTest", "next = wrong")})
        self.assertEqual((1, True), (code, "Deleted tests that would fail now" in found))

    def test_a_deleted_java_test_is_found_too(self):
        java = "class JavaTest {\n    @Test\n    public void keeps() { check(\"keep = yes\"); }\n%s}\n"
        self.base({TESTS + "JavaTest.java": java % "    @Test public void next() throws Exception { }\n"})
        code, found = self.judge("feat: keep less", {CODE: "next = wrong\nkeep = no\n", TESTS + "JavaTest.java": (
            "class JavaTest {\n    @Test public void next() throws Exception { }\n}\n")})
        self.assertEqual((1, True), (code, "Deleted tests that would fail now" in found))

    def test_the_tests_that_use_a_changed_helper_are_compared(self):
        self.base({TESTS + "Helper.kt": helper("expectSong", "keep = yes"), TESTS + "OldTest.kt": calling("OldTest", "expectSong")})
        self.assertEqual((1, ["Covered", "Behavior that changed"]), self.judge("refactor: tidy up", {
            CODE: "next = wrong\nkeep = no\n", TESTS + "Helper.kt": helper("expectSong", "keep = no")}))

    def test_a_fix_is_not_covered_by_a_helper_whose_tests_also_pass_without_it(self):
        self.base({TESTS + "Helper.kt": helper("expectSong", "keep = yes"), TESTS + "OldTest.kt": calling("OldTest", "expectSong")})
        self.assertEqual((1, ["The changed tests also pass without the change"]), self.judge("fix: next song", {
            CODE: "next = right\nkeep = yes\n", TESTS + "Helper.kt": helper("expectSong", "keep = yes") + "// same\n"}))

    def test_helpers_reach_tests_through_other_helpers_and_other_modules(self):
        fixture = "modules/local/src/testFixtures/java/Fixture.kt"
        self.base({fixture: helper("expectSong", "keep = yes"), TESTS + "OldTest.kt": calling("OldTest", "expectSong"),
                   "modules/sync/build.gradle.kts": 'testImplementation(testFixtures(project(":local")))\n',
                   "modules/sync/src/test/java/Wrapper.kt": "// expectSong\nclass Wrapper\n",
                   "modules/sync/src/test/java/SyncTest.kt": calling("SyncTest", "expectSong"),
                   "modules/sync/src/test/java/WrapperTest.kt": test_class("WrapperTest", "keep = ") + "// Wrapper\n",
                   "modules/sync/src/test/java/PlainTest.kt": test_class("PlainTest", "keep = ")})
        self.write({CODE: "next = wrong\nkeep = no\n", fixture: helper("expectSong", "keep = no")})
        self.assertEqual((1, ["Covered", "Behavior that changed"]), self.judge("refactor: tidy up", {}))
        self.assertEqual({":local": ["OldTest"], ":sync": ["SyncTest", "WrapperTest"]}, self.runs[0])

    def test_the_tests_that_read_a_changed_test_file_are_compared(self):
        songs = "modules/local/src/test/resources/songs.json"
        self.base({songs: "[]\n", TESTS + "OldTest.kt": test_class("OldTest", "keep = yes") + '// read("songs.json")\n'})
        self.judge("feat: more songs", {CODE: "next = right\nkeep = yes\n", songs: "[1]\n"})
        self.assertEqual([{":local": ["OldTest"]}] * 2, self.runs)

    def test_a_helper_that_does_not_fit_the_other_code_leaves_its_tests_out(self):
        self.base({TESTS + "Helper.kt": helper("expectSong", "keep = yes"), TESTS + "OldTest.kt": calling("OldTest", "expectSong")})
        code, found = self.judge("fix: next song", {
            CODE: "next = right\nkeep = yes\nfun newName\n", TESTS + "Helper.kt": helper("expectSong", "next = right") + "// uses newName\n"})
        self.assertEqual((0, ["Not provable with these tests"]), (code, found))
        self.assertIn("Helper.kt", self.printed)

    def test_too_many_users_of_a_helper_are_cut_and_mentioned(self):
        self.base({TESTS + "Helper.kt": helper("expectSong", "keep = yes"),
                   **{TESTS + f"A{number}Test.kt": calling(f"A{number}Test", "expectSong") for number in range(3)}})
        with patch.object(behavior_evidence, "HELPER_LIMIT", 2):
            code, found = self.judge("fix: next song", {
                CODE: "next = right\nkeep = yes\n", TESTS + "Helper.kt": helper("expectSong", "keep = yes") + "// same\n"})
        self.assertEqual((0, ["Not provable with these tests", "The old tests could not all be compared"]), (code, found))
        self.assertIn("1 more test classes use a changed test helper", self.printed)

    def failures(self, kind, frame, name="t"):
        """Read one report whose only test failed with this error at this place."""
        self.write({RESULTS + "/TEST-a.xml": f"""<testsuite><testcase classname="moe.ouom.QueueTest" name="{name}"><failure type="{kind}"
            message="moe.ouom.Gone">{kind}: moe.ouom.Gone
	at java.base/java.lang.Class.forName(Class.java:375)
	at {frame}
	at moe.ouom.QueueTest.t(QueueTest.kt:9)</failure></testcase></testsuite>"""})
        outcome = behavior_evidence.results(self.root, ["modules/local"], {"QueueTest.kt", "Reflection.kt"})
        return list(outcome.failed), outcome.unusable

    def test_missing_code_counts_as_a_failure_unless_the_test_itself_looked_it_up_by_name(self):
        name = "moe.ouom.QueueTest.t"
        for kind in ("java.lang.ClassNotFoundException", "java.lang.NoSuchMethodException", "java.lang.NoClassDefFoundError"):
            with self.subTest(kind):
                self.assertEqual(([name], []), self.failures(kind, "moe.ouom.Queue.start(Queue.kt:12)"))
                self.assertEqual(([], [name]), self.failures(kind, "moe.ouom.QueueTest.t with spaces(QueueTest.kt:8)"))
                self.assertEqual(([], [name]), self.failures(kind, "moe.ouom.ReflectionKt.open(Reflection.kt:3)"))
        self.assertEqual(([], ["moe.ouom.QueueTest.initializationError"]),
                         self.failures("java.lang.Exception", "moe.ouom.Queue.start(Queue.kt:12)", "initializationError"))

    def test_a_fix_in_a_library_version_is_measured_against_the_old_version(self):
        self.base({VERSIONS: "sound = off\n"})
        self.assertEqual((0, ["Covered"]), self.judge("fix: silent playback", {
            CODE: "next = wrong\nkeep = yes\n// uses the new version\n", VERSIONS: "sound = on\n",
            TESTS + "NewTest.kt": test_class("NewTest", "sound = on")}))

    def test_a_changed_version_does_not_excuse_a_test_that_proves_nothing(self):
        self.base({VERSIONS: "sound = off\n"})
        self.assertEqual((1, ["The changed tests also pass without the change"]), self.judge("fix: silent playback", {
            CODE: "next = right\nkeep = yes\n", VERSIONS: "sound = on\n", TESTS + "NewTest.kt": test_class("NewTest", "keep = yes")}))

    def test_a_fix_next_to_a_moved_submodule_cannot_be_judged(self):
        (self.root / "np-submodule/core").mkdir(parents=True)
        self.git("update-index", "--add", "--cacheinfo", f"160000,{self.git('rev-parse', 'HEAD').strip()},np-submodule/core")
        self.assertEqual((0, ["Not provable with these tests"]), self.judge("fix: next song", {
            CODE: "next = right\nkeep = yes\n", TESTS + "NewTest.kt": test_class("NewTest", "keep = yes")}))
        self.assertIn("np-submodule/core", self.printed)

    @unittest.skipIf(os.name == "nt", "Windows needs a special right to create links")
    def test_nothing_is_written_through_a_link(self):
        resources = "modules/local/src/test/resources/"
        self.base({resources + "data.txt": "old\n", resources + "songs/a.txt": "old\n"})
        draft = self.root / "build/draft.txt"
        self.write({"build/draft.txt": "my draft\n", "build/songs/a.txt": "my song\n", resources + "data.txt": None, resources + "songs/a.txt": None})
        (self.root / resources / "songs").rmdir()
        (self.root / resources / "data.txt").symlink_to(draft)
        (self.root / resources / "songs").symlink_to(self.root / "build/songs")
        self.judge("feat: next song", {CODE: "next = right\nkeep = yes\n", TESTS + "NewTest.kt": test_class("NewTest", "next = right")})
        self.assertEqual("my draft\n", draft.read_text(encoding="utf-8"))
        self.assertEqual("my song\n", (self.root / "build/songs/a.txt").read_text(encoding="utf-8"))
        self.assertTrue((self.root / resources / "songs").is_symlink())

    @unittest.skipIf(os.name == "nt", "Windows has no such file mode")
    def test_a_new_program_stays_executable(self):
        program = self.root / "modules/local/src/main/tool.sh"
        self.write({"modules/local/src/main/tool.sh": "true\n"})
        program.chmod(0o755)
        self.judge("fix: next song", {CODE: "next = right\nkeep = yes\n", TESTS + "NewTest.kt": test_class("NewTest", "next = right")})
        self.assertTrue(program.stat().st_mode & 0o100)

    @unittest.skipIf(os.name == "nt", "Windows needs a special right to create links")
    def test_a_link_that_git_does_not_know_is_left_alone(self):
        path = "modules/local/src/test/resources/songs/a.txt"
        self.base({path: "old\n"})
        self.write({path: None, CODE: "next = right\n"})
        self.commit()
        (self.root / path).parent.rmdir()
        self.write({"build/songs/other.txt": "mine\n"})
        (self.root / path).parent.symlink_to(self.root / "build/songs")
        with redirect_stdout(io.StringIO()) as printed:
            self.assertEqual(2, behavior_evidence.main(["--root", str(self.root), "--base", "base"], gradle=self.gradle))
        self.assertIn("songs", printed.getvalue())
        self.assertTrue((self.root / path).parent.is_symlink())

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
        songs = "modules/local/src/test/resources/songs.json"
        self.base({songs: "[]\n", TESTS + "OldTest.kt": test_class("OldTest", "keep = yes") + '// read("songs.json")\n'})
        self.write({CODE: "next = right\n", songs: "[1]\n"})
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
