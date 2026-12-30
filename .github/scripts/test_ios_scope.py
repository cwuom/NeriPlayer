from contextlib import redirect_stderr, redirect_stdout
import functools
import importlib.util
import io
import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest
from unittest.mock import patch


SCRIPT = Path(__file__).with_name("ios_scope.py")
ROOT = SCRIPT.parents[2]
spec = importlib.util.spec_from_file_location("ios_scope", SCRIPT)
ios_scope = importlib.util.module_from_spec(spec)
spec.loader.exec_module(ios_scope)

SHARED = "modules/lan/src/main/java/lan/Room.kt"
ANDROID = "modules/lan/src/main/java/lan/AndroidRoom.kt"
LISTED = "modules/model/src/main/java/model/Song.kt"


class IosScopeTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.git("init", "-q")
        for path in (SHARED, ANDROID, LISTED, "app/src/main/java/Screen.kt"):
            self.write(path, "one")
        self.write("ios/core/shared-sources.txt", f"# shared\n{LISTED}\n")
        self.write("ios/lan/shared-sources.txt", f"modules/lan/src/main/java/**/*.kt\n!{ANDROID}\n")
        self.base = self.commit()

    def git(self, *arguments):
        return subprocess.run(["git", "-c", "user.name=t", "-c", "user.email=t@example.invalid", "-c", "commit.gpgsign=false", *arguments],
                              cwd=self.root, check=True, capture_output=True, text=True).stdout.strip()

    def write(self, path, text):
        (self.root / path).parent.mkdir(parents=True, exist_ok=True)
        (self.root / path).write_text(text)

    def commit(self):
        self.git("add", "-A")
        self.git("commit", "-qm", "change")
        return self.git("rev-parse", "HEAD")

    def needed(self, base=None, newest=""):
        output, summary = io.StringIO(), self.root / ".git/summary"
        summary.write_text("")
        with redirect_stdout(output), redirect_stderr(io.StringIO()), patch.dict(os.environ, GITHUB_STEP_SUMMARY=str(summary)):
            self.assertEqual(0, ios_scope.main(["--base", self.base if base is None else base, "--newest", newest], self.root))
        self.assertEqual("needed=false" in output.getvalue(), "no files to download" in summary.read_text())
        return output.getvalue()

    def push(self, *paths):
        """One commit per path on top of a commit that changes a shared file; HEAD goes back to that one."""
        self.write(SHARED, "two")
        first = self.commit()
        for path in paths:
            self.write(path, f"{path} later")
            self.commit()
        self.git("branch", "-f", "tip")
        self.git("reset", "-q", "--hard", first)

    def test_android_only_changes_do_not_need_an_iphone_build(self):
        self.write("app/src/main/java/Screen.kt", "two")
        self.write(ANDROID, "two")
        self.commit()
        self.assertEqual("needed=false\n", self.needed())

    def test_every_input_of_the_ios_build_needs_one(self):
        for path in (SHARED, LISTED, "ios/app/NeriPlayer/App.swift", "modules/mod/src/main/cpp/engine.c",
                     "np-submodule/NeriPlayer-Core", "np-submodule/accompanist-lyrics-core", ".github/workflows/ios_ipa.yml",
                     ".github/actions/ios-ipa/action.yml", "ios/core/src/appleTest/kotlin/ShaderTest.kt",
                     ".github/scripts/ios_ipa.py", ".github/scripts/release_artifacts.py", ".gitmodules"):
            with self.subTest(path):
                self.git("reset", "-q", "--hard", self.base)
                self.write(path, "two")
                self.write("app/src/main/java/Screen.kt", "two")
                self.commit()
                self.assertEqual("needed=true\n", self.needed())

    def test_a_shared_file_that_moves_away_or_is_deleted_counts(self):
        self.git("mv", LISTED, "modules/model/src/main/java/model/Track.kt")
        self.commit()
        self.assertEqual("needed=true\n", self.needed())
        self.git("reset", "-q", "--hard", self.base)
        self.git("rm", "-q", SHARED)
        self.commit()
        self.assertEqual("needed=true\n", self.needed())

    def test_every_commit_of_a_push_is_looked_at(self):
        self.write(LISTED, "two")
        self.commit()
        self.write("app/src/main/java/Screen.kt", "two")
        self.commit()
        self.assertEqual("needed=true\n", self.needed())

    def test_a_later_commit_that_changes_the_app_is_built_instead(self):
        self.push("app/src/main/java/Screen.kt", LISTED, ANDROID)
        self.assertEqual("needed=false\n", self.needed(newest="tip"))

    def test_a_later_change_that_is_taken_back_still_counts(self):
        self.push(LISTED)
        self.git("checkout", "-q", "tip")
        self.git("revert", "--no-edit", "HEAD")
        self.git("branch", "-f", "reverted")
        self.git("checkout", "-q", "HEAD~2")
        self.assertEqual("needed=false\n", self.needed(newest="reverted"))

    def test_later_commits_that_start_no_build_leave_it_to_this_one(self):
        self.push("app/src/main/java/Screen.kt", ANDROID, ".github/workflows/ios_ipa.yml")
        for newest in ("tip", "HEAD", "", "gone"):
            with self.subTest(newest):
                self.assertEqual("needed=true\n", self.needed(newest=newest))

    def test_without_a_commit_to_compare_with_the_app_is_built(self):
        for base in ("", "0" * 40, "f" * 40):
            with self.subTest(base):
                self.assertEqual("needed=true\n", self.needed(base))

    def test_parts_neither_workflow_uses_do_not_need_a_build(self):
        self.write("ios/lan/shared-tests.txt", "modules/lan/src/test/java/**/*.kt\n")
        base = self.commit()
        for path in ("np-submodule/miuix", "np-submodule/accompanist-lyrics-ui", "np-submodule/NeriPlayer-LTW",
                     "modules/lan/src/test/java/lan/RoomTest.kt", "ios/README.md", "ios/README_EN.md", "ios/tools/room.mjs",
                     "ios/lan/shared-tests.txt", "ios/mods/src/appleTest/kotlin/ScriptTest.kt", "ios/app/NeriPlayerTests/AppTests.swift"):
            self.write(path, "two")
        self.commit()
        self.assertEqual("needed=false\n", self.needed(base))

    def test_a_missing_list_builds_the_app(self):
        self.git("rm", "-qr", "ios")
        base = self.commit()
        self.write("app/src/main/java/Screen.kt", "two")
        self.commit()
        self.assertEqual("needed=true\n", self.needed(base))

    def test_patterns_mean_the_same_as_in_gradle(self):
        for text, matching, others in (
            ("a/*.kt", ["a/B.kt"], ["a/b/C.kt", "a/B.java"]),
            ("a/**/*.kt", ["a/B.kt", "a/b/c/D.kt"], ["b/a/B.kt"]),
            ("a/Room*.kt", ["a/Room.kt", "a/RoomList.kt"], ["a/TheRoom.kt"]),
            ("a/**", ["a/b", "a/b/c"], ["ab/c"]),
        ):
            for path in matching:
                self.assertTrue(ios_scope.pattern(text).fullmatch(path), (text, path))
            for path in others:
                self.assertFalse(ios_scope.pattern(text).fullmatch(path), (text, path))


