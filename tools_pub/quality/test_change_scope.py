from pathlib import Path
import subprocess
import tempfile
import unittest

from change_scope import changed_files, module_of, modules, related_tests, test_classes as classes_with_tests
import quick_check


CODE = "app/src/main/java/moe/ouom/neriplayer/ui/QueueSheet.kt"
FILES = {
    "gradle/owned-modules.txt": ":local\n:network\n:native\n:playback:logic\n",
    "modules/local/build.gradle.kts": 'id("build-logic.android.module-quality")\nid("build-logic.android.sync-integration-quality")\n',
    "modules/network/build.gradle.kts": 'id("build-logic.android.feature-library")\n',
    "modules/playback/logic/build.gradle.kts": 'tasks.register("verifyCrap")\n',
    "modules/local/src/test/java/LocalTest.kt": "class LocalTest {\n    @Test fun a() { assertTrue(b) }\n}\n",
    "modules/network/src/test/java/NetTest.kt": "class NetTest {\n    @Test fun a() { assertTrue(b) }\n}\n",
    "modules/playback/logic/src/test/java/LogicTest.kt": "class LogicTest {\n    @Test fun a() { assertTrue(b) }\n}\n",
    "modules/native/src/main/cpp/sink.cpp": "int a;\n",
    CODE: "package moe.ouom.neriplayer.ui\n\nfun queueSheetTitle(): String = \"\"\n",
    "app/src/test/java/moe/ouom/neriplayer/ui/QueueTitleTest.kt":
        "package moe.ouom.neriplayer.ui\n\nclass QueueTitleTest {\n    @Test\n    fun title() { assertEquals(\"\", queueSheetTitle()) }\n}\n",
    "app/src/test/java/moe/ouom/neriplayer/ui/OtherTest.kt":
        "package moe.ouom.neriplayer.ui\n\nclass OtherTest {\n    @Test\n    fun other() { assertEquals(1, one()) }\n}\n",
}


class ScopeTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        for path, text in FILES.items():
            self.write(path, text)

    def write(self, path, text):
        target = self.root / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(text, encoding="utf-8")

    def tasks(self, *paths):
        return quick_check.gradle_tasks(self.root, [(path, path) for path in paths])[0]

    def test_a_library_runs_its_own_gate_and_the_app_still_has_to_compile(self):
        self.assertEqual([":local:verifyCrap", ":local:verifySyncIntegrationCrap", ":app:compileDebugKotlin"],
                         self.tasks("modules/local/src/main/java/A.kt"))
        self.assertEqual([":network:testDebugUnitTest", ":app:compileDebugKotlin"],
                         self.tasks("modules/network/src/main/java/A.kt"))
        self.assertEqual([":playback:logic:verifyCrap", ":app:compileDebugKotlin"],
                         self.tasks("modules/playback/logic/src/test/java/LogicTest.kt"))
        self.assertEqual([":app:compileDebugKotlin"], self.tasks("modules/native/src/main/cpp/sink.cpp"))

    def test_an_app_change_runs_the_tests_that_mention_it(self):
        self.assertEqual([":app:testDebugUnitTest", "--tests", "moe.ouom.neriplayer.ui.QueueTitleTest"], self.tasks(CODE))

    def test_a_changed_helper_or_test_file_runs_the_tests_that_use_it(self):
        folder = "app/src/test/java/moe/ouom/neriplayer/ui"
        self.write(f"{folder}/SheetFixtures.kt", 'fun sampleSheet() = read("sheets/first.zip")\n')
        self.write(f"{folder}/SheetHarness.kt", "class SheetHarness {\n    val sheet = sampleSheet()\n}\n")
        self.write(f"{folder}/SheetTest.kt", "class SheetTest {\n    @Test fun a() { assertTrue(SheetHarness().sheet) }\n}\n")
        run = [":app:testDebugUnitTest", "--tests", "SheetTest"]
        self.assertEqual(run, self.tasks(f"{folder}/SheetFixtures.kt"))
        self.assertEqual(run, self.tasks("app/src/test/resources/sheets/first.zip"))
        self.assertEqual([":app:compileDebugUnitTestKotlin"], self.tasks("app/src/test/resources/robolectric.properties"))

    def test_shared_fixtures_run_the_tests_of_the_modules_that_use_them(self):
        self.write("modules/network/build.gradle.kts", 'testImplementation(testFixtures(project(":local")))\n')
        self.assertEqual([":local:verifyCrap", ":local:verifySyncIntegrationCrap", ":network:testDebugUnitTest",
                          ":app:compileDebugKotlin"], self.tasks("modules/local/src/testFixtures/java/Songs.kt"))

    def test_a_file_that_moves_between_modules_runs_the_tests_of_both(self):
        tasks = quick_check.gradle_tasks(self.root, [("modules/network/src/main/java/A.kt", "modules/local/src/main/java/A.kt")])[0]
        self.assertEqual([":local:verifyCrap", ":local:verifySyncIntegrationCrap", ":network:testDebugUnitTest", ":app:compileDebugKotlin"], tasks)

    def test_app_tests_still_have_to_compile_when_code_or_a_test_helper_leaves_the_app(self):
        helper = "app/src/test/java/Helper.kt"
        for change in ((CODE, None), (helper, None), (helper, "modules/local/src/testFixtures/java/Helper.kt")):
            with self.subTest(change):
                (self.root / change[0]).unlink(missing_ok=True)
                self.assertIn(":app:compileDebugUnitTestKotlin", quick_check.gradle_tasks(self.root, [change])[0])

    def test_code_that_only_debug_builds_contain_is_compiled_too(self):
        activity = "app/src/debug/java/moe/ouom/neriplayer/testing/TestComposeActivity.kt"
        self.write(activity, "class TestComposeActivity\n")
        self.assertEqual([":app:compileDebugKotlin"], self.tasks(activity))
        self.write("app/src/test/java/ComposeTest.kt", "class ComposeTest {\n    @Test fun a() { launch<TestComposeActivity>() }\n}\n")
        self.assertEqual([":app:testDebugUnitTest", "--tests", "ComposeTest"], self.tasks(activity))

    def test_java_tests_are_found_too(self):
        self.write("app/src/test/java/moe/ouom/neriplayer/ui/TitleJavaTest.java", """package moe.ouom.neriplayer.ui;

public class TitleJavaTest {
    @Test
    public void title() { assertEquals("", QueueSheetKt.queueSheetTitle()); }
}
""")
        self.assertIn("moe.ouom.neriplayer.ui.TitleJavaTest", self.tasks(CODE))

    def test_changes_outside_the_modules_need_no_gradle(self):
        self.assertEqual([], self.tasks("README.md", ".github/workflows/android_ci.yml", "ios/core/A.kt"))

    def test_changed_tests_come_first_when_there_are_too_many(self):
        limit = quick_check.APP_TEST_LIMIT
        names = [f"A{number:03}Test" for number in range(limit + 20)]
        for name in names[:20]:
            self.write(f"app/src/test/java/{name}.kt", f"class {name} {{\n    @Test fun a() {{ queueSheetTitle() }}\n}}\n")
        for name in names[20:]:
            self.write(f"app/src/test/java/{name}.kt", f"class {name} {{\n    @Test fun a() {{ one() }}\n}}\n")
        tasks = self.tasks(CODE, *(f"app/src/test/java/{name}.kt" for name in names[21:]))
        self.assertEqual(limit, tasks.count("--tests"))
        self.assertTrue(set(names[21:]) <= set(tasks))

    def test_a_name_used_everywhere_does_not_pull_in_everything(self):
        for number in range(30):
            self.write(f"app/src/test/java/B{number}Test.kt", f"class B{number}Test {{\n    @Test fun a() {{ queueSheetTitle() }}\n}}\n")
        self.assertEqual([], related_tests(self.root, [(CODE, CODE)], ":app", "app"))

    def test_modules_are_matched_by_their_source_directory(self):
        known = modules(self.root)
        self.assertEqual(":playback:logic", module_of("modules/playback/logic/src/main/java/A.kt", known))
        self.assertEqual(":app", module_of(CODE, known))
        self.assertIsNone(module_of("modules/local/README.md", known))

    def test_only_classes_that_can_run_are_named(self):
        source = '''package a.b

abstract class Base {
    @Test fun shared() { check(true) }
}
class Fake { fun run() {} }
class FirstTest {
    class Nested { @Test fun a() {} }
}
class SecondTest : Base() {
    @Test fun b() {}
}
'''
        self.assertEqual(["a.b.FirstTest", "a.b.SecondTest"], classes_with_tests(source))

    def test_uncommitted_and_new_files_count_as_changes(self):
        def git(*arguments):
            subprocess.run(["git", "-C", str(self.root), "-c", "user.name=t", "-c", "user.email=t@example.org", *arguments],
                           check=True, capture_output=True)

        git("init", "-q")
        git("add", "-A")
        git("commit", "-qm", "base")
        self.write(CODE, "fun changed() = 1\n")
        self.write("app/src/main/java/New File.kt", "fun added() = 1\n")
        (self.root / "modules/network/src/test/java/NetTest.kt").unlink()
        self.assertEqual({(CODE, CODE), (None, "app/src/main/java/New File.kt"), ("modules/network/src/test/java/NetTest.kt", None)},
                         set(changed_files(self.root, "HEAD")))


if __name__ == "__main__":
    unittest.main()
