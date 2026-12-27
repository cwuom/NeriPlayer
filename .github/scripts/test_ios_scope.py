from contextlib import redirect_stderr, redirect_stdout
import importlib.util
import io
from pathlib import Path
import re
import subprocess
import tempfile
import unittest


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

    def needed(self, base=None, branch=None):
        output = io.StringIO()
        with redirect_stdout(output), redirect_stderr(io.StringIO()):
            self.assertEqual(0, ios_scope.main(
                ["--base", self.base if base is None else base, *(["--branch", branch] if branch else [])], self.root))
        return output.getvalue()

    def test_android_only_changes_do_not_need_an_iphone_build(self):
        self.write("app/src/main/java/Screen.kt", "two")
        self.write(ANDROID, "two")
        self.commit()
        self.assertEqual("needed=false\n", self.needed())

    def test_every_input_of_the_ios_build_needs_one(self):
        for path in (SHARED, LISTED, "ios/app/NeriPlayer/App.swift", "modules/mod/src/main/cpp/engine.c",
                     "np-submodule/NeriPlayer-Core", "np-submodule/accompanist-lyrics-core", ".github/workflows/ios_ipa.yml",
                     ".github/actions/ios-ipa/action.yml",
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

    def test_without_a_commit_to_compare_with_the_app_is_built(self):
        for base in ("", "0" * 40, "f" * 40):
            with self.subTest(base):
                self.assertEqual("needed=true\n", self.needed(base))

    def test_parts_only_android_or_apple_tests_use_do_not_need_a_build(self):
        self.write("ios/lan/shared-tests.txt", "modules/lan/src/test/java/**/*.kt\n")
        base = self.commit()
        for path in ("np-submodule/miuix", "np-submodule/accompanist-lyrics-ui", "modules/lan/src/test/java/lan/RoomTest.kt"):
            self.write(path, "two")
        self.commit()
        self.assertEqual("needed=false\n", self.needed(base))

    def test_a_newer_push_builds_the_changes_of_an_older_one(self):
        self.git("remote", "add", "origin", str(self.root))
        self.git("branch", "-M", "master")
        self.write(SHARED, "two")
        older = self.commit()
        self.assertEqual("needed=true\n", self.needed(branch="refs/heads/master"))
        self.write("app/src/main/java/Screen.kt", "two")
        self.commit()
        self.git("checkout", "-q", older)
        # 新提交和 iOS 无关，它自己不会构建，所以旧的这次不能让
        self.assertEqual("needed=true\n", self.needed(branch="refs/heads/master"))
        self.git("checkout", "-q", "master")
        self.write(SHARED, "three")
        self.commit()
        self.git("checkout", "-q", older)
        self.assertEqual("needed=false\n", self.needed(branch="refs/heads/master"))
        self.assertEqual("needed=true\n", self.needed(branch="refs/heads/gone"))

    def test_a_pull_request_with_a_newer_commit_leaves_the_build_to_it(self):
        self.git("remote", "add", "origin", str(self.root))
        self.git("branch", "-M", "master")
        self.git("checkout", "-qb", "change")
        self.write(SHARED, "two")
        head = self.commit()
        self.git("checkout", "-q", "master")
        self.git("merge", "-q", "--no-ff", "-m", "merge", "change")
        self.git("update-ref", "refs/pull/7/head", head)
        self.assertEqual("needed=true\n", self.needed("HEAD^1", "refs/pull/7/head"))
        self.git("update-ref", "refs/pull/7/head", self.base)
        self.assertEqual("needed=false\n", self.needed("HEAD^1", "refs/pull/7/head"))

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
            text = (ROOT / ".github/workflows" / name).read_text(encoding="utf-8").partition("\npermissions:")[0]
            for event in ("push", "pull_request"):
                section = re.split(r"\n  (?=\w)", text.partition(f"\n  {event}:")[2])[0]
                started = [ios_scope.pattern(one) for one in re.findall(r"- '([^']+)'", section)]
                missed = [path for path in [*used, *extra, f".github/workflows/{name}"]
                          if not any(one.fullmatch(path) for one in started)]
                self.assertEqual([], missed[:5], (name, event))


if __name__ == "__main__":
    unittest.main()
