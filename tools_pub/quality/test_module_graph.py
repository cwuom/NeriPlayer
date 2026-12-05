from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

from module_graph import OUTPUT, check, render, responsibility


SCRIPT = Path(__file__).with_name("module_graph.py")


class ModuleGraphTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.write("gradle/owned-modules.txt", ":common\n:feature:core\n")
        self.write("app/build.gradle.kts", """
dependencies {
    testImplementation(testFixtures(project(":common")))
    ownedLibraryPaths.forEach { module ->
        implementation(project(module))
    }
    implementation(project(":annotations"))
}
""")
        self.write("modules/common/build.gradle.kts", "dependencies {}\n")
        self.write("modules/feature/core/build.gradle.kts", """
dependencies {
    api(project(":common"))
    compileOnly(project(":stubs"))
    testImplementation(project(":fixtures"))
}
val modelProject = project(":common")
""")
        self.write("modules/common/README.md", "[English](#english) | [中文](#中文)\n\n# Common\n\n"
                                               "## 中文\n\n`:common` 提供 [日志](src/Log.kt) 和\n文件写入。\n\n"
                                               "### 结构\n\n## English\n\nShared helpers.\n")

    def write(self, relative, text):
        path = self.root / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8")

    def test_renders_production_edges_and_skips_test_dependencies(self):
        document = render(self.root)
        self.assertIn("  app --> owned\n", document)
        self.assertIn("  app --> annotations\n", document)
        self.assertIn("  feature_core ==> common\n", document)
        self.assertIn("  feature_core -.->|compileOnly| stubs\n", document)
        self.assertNotIn("fixtures", document)
        self.assertEqual(1, document.count("feature_core ==> common"))

    def test_responsibility_is_the_first_chinese_paragraph_without_links(self):
        self.assertEqual("`:common` 提供 日志 和 文件写入。",
                         responsibility(self.root / "modules/common/README.md"))
        self.assertEqual("缺少 README.md", responsibility(self.root / "modules/feature/core/README.md"))

    def test_check_fails_until_the_document_is_regenerated(self):
        self.assertEqual([f"{OUTPUT} is out of date; run python3 -B tools_pub/quality/module_graph.py --write"],
                         check(self.root))
        command = [sys.executable, str(SCRIPT), "--root", str(self.root)]
        self.assertEqual(1, subprocess.run(command, capture_output=True).returncode)
        self.assertEqual(0, subprocess.run(command + ["--write"], capture_output=True).returncode)
        self.assertEqual([], check(self.root))
        self.write("modules/common/build.gradle.kts", 'dependencies {\n    implementation(project(":x"))\n}\n')
        self.assertEqual(1, len(check(self.root)))

    def test_missing_build_script_is_an_input_error(self):
        (self.root / "modules/common/build.gradle.kts").unlink()
        result = subprocess.run([sys.executable, str(SCRIPT), "--root", str(self.root)], capture_output=True)
        self.assertEqual(2, result.returncode)


if __name__ == "__main__":
    unittest.main()