class RealListsTest(unittest.TestCase):
    def test_every_entry_of_the_real_lists_names_a_file(self):
        files = subprocess.run(["git", "ls-files", "modules", "app"], cwd=ROOT, check=True, capture_output=True,
                               text=True).stdout.splitlines()
        for path in ROOT.glob("ios/*/shared-*.txt"):
            for line in map(str.strip, path.read_text(encoding="utf-8").splitlines()):
                # 子模块在 Git 里只有一个条目，换了版本就算变了；排除项多写了不影响判断
                if not line or line.startswith(("#", "!", "np-submodule/")):
                    continue
                one = ios_scope.pattern(line)
                self.assertTrue(any(one.fullmatch(path) for path in files), line)

    def test_what_the_build_files_read_outside_ios_is_covered(self):
        outside = set()
        for path in subprocess.run(["git", "ls-files", "ios"], cwd=ROOT, check=True, capture_output=True, text=True).stdout.splitlines():
            if path.endswith(("build.gradle.kts", "settings.gradle.kts")):
                outside.update(re.findall(r'"\.\./((?:modules|app|np-submodule|gradle|config)/[^"]*)"', (ROOT / path).read_text()))
        self.assertIn("modules/mod/src/main/cpp", outside)
        for path in outside:
            self.assertIsNotNone(ios_scope.first_used(ROOT, [f"{path}/file"]), path)

    def test_the_workflows_start_for_everything_the_script_looks_for(self):
        files = subprocess.run(["git", "ls-files"], cwd=ROOT, check=True, capture_output=True, text=True).stdout.splitlines()
        used = [path for path in files if not path.startswith(".github/") and ios_scope.first_used(ROOT, [path])]
        self.assertGreater(len(used), 500)
        helpers = {f".github/scripts/{name}" for name in (
            "ios_scope.py", "retry_on_network_failure.py", "maven-central-mirror.init.gradle")}
        own = {"ios_core.yml": helpers, "ios_ipa.yml": helpers | {
            ".github/scripts/ios_ipa.py", ".github/scripts/release_artifacts.py", ".github/actions/ios-ipa/action.yml"}}
        for name, extra in own.items():
            for event in ("push", "pull_request"):
                missed = [path for path in [*used, *extra, f".github/workflows/{name}"] if not self.starts(name, event, path)]
                self.assertEqual([], missed[:5], (name, event))

    def test_these_tests_run_when_only_ios_changes(self):
        # android_ci.yml 跳过只改 iOS 的 PR，清单错了要在 PR 上就发现，不能等合并后
        for path in ("ios/core/build.gradle.kts", "ios/core/shared-sources.txt", ".github/workflows/ios_core.yml"):
            self.assertTrue(self.starts("automation_checks.yml", "pull_request", path), path)

    def starts(self, workflow, event, path):
        return any(one.fullmatch(path) for one in self.paths(workflow, event))

    @staticmethod
    @functools.cache
    def paths(workflow, event):
        text = (ROOT / ".github/workflows" / workflow).read_text(encoding="utf-8").partition("\npermissions:")[0]
        section = re.split(r"\n  (?=\w)", text.partition(f"\n  {event}:")[2])[0]
        return [ios_scope.pattern(one) for one in re.findall(r"- '([^']+)'", section)]


if __name__ == "__main__":
    unittest.main()
