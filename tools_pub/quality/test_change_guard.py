from concurrent.futures import ThreadPoolExecutor
from contextlib import redirect_stdout
import io
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import change_guard
from change_guard import Finding, compare, report
from guard_settings import mutation_scope
from guard_tests import cases
from guard_workflows import triggers


CODE = "modules/local/src/main/java/moe/ouom/neriplayer/data/Queue.kt"
TEST = "modules/local/src/test/java/moe/ouom/neriplayer/data/QueueTest.kt"
DEVICE_TEST = "app/src/androidTest/java/moe/ouom/neriplayer/QueueInstrumentedTest.kt"
SCRIPT_TEST = "tools_pub/quality/test_budget.py"
WORKFLOW = ".github/workflows/android_ci.yml"
BUILD = "modules/local/build.gradle.kts"
SCOPE = "config/quality/crap-scope/local.json"
APP_BUILD = "app/build.gradle.kts"
NIGHTLY = ".github/workflows/nightly.yml"
NIGHTLY_CHECK = ".github/workflows/release_check.yml"
MUTATION_RUN = ".github/workflows/mutation_tests.yml"
LYRICS_BUILD = "modules/lyrics/build.gradle.kts"
MUTATION = "build-logic/convention/src/main/kotlin/build-logic.android.mutation-testing.gradle.kts"
REUSABLE = ".github/workflows/lint.yml"
LINT_ACTION = ".github/actions/lint/action.yml"
WRITE_TEST = "modules/local/src/test/java/moe/ouom/neriplayer/data/WriteTest.kt"
LINUX_TEST = "modules/local/src/test/java/moe/ouom/neriplayer/data/LinuxTest.kt"
HELPER_TEST = "tools_pub/quality/test_helpers.py"
IOS_TESTS = [f"ios/core/src/{folder}/kotlin/moe/ouom/neriplayer/kmp/LyricsTest.kt" for folder in ("engineTest", "appleTest")]
IOS_CODE = "ios/core/src/engineMain/kotlin/moe/ouom/neriplayer/kmp/Lyrics.kt"
COMMENTS = "modules/network/src/main/java/moe/ouom/neriplayer/data/Comments.kt"
COMMENT_SCOPE = "config/quality/crap-scope/network.json"
CLOCK = "modules/local/src/main/java/moe/ouom/neriplayer/clock/Clock.java"
CLOCK_SCOPE = "config/quality/crap-scope/clock.json"
LYRICS = "modules/lyrics/src/main/java/moe/ouom/neriplayer/lyrics/"
LYRICS_RULES = "config/quality/domain-dependencies/lyrics.json"
SHARED = ".github/workflows/shared.yml"
LIMIT_TEST = "tools_pub/quality/test_limit.py"
SAVED_TEST = "modules/local/src/test/java/moe/ouom/neriplayer/data/SavedTest.kt"
WATCHDOG = "app/src/main/java/moe/ouom/neriplayer/Watchdog.kt"
RULES = "config/quality/domain-dependencies/local.json"
COVERAGE_JUDGE = "build-logic/convention/src/main/kotlin/VerifyCoverageExecutionData.kt"
BUILD_VERSIONS = "build-logic/convention/src/main/kotlin/Version.kt"


def scope(source, **methods):
    """A CRAP scope that lists single methods, keyed by the end of their class name."""
    return json.dumps({"source_patterns": [], "method_scopes": [
        {"source": source, "class": "moe.ouom.neriplayer.data." + owner, "methods": names} for owner, names in methods.items()]})


def queue_rule(**changed):
    return {RULES: json.dumps([{**json.loads(BASE[RULES])[0], **changed}])}


def lyrics_rules(allowed=(), **packages):
    return json.dumps([{"name": name, "package": "moe.ouom.neriplayer." + package, "allowed_classes": ["okhttp3.Dns", *allowed]}
                       for name, package in packages.items()])


def comment_scope(**changed):
    entries = {"Comments": ["load", "load$default", "like"], "Comments$load$2": ["invokeSuspend"], "Comments$like$2": ["invokeSuspend"]}
    entries.update(changed)
    return scope("moe/ouom/neriplayer/data/Comments.kt", **{owner: names for owner, names in entries.items() if names})


BASE = {
    IOS_CODE: "class Lyrics {\n    fun line(index: Int): Int = index\n}\n",
    **{path: "class LyricsTest {\n    @Test\n    fun theFirstLineIsShown() {\n        assertEquals(0, Lyrics().line(0))\n    }\n}\n"
       for path in IOS_TESTS},
    CODE: '''package moe.ouom.neriplayer.data

class Queue {
    fun next(index: Int, size: Int): Int = if (index + 1 < size) index + 1 else 0
    fun load(): List<String> = try {
        read()
    } catch (error: Exception) {
        log(error)
        emptyList()
    }
}
''',
    TEST: '''package moe.ouom.neriplayer.data

class QueueTest {
    @Test
    fun `the last song is followed by the first`() {
        val queue = Queue()
        assertEquals(0, queue.next(index = 2, size = 3))
        assertEquals(1, queue.next(index = 0, size = 3))
    }

    @Test
    fun loadReturnsTheSavedSongs() {
        val songs = Queue().load()
        assertEquals(listOf("first", "second"), songs)
        assertEquals(2, songs.size)
        verify(storage).read()
    }

    @Test(expected = IllegalArgumentException::class)
    fun aNegativeIndexIsRefused() {
        Queue().next(index = -1, size = 3)
    }
}
''',
    DEVICE_TEST: '''package moe.ouom.neriplayer

class QueueInstrumentedTest {
    @Test
    fun theQueueSurvivesARestart() {
        assertEquals(3, restart().size)
    }
}
''',
    SCRIPT_TEST: "class BudgetTest(unittest.TestCase):\n    def test_limit(self):\n        self.assertEqual(1, check())\n",
    WORKFLOW: '''on:
  pull_request:
jobs:
  tests:
    steps:
      - name: Test the gate scripts
        run: python3 -B -m unittest discover -s tools_pub/quality -p 'test_*.py'
      - name: Run unit tests
        run: |
          ./gradlew :local:verifyCrap :lyrics:verifyCrap :app:testDebugUnitTest -x verifyLint
      - name: Lint
        run: ./gradlew :app:lintDebug verifyLint
      - name: Compare pictures
        continue-on-error: true
        run: python3 compare.py
''',
    NIGHTLY: '''on:
  schedule:
    - cron: '0 18 * * *'
jobs:
  notes:
    steps:
      - name: Print notes
        run: python3 notes.py
''',
    NIGHTLY_CHECK: '''on:
  pull_request:
    branches: [master, 'release/**']
jobs:
  packages:
    steps:
      - name: Check the packages
        run: python3 tools_pub/check_packages.py && ./gradlew :app:lintVitalRelease verifyShared
''',
    MUTATION_RUN: '''on:
  pull_request:
jobs:
  mutation:
    strategy:
      matrix:
        include:
          - { module: ':sync' }
          - { module: ':lyrics' }
    steps:
      - name: Run mutation tests
        run: ./gradlew ${{ matrix.module }}:mutationTest
''',
    LYRICS_BUILD: '''mutationTesting {
    targetClasses.set(
        listOf(
            "moe.ouom.neriplayer.lyrics.align.*",
            "moe.ouom.neriplayer.lyrics.text.*",
        )
    )
    minimumDetected.set(72)
}
''',
    **{f"{LYRICS}{name}.kt": f"package moe.ouom.neriplayer.lyrics.{name.split('/')[0]}\n\nclass {name.split('/')[1]} {{\n" + "    fun words() = emptyList<String>()\n" * 9 + "}\n"
       for name in ("align/Align", "text/Line", "text/Word")},
    SAVED_TEST: '''package moe.ouom.neriplayer.data

class SavedTest {
    @Test
    fun theFirstSongIsSaved() {
        save("first")
        savedIs("first")
    }

    @Test
    fun theSecondSongIsSaved() {
        save("second")
        eventually { assertEquals("second", saved()) }
    }

    private fun savedIs(name: String) {
        assertEquals(name, saved())
    }

    @Test
    fun theLastSongIsSaved() {
        assertLast("last")
    }

    private fun assertLast(name: String) {
        assertEquals(name, last())
    }

    private fun eventually(check: () -> Unit) {
        repeat(9) {
            try {
                return check()
            } catch (error: AssertionError) {
                sleep(10)
            }
        }
        check()
    }
}
''',
    APP_BUILD: '''val crapReport = tasks.register<Exec>("crapReport") {
    commandLine("python3", "crap_report.py", "--report-only")
}
val verifyCrap = tasks.register<Exec>("verifyCrap") {
    commandLine(crapReport.get().commandLine.dropLast(1))
}
tasks.named("check") {
    dependsOn(verifyCrap, verifyDomainDependencies)
}
''',
    MUTATION: "val floor = if (requestedClasses.isPresent) 0 else mutationTesting.minimumDetected.get()\n",
    WATCHDOG: '''package moe.ouom.neriplayer

object Watchdog {
    @SuppressLint("NewApi")
    fun previous(): Int = read()
}
''',
    WRITE_TEST: '''package moe.ouom.neriplayer.data

class WriteTest {
    @Test
    fun everyWriteIsAnnounced() = runTest {
        repository.write("first")
        repository.changes.receive()
    }
}
''',
    LINUX_TEST: '''package moe.ouom.neriplayer.data

class LinuxTest {
    @Before
    fun setUp() {
        assumeTrue(isLinux)
    }

    @Test
    fun theFolderIsFound() {
        assertEquals("music", folder())
    }
}
''',
    HELPER_TEST: "import unittest\n\n\n" + "\n\n".join(f'''class {name}Test(unittest.TestCase):
    def test_result(self):
        self.verify_result()

    def verify_result(self):
        self.assertEqual(1, {name.lower()}())
''' for name in ("Read", "Write", "Count")),
    COMMENTS: '''package moe.ouom.neriplayer.data

class Comments {
    suspend fun load(page: Int = 1) = withContext(io) { client.load(page) }
    suspend fun like(id: Long) = withContext(io) { client.like(id) }
}
''',
    COMMENT_SCOPE: comment_scope(),
    CLOCK: "package moe.ouom.neriplayer.clock;\n\nclass Clock {\n    int hour() { return 1; }\n    int minute() { return 2; }\n}\n",
    CLOCK_SCOPE: json.dumps({"source_patterns": ["moe/ouom/neriplayer/clock/Clock.java"]}),
    BUILD: "android {\n    lint {\n        abortOnError = true\n    }\n}\n",
    "tools_pub/quality/crap_report.py": "LIMIT = 9\n",
    SCOPE: json.dumps({"source_patterns": ["moe/ouom/neriplayer/data/Queue.kt"], "method_scopes": []}),
    RULES: json.dumps([{"name": "queue", "package": "moe.ouom.neriplayer.data.", "excluded_packages": [], "allowed_classes": ["okhttp3.Dns"],
                        "bridges": {"okhttp3.HttpUrl": ["Method host:()Ljava/lang/String;"]}, "descriptor_only": ["okhttp3.Request"]}]),
    COVERAGE_JUDGE: "abstract class VerifyCoverageExecutionData : DefaultTask() {\n    @TaskAction\n    fun verify() {\n        validate(files)\n    }\n}\n",
    BUILD_VERSIONS: "object Version {\n    const val CODE = 1\n}\n",
    LYRICS_RULES: lyrics_rules(lyrics="lyrics."),
    SHARED: '''on:
  pull_request:
jobs:
  shared:
    steps:
      - run: ./gradlew verifyShared
''',
    LIMIT_TEST: '''import unittest


class LimitTest(unittest.TestCase):
    def test_limit(self):
        self.assert_limit()

    def assert_limit(self):
        self.assertEqual(1, limit())
''',
    "config/quality/crap-scope/storage.json": json.dumps({"source_patterns": ["moe/ouom/neriplayer/storage/*.kt"]}),
    "modules/local/src/main/java/moe/ouom/neriplayer/storage/Accounting.kt": "package moe.ouom.neriplayer.storage\n\nclass Accounting\n",
    "config/quality/test-reflection-budget.json": json.dumps({"app": 34}),
    "config/quality/function-length.json": json.dumps({"limits": {"default": 120}, "exempt": []}),
    "config/quality/function-length-baseline/local.json": json.dumps({"Queue.kt": {"load": 130}}),
    "config/quality/maintainability.json": json.dumps({"floor": 93.0, "tolerance": 0.2, "weights": {"a": 1}}),
    "config/quality/god-objects.json": json.dumps({"Queue": {"path": CODE, "budget": {"lines": 100}}}),
}


def edited(path, old, new):
    assert old in BASE[path], old
    return {path: BASE[path].replace(old, new)}


class Repo:
    """A repository with one base commit; every case is a commit on top of it."""

    def __init__(self, cases):
        self.directory = tempfile.TemporaryDirectory()
        self.root = Path(self.directory.name)
        environment = dict(os.environ, GIT_CONFIG_GLOBAL=os.devnull, GIT_CONFIG_SYSTEM=os.devnull)
        subprocess.run(["git", "init", "-q", str(self.root)], check=True, env=environment)
        # 一次写完所有提交，逐个 add 和 commit 要慢十倍
        marks = {name: number for number, name in enumerate(["", *cases], 1)}
        stream = b"".join(self.entry(marks[name], files) for name, files in [("", BASE), *cases.items()])
        subprocess.run(["git", "-C", str(self.root), "fast-import", "--quiet", "--export-marks=marks"], input=stream,
                       check=True, env=environment)
        written = dict(line.split() for line in (self.root / "marks").read_text(encoding="utf-8").splitlines())
        self.commits = {name: written[f":{mark}"] for name, mark in marks.items()}
        self.base = self.commits[""]

    @staticmethod
    def entry(mark, files):
        lines = [f"commit refs/heads/case-{mark}\nmark :{mark}\ncommitter t <t@example.org> 0 +0000\ndata 0\n".encode()]
        if mark > 1:
            lines.append(b"from :1\n")
        for path, text in files.items():
            quoted = json.dumps(path)
            content = (text or "").encode()
            lines.append(f"D {quoted}\n".encode() if text is None
                         else f"M 100644 inline {quoted}\ndata {len(content)}\n".encode() + content + b"\n")
        return b"".join(lines)

    def judge(self, name, title="feat: queue"):
        return compare(self.root, self.base, self.commits[name], title)


# 每一条都是真实会发生的偷懒写法：改完以后检查会变绿，问题还在
SHORTCUTS = {
    "delete the failing test": ("test-deleted", {TEST: None}),
    "delete one test method": ("test-deleted", edited(TEST, BASE[TEST][BASE[TEST].index("    @Test\n    fun load"):], "}\n")),
    "delete a test of a gate script": ("test-deleted", {SCRIPT_TEST: "class BudgetTest:\n    pass\n"}),
    "comment the test out": ("test-deleted", edited(TEST, "    @Test\n    fun load", "    // @Test\n    fun load")),
    "ignore the test": ("test-off", edited(TEST, "    @Test\n    fun load", "    @Test\n    @Ignore(\"flaky\")\n    fun load")),
    "ignore the whole class": ("test-off", edited(TEST, "class QueueTest", "@Ignore\nclass QueueTest")),
    "move a device test out of CI": ("test-off", edited(DEVICE_TEST, "class Queue", "@ManualInstrumentedTest\nclass Queue")),
    "skip the test with an assumption": ("test-off", edited(TEST, "val songs", "assumeTrue(isLinux)\n        val songs")),
    "remove most assertions": ("test-weaker", edited(TEST, '''        assertEquals(2, songs.size)
        verify(storage).read()
''', "")),
    "compare a value with itself": ("test-weaker", edited(TEST, "assertEquals(2, songs.size)", "assertTrue(true)")),
    "only check that something came back": ("test-weaker", edited(
        TEST, 'assertEquals(listOf("first", "second"), songs)', "assertNotNull(songs)")),
    "only check that the list is not empty": ("test-weaker", edited(
        TEST, 'assertEquals(listOf("first", "second"), songs)', "assertTrue(songs.isNotEmpty())")),
    "catch the failed assertion": ("test-weaker", edited(
        TEST, "assertEquals(2, songs.size)", "try { assertEquals(2, songs.size) } catch (_: AssertionError) { }")),
    "wrap the assertion in runCatching": ("test-weaker", edited(
        TEST, "assertEquals(2, songs.size)", "runCatching { assertEquals(2, songs.size) }")),
    "return before the assertions": ("test-weaker", edited(TEST, "val songs", "if (songs == null) return\n        val songs")),
    "only check a range": ("test-weaker", edited(
        TEST, 'assertEquals(listOf("first", "second"), songs)', "assertTrue(songs.size <= 2)")),
    "check only when there is something": ("test-weaker", edited(
        TEST, "assertEquals(2, songs.size)", "if (songs.isNotEmpty()) assertEquals(2, songs.size)")),
    "no longer expect the exception": ("test-weaker", edited(TEST, "@Test(expected = IllegalArgumentException::class)", "@Test")),
    "skip the class in its setup": ("test-off", edited(TEST, "class QueueTest {", '''class QueueTest {
    @Before
    fun setUp() {
        assumeTrue(System.getenv("CI") == null)
    }
''')),
    "skip a test of a gate script": ("test-off", edited(SCRIPT_TEST, "    def test_limit", "    @unittest.skip(\"flaky\")\n    def test_limit")),
    "skip a class of a gate script's tests": ("test-off", edited(SCRIPT_TEST, "class BudgetTest", "@unittest.skip(\"later\")\nclass BudgetTest")),
    "skip a gate script's tests in their setup": ("test-off", edited(
        SCRIPT_TEST, "    def test_limit", "    def setUp(self):\n        self.skipTest(\"later\")\n\n    def test_limit")),
    "remove the assertion of a gate script's test": ("test-weaker", edited(SCRIPT_TEST, "self.assertEqual(1, check())", "check()")),
    "remove the only assertion from one of several helpers with the same name": ("test-weaker", edited(
        HELPER_TEST, "self.assertEqual(1, write())", "write()")),
    "raise SkipTest": ("test-off", edited(SCRIPT_TEST, "        self.assert", "        raise unittest.SkipTest(\"later\")\n        self.assert")),
    "no longer wait for the result": ("test-weaker", edited(WRITE_TEST, "        repository.changes.receive()\n", "")),
    "move a condition from one class to another": ("test-off", {
        **edited(LINUX_TEST, "        assumeTrue(isLinux)\n", ""),
        **edited(TEST, "class QueueTest {", "class QueueTest {\n    @Before\n    fun setUp() {\n        assumeTrue(isLinux)\n    }\n")}),
    "replace a failing test with an easy one": ("test-deleted", edited(TEST, '''    fun loadReturnsTheSavedSongs() {
        val songs = Queue().load()
        assertEquals(listOf("first", "second"), songs)
        assertEquals(2, songs.size)
        verify(storage).read()
''', '''    fun oneSong() {
        assertEquals(0, Queue().next(index = 0, size = 1))
        assertEquals(1, Queue().next(index = 0, size = 2))
        assertEquals(2, Queue().next(index = 1, size = 3))
''')),
    "add a test that checks nothing": ("test-empty", edited(
        TEST, "class QueueTest {", "class QueueTest {\n    @Test\n    fun itRuns() {\n        Queue().next(0, 1)\n    }\n")),
    "add a test that is switched off": ("test-off", edited(
        TEST, "class QueueTest {", "class QueueTest {\n    @Test\n    @Ignore\n    fun later() {\n        assertEquals(1, 2)\n    }\n")),
    "raise a budget": ("relaxed-setting", {"config/quality/test-reflection-budget.json": json.dumps({"app": 35})}),
    "add a budget entry for a new module": ("relaxed-setting", {
        "config/quality/test-reflection-budget.json": json.dumps({"app": 34, "modules/local": 2})}),
    "raise the size of a large object": ("relaxed-setting", {
        "config/quality/god-objects.json": json.dumps({"Queue": {"path": CODE, "budget": {"lines": 120}}})}),
    "stop limiting a large object": ("relaxed-setting", {"config/quality/god-objects.json": "{}"}),
    "raise the function length limit": ("relaxed-setting", {
        "config/quality/function-length.json": json.dumps({"limits": {"default": 200}, "exempt": []})}),
    "exempt a function from the limit": ("relaxed-setting", {"config/quality/function-length.json": json.dumps(
        {"limits": {"default": 120}, "exempt": [{"path": "Queue.kt", "functions": ["load"]}]})}),
    "exempt every function of a file": ("relaxed-setting", {"config/quality/function-length.json": json.dumps(
        {"limits": {"default": 120}, "exempt": [{"path": "**/*.kt", "functions": [], "reason": "old"}]})}),
    "check only one method of a file for CRAP": ("relaxed-setting", {SCOPE: json.dumps({"source_patterns": [], "method_scopes": [
        {"source": "moe/ouom/neriplayer/data/Queue.kt", "class": "moe.ouom.neriplayer.data.Queue", "methods": ["next"]}]})}),
    "let a long function grow": ("relaxed-setting", {
        "config/quality/function-length-baseline/local.json": json.dumps({"Queue.kt": {"load": 160}})}),
    "add a long function to the baseline": ("relaxed-setting", {"config/quality/function-length-baseline/local.json": json.dumps(
        {"Queue.kt": {"load": 130, "save": 140}})}),
    "lower the maintainability floor": ("relaxed-setting", {
        "config/quality/maintainability.json": json.dumps({"floor": 92.0, "tolerance": 0.2, "weights": {"a": 1}})}),
    "reweigh the maintainability score": ("relaxed-setting", {
        "config/quality/maintainability.json": json.dumps({"floor": 93.0, "tolerance": 0.2, "weights": {"a": 2}})}),
    "drop one of several coroutines from the CRAP scope": ("relaxed-setting", {COMMENT_SCOPE: comment_scope(**{"Comments$load$2": []})}),
    "drop a generated method from the CRAP scope": ("relaxed-setting", {COMMENT_SCOPE: comment_scope(Comments=["load", "like"])}),
    "check only one method of a Java file for CRAP": ("relaxed-setting", {
        CLOCK_SCOPE: scope("moe/ouom/neriplayer/clock/Clock.java", Clock=["hour"])}),
    "leave a getter out of the CRAP scope": ("relaxed-setting", {
        **edited(CODE, "    fun load", "    val first: String\n        get() = if (load().isEmpty()) \"\" else load()[0]\n\n    fun load"),
        SCOPE: scope("moe/ouom/neriplayer/data/Queue.kt", Queue=["next", "load"])}),
    "take a file out of the CRAP scope": ("relaxed-setting", {SCOPE: json.dumps({"source_patterns": []})}),
    "rename a file and drop its CRAP scope": ("relaxed-setting", {
        CODE: None, CODE.replace("Queue.kt", "PlayQueue.kt"): BASE[CODE], SCOPE: json.dumps({"source_patterns": []})}),
    "delete a dependency rule": ("relaxed-setting", {RULES: "[]"}),
    "exclude a package from a dependency rule": ("relaxed-setting", {
        RULES: json.dumps([{**json.loads(BASE[RULES])[0], "excluded_packages": ["moe.ouom.neriplayer.ui."]}])}),
    "allow a whole library": ("relaxed-setting", {
        RULES: json.dumps([{**json.loads(BASE[RULES])[0], "allowed_classes": ["okhttp3.*"]}])}),
    "take a folder out of the CRAP scope": ("relaxed-setting", {
        "config/quality/crap-scope/storage.json": json.dumps({"source_patterns": []})}),
    "let a CI step fail": ("relaxed-build", edited(
        WORKFLOW, "      - name: Lint\n", "      - name: Lint\n        continue-on-error: true\n")),
    "hide the exit code": ("relaxed-build", edited(WORKFLOW, ":app:lintDebug", ":app:lintDebug || true")),
    "leave a task out": ("relaxed-build", edited(WORKFLOW, ":local:verifyCrap", ":local:verifyCrap -x :local:lintDebug")),
    "switch a job off": ("relaxed-build", edited(WORKFLOW, "  tests:\n", "  tests:\n    if: false\n")),
    "no longer run a check": ("relaxed-build", edited(WORKFLOW, ":local:verifyCrap ", "")),
    "no longer run a check that is left out elsewhere": ("relaxed-build", edited(WORKFLOW, ":app:lintDebug verifyLint", ":app:lintDebug")),
    "no longer check one of several modules": ("relaxed-build", edited(WORKFLOW, ":lyrics:verifyCrap ", "")),
    "no longer check one module of a matrix": ("relaxed-build", edited(MUTATION_RUN, "          - { module: ':sync' }\n", "")),
    "no longer run the tests of the gate scripts": ("relaxed-build", edited(
        WORKFLOW, "python3 -B -m unittest discover -s tools_pub/quality -p 'test_*.py'", "python3 notes.py")),
    "only mention a check in a step name": ("relaxed-build", edited(
        WORKFLOW, "      - name: Lint\n        run: ./gradlew :app:lintDebug verifyLint\n",
        "      - name: verifyLint and :app:lintDebug\n        run: echo \"verifyLint and :app:lintDebug are fine\"\n")),
    "move a check into a build task that nobody runs": ("relaxed-build", {
        **edited(WORKFLOW, ":app:lintDebug verifyLint", ":app:lintDebug"),
        **edited(BUILD, "android {", "tasks.register(\"later\") { dependsOn(\"verifyLint\") }\nandroid {")}),
    "move a check to a workflow that pull requests do not start": ("relaxed-build", {
        **edited(WORKFLOW, ":app:lintDebug verifyLint", ":app:lintDebug"),
        **edited(NIGHTLY, "python3 notes.py", "./gradlew verifyLint")}),
    "no longer start a workflow for pull requests": ("relaxed-build", edited(WORKFLOW, "  pull_request:\n", "  workflow_dispatch:\n")),
    "no longer start a workflow for most files": ("relaxed-build", edited(
        WORKFLOW, "  pull_request:\n", "  pull_request:\n    paths-ignore:\n      - '**/*.md'\n      - 'modules/**'\n")),
    "move a check to a workflow that few files start": ("relaxed-build", {
        **edited(WORKFLOW, ":app:lintDebug verifyLint", ":app:lintDebug"),
        REUSABLE: "on:\n  pull_request:\n    paths: ['.github/**']\njobs:\n  lint:\n    steps:\n      - run: ./gradlew verifyLint\n"}),
    "no longer check pull requests to other branches": ("relaxed-build", edited(
        WORKFLOW, "  pull_request:\n", "  pull_request:\n    branches: [master]\n")),
    "no longer check pull requests to release branches": ("relaxed-build", edited(
        WORKFLOW, "  pull_request:\n", "  pull_request:\n    branches-ignore: ['release/**']\n")),
    "no longer check pull requests to one branch": ("relaxed-build", edited(
        WORKFLOW, "  pull_request:\n", "  pull_request:\n    branches: ['**', '!beta']\n")),
    "check pull requests to fewer release branches": ("relaxed-build", edited(NIGHTLY_CHECK, "'release/**'", "'release/*'")),
    "move a workflow into a folder that GitHub does not read": ("relaxed-build", {
        WORKFLOW: None, ".github/workflows/archive/android_ci.yml": BASE[WORKFLOW]}),
    "no longer check later commits of a pull request": ("relaxed-build", edited(
        WORKFLOW, "  pull_request:\n", "  pull_request:\n    types:\n      - opened\n")),
    "skip a check for pull requests": ("relaxed-build", edited(
        WORKFLOW, "      - name: Lint\n", "      - name: Lint\n        if: ${{ github.event_name != 'pull_request' }}\n")),
    "leave a package out of mutation testing": ("relaxed-build", edited(
        LYRICS_BUILD, '            "moe.ouom.neriplayer.lyrics.align.*",\n', "")),
    "comment a package out of mutation testing": ("relaxed-build", edited(
        LYRICS_BUILD, '            "moe.ouom.neriplayer.lyrics.align.*"', '            // "moe.ouom.neriplayer.lyrics.align.*"')),
    "name one class for mutation testing": ("relaxed-build", edited(LYRICS_BUILD, "lyrics.text.*", "lyrics.text.Line*")),
    "set the mutation scope a second time": ("relaxed-build", edited(
        LYRICS_BUILD, "    minimumDetected", '    targetClasses.set(listOf("moe.ouom.neriplayer.lyrics.text.*"))\n    minimumDetected')),
    "move a mutation scope to a module without these classes": ("relaxed-build", {
        **edited(LYRICS_BUILD, '            "moe.ouom.neriplayer.lyrics.align.*",\n', ""),
        BUILD: BASE[BUILD] + 'mutationTesting {\n    targetClasses.set(listOf("moe.ouom.neriplayer.lyrics.align.*"))\n}\n'}),
    "move a package away from its mutation scope": ("relaxed-build", {
        **edited(LYRICS_BUILD, '            "moe.ouom.neriplayer.lyrics.align.*",\n', ""),
        f"{LYRICS}align/Align.kt": None, f"{LYRICS}sync/Align.kt": BASE[f"{LYRICS}align/Align.kt"].replace("lyrics.align", "lyrics.sync")}),
    "run mutation tests for chosen classes only": ("relaxed-build", edited(
        MUTATION_RUN, "}}:mutationTest", "}}:mutationTest -PmutationClasses='*.Line'")),
    "lower the mutation floor of a module": ("relaxed-build", edited(LYRICS_BUILD, "72", "71")),
    "lower the mutation floor with a calculation": ("relaxed-build", edited(LYRICS_BUILD, "72", "72 - 40")),
    "rename the step that hides its failure": ("relaxed-build", edited(WORKFLOW, '''      - name: Lint
        run: ./gradlew :app:lintDebug verifyLint
''', '''      - name: Android lint
        run: ./gradlew :app:lintDebug verifyLint || true
''')),
    "only report the CRAP score": ("relaxed-build", edited(APP_BUILD, ".commandLine.dropLast(1)", ".commandLine")),
    "take the gate out of check": ("relaxed-build", edited(APP_BUILD, "dependsOn(verifyCrap, ", "dependsOn(")),
    "drop the mutation floor": ("relaxed-build", edited(
        MUTATION, "if (requestedClasses.isPresent) 0 else mutationTesting.minimumDetected.get()", "0")),
    "let lint pass": ("relaxed-build", edited(BUILD, "abortOnError = true", "abortOnError = false")),
    "add a lint baseline": ("relaxed-build", edited(BUILD, "abortOnError = true", "baseline = file(\"lint-baseline.xml\")")),
    "leave tests out of the task": ("relaxed-build", edited(BUILD, "    lint {", "    exclude(\"**/QueueTest*\")\n    lint {")),
    "move dependency rules into a folder that nobody reads": ("relaxed-setting", {
        RULES: None, RULES.replace("local.json", "archive/local.json"): BASE[RULES]}),
    "protect fewer packages with a dependency rule": ("relaxed-setting", {LYRICS_RULES: lyrics_rules(lyrics="lyrics.text.")}),
    "leave a package out of a dependency rule": ("relaxed-setting", {
        LYRICS_RULES: json.dumps([{**json.loads(lyrics_rules(lyrics="lyrics."))[0], "excluded_packages": ["moe.ouom.neriplayer.lyrics.align."]}])}),
    "split a dependency rule and allow a whole library in one part": ("relaxed-setting", {
        LYRICS_RULES: json.dumps(json.loads(lyrics_rules(lyrics="lyrics.text.")) + json.loads(lyrics_rules(["okhttp3.*"], align="lyrics.align.")))}),
    "rename a package but not its dependency rule": ("relaxed-setting", {
        LYRICS_RULES: lyrics_rules(lyrics="lyrics.text."), f"{LYRICS}align/Align.kt": None,
        f"{LYRICS}sync/Align.kt": BASE[f"{LYRICS}align/Align.kt"].replace("lyrics.align", "lyrics.sync")}),
    "check fewer files while another workflow checks one branch": ("relaxed-build", edited(
        SHARED, "  pull_request:\n", "  pull_request:\n    paths: ['modules/local/**']\n")),
    "check fewer files after later commits": ("relaxed-build", {
        **edited(SHARED, "  pull_request:\n", "  pull_request:\n    paths: ['modules/local/**']\n"),
        REUSABLE: BASE[SHARED].replace("  pull_request:\n", "  pull_request:\n    types: [opened, reopened]\n")}),
    "empty the assertion helper of a gate script's test": ("test-weaker", edited(LIMIT_TEST, "self.assertEqual(1, limit())", "pass")),
    "empty the assertion helper of a test": ("test-weaker", edited(SAVED_TEST, "assertEquals(name, last())", "log(name)")),
    "allow a whole class instead of some of its members": ("relaxed-setting", queue_rule(allowed_classes=["okhttp3.Dns", "okhttp3.HttpUrl"], bridges={})),
    "allow a class that was only allowed in signatures": ("relaxed-setting", queue_rule(allowed_classes=["okhttp3.Dns", "okhttp3.Request"], descriptor_only=[])),
    "lower the mutation floor over several lines": ("relaxed-build", edited(LYRICS_BUILD, "set(72)", "set(\n        71\n    )")),
    "lower the mutation floor behind a comment": ("relaxed-build", edited(LYRICS_BUILD, "set(72)", "set(/* 72 */ 50)")),
    "leave an argument out of a gate command over several lines": ("relaxed-build", edited(
        APP_BUILD, '"crap_report.py", "--report-only")', '\n        "crap_report.py",\n        "--report-only",\n    )'.replace("crap_report", "crap_summary"))),
    "take the gate out of check over several lines": ("relaxed-build", edited(
        APP_BUILD, "dependsOn(verifyCrap, verifyDomainDependencies)", "dependsOn(\n        verifyDomainDependencies\n    )")),
    "skip a test through a helper": ("test-off", {TEST: BASE[TEST].replace(
        "        val songs = Queue().load()", "        needsStorage()\n        val songs = Queue().load()").replace(
        "class QueueTest {", "class QueueTest {\n    private fun needsStorage() = assumeTrue(storage.isReady)\n")}),
    "skip every test through a helper of the setup": ("test-off", edited(TEST, "class QueueTest {", '''class QueueTest {
    @Before
    fun setUp() {
        needsStorage()
    }

    private fun needsStorage() = assumeTrue(storage.isReady)
''')),
    "skip every test in a rule": ("test-off", edited(TEST, "class QueueTest {", '''class QueueTest {
    @get:Rule
    val storageRule = object : ExternalResource() {
        override fun before() {
            assumeTrue(storage.isReady)
        }
    }
''')),
    "check in a gate script's test only in a function that nothing calls": ("test-weaker", edited(
        SCRIPT_TEST, "        self.assertEqual(1, check())", "        def later():\n            self.assertEqual(1, check())")),
    "check in a gate script's test only in a lambda that nothing calls": ("test-weaker", edited(
        SCRIPT_TEST, "        self.assertEqual(1, check())", "        later = lambda: self.assertEqual(1, check())")),
    "check in a gate script's test only in a class that nothing uses": ("test-weaker", edited(
        SCRIPT_TEST, "        self.assertEqual(1, check())", "        class Later:\n            def run(inner):\n                self.assertEqual(1, check())")),
    "check only in a local function that nothing calls": ("test-weaker", edited(
        SAVED_TEST, '        eventually { assertEquals("second", saved()) }', '        fun later() {\n            assertEquals("second", saved())\n        }')),
    "check only in a lambda that nothing calls": ("test-weaker", edited(
        SAVED_TEST, '        assertLast("last")', '        val later = { assertLast("last") }')),
    "take a gate script's test out of its framework": ("test-off", edited(LIMIT_TEST, "(unittest.TestCase)", "")),
    "take a gate script's test out of its framework through its parent": ("test-off", {
        HELPER_TEST: BASE[HELPER_TEST].replace("(unittest.TestCase)", "(Shared)") + "\n\nclass Shared:\n    pass\n"}),
    "move a gate script's test into a class that is never loaded": ("test-off", {
        LIMIT_TEST: "import unittest\n\n\nclass Later:\n" + BASE[LIMIT_TEST].split("\n\n\n")[1].replace("\n", "\n    ").replace("class", "    class", 1)}),
    "add a gate script's test that never runs": ("test-off", {LIMIT_TEST: BASE[LIMIT_TEST] + "\n\nclass MoreTest:\n    def test_more(self):\n        assert limit() == 1\n"}),
    "check for pull requests only under a condition that never holds": ("relaxed-build", edited(
        WORKFLOW, "      - name: Lint\n", "      - name: Lint\n        if: ${{ (github.event_name == 'push' || github.event_name == 'schedule') && success() }}\n")),
    "exclude pull requests from a whole job": ("relaxed-build", edited(
        WORKFLOW, "  tests:\n", "  tests:\n    if: ${{ github.event_name != 'pull_request' }}\n")),
    "exclude pull requests with a function": ("relaxed-build", edited(
        WORKFLOW, "      - name: Lint\n", "      - name: Lint\n        if: ${{ !startsWith(github.event_name, 'pull_request') }}\n")),
    "exclude pull requests with a negation": ("relaxed-build", edited(
        WORKFLOW, "      - name: Lint\n", "      - name: Lint\n        if: \"!(github.event_name == 'pull_request')\"\n")),
    "exclude pull requests over several lines": ("relaxed-build", edited(
        WORKFLOW, "      - name: Lint\n", "      - name: Lint\n        if: >-\n          github.event_name != 'pull_request'\n          && success()\n")),
    "leave a test through the block that runs it": ("test-weaker", edited(
        TEST, "        val songs = Queue().load()\n        assertEquals(listOf(\"first\", \"second\"), songs)\n        assertEquals(2, songs.size)\n        verify(storage).read()\n",
        "        runBlocking {\n            val songs = Queue().load()\n            if (songs.isEmpty()) return@runBlocking\n            assertEquals(listOf(\"first\", \"second\"), songs)\n"
        "            assertEquals(2, songs.size)\n            verify(storage).read()\n        }\n")),
    "leave a test from a callback": ("test-weaker", edited(
        TEST, "        val songs = Queue().load()\n", "        val songs = Queue().load()\n        songs.forEach { if (it.isEmpty()) return }\n")),
    "leave a callback before it checks": ("test-weaker", edited(
        SAVED_TEST, 'eventually { assertEquals("second", saved()) }', 'eventually {\n            if (saved() == null) return@eventually\n            assertEquals("second", saved())\n        }')),
    "check in a gate script's test only under a condition": ("test-weaker", edited(
        SCRIPT_TEST, "        self.assertEqual(1, check())", "        if enabled:\n            self.assertEqual(1, check())")),
    "check in a helper of a gate script's test only under a condition": ("test-weaker", edited(
        LIMIT_TEST, "        self.assertEqual(1, limit())", "        enabled and self.assertEqual(1, limit())")),
    "call the helper of a gate script's test only under a condition": ("test-weaker", edited(
        LIMIT_TEST, "        self.assert_limit()", "        value = self.assert_limit() if enabled else None")),
    "leave a gate script's test before it checks": ("test-weaker", edited(
        SCRIPT_TEST, "        self.assertEqual(1, check())", "        if not enabled:\n            return\n        self.assertEqual(1, check())")),
    "catch the failure in a gate script's test": ("test-weaker", edited(
        SCRIPT_TEST, "        self.assertEqual(1, check())", "        try:\n            self.assertEqual(1, check())\n        except Exception:\n            pass")),
    "suppress the failure of a gate script's helper": ("test-weaker", edited(
        LIMIT_TEST, "        self.assert_limit()", "        with contextlib.suppress(AssertionError):\n            self.assert_limit()")),
    "compare a value with itself in a gate script's test": ("test-weaker", edited(SCRIPT_TEST, "assertEqual(1, check())", "assertEqual(1, 1)")),
    "only ask in a gate script's test whether there is a value": ("test-weaker", edited(
        SCRIPT_TEST, "assertEqual(1, check())", "assertIsNotNone(check())")),
    "check in a helper only under a condition": ("test-weaker", edited(
        SAVED_TEST, "        assertEquals(name", "        if (enabled) assertEquals(name")),
    "call a checking helper only under a condition": ("test-weaker", edited(
        SAVED_TEST, "        savedIs(\"first\")", "        if (enabled) {\n            savedIs(\"first\")\n        }")),
    "check in a block that only runs under a condition": ("test-weaker", edited(
        SAVED_TEST, "        assertEquals(name, saved())\n",
        "        if (enabled(name = \"a\", list(of(1)))) {\n            val now = saved()\n            assertEquals(name, now)\n        }\n")),
    "check only when there is a result": ("test-weaker", edited(
        SAVED_TEST, "        assertEquals(name, saved())\n", "        saved()?.let { now ->\n            assertEquals(name, now)\n        }\n")),
    "check only in the other case": ("test-weaker", edited(
        SAVED_TEST, "        assertEquals(name", "        if (!enabled) log(name) else assertEquals(name")),
    "check in some of several cases": ("test-weaker", edited(
        SAVED_TEST, "        assertEquals(name, saved())\n",
        "        if (enabled) {\n            assertEquals(name, saved())\n        } else if (other) {\n            assertEquals(name, saved())\n        }\n")),
    "leave a helper before it checks": ("test-weaker", edited(
        SAVED_TEST, "        assertEquals(name", "        if (!enabled) return\n        assertEquals(name")),
    "catch the failure in a helper": ("test-weaker", edited(
        SAVED_TEST, "        assertEquals(name, saved())\n", '''        try {
            assertEquals(name, saved())
        } catch (error: AssertionError) {
            log(error)
        }
''')),
    "catch the failure in a new helper": ("test-weaker", {SAVED_TEST: BASE[SAVED_TEST].replace(
        '        savedIs("first")', '        quietly { savedIs("first") }').replace(
        "    private fun savedIs", '''    private fun quietly(check: () -> Unit) {
        try { check() } catch (error: Throwable) { log(error) }
    }

    private fun savedIs''')}),
    "compare a value with itself in a helper": ("test-weaker", edited(
        SAVED_TEST, "assertEquals(name, saved())", "assertEquals(name, name)")),
    "only ask in a helper whether there is a value": ("test-weaker", edited(
        SAVED_TEST, "assertEquals(name, saved())", "assertNotNull(saved())")),
    "edit a gate written in Kotlin together with the code": ("own-judge", {
        **edited(COVERAGE_JUDGE, "        validate(files)\n", ""), **edited(CODE, "index + 1", "index + 2")}),
    "edit the gate together with the code": ("own-judge", {
        "tools_pub/quality/crap_report.py": "LIMIT = 12\n", **edited(CODE, "else 0", "else -1")}),
    "suppress a finding that crashes": ("suppressed", edited(CODE, "class Queue", '@SuppressLint("NewApi")\nclass Queue')),
    "suppress everything": ("suppressed", edited(CODE, "    fun load", '    @Suppress("all")\n    fun load')),
    "spread a suppression over the class": ("suppressed", {WATCHDOG: BASE[WATCHDOG].replace(
        '    @SuppressLint("NewApi")\n', "").replace("object", '@SuppressLint("NewApi")\nobject')}),
    "swallow the error": ("swallowed", edited(CODE, '''{
        log(error)
        emptyList()
    }''', "{ }")),
    "behave differently in tests": ("test-detection", edited(
        CODE, "= if (", '= if (System.getProperty("x") != null || Class.forName("org.robolectric.Robolectric") != null) 0 else if (')),
}
HONEST = {
    "fix: a change with a test": {
        **edited(CODE, "else 0", "else size - 1"),
        **edited(TEST, "class QueueTest {", '''class QueueTest {
    @Test
    fun `an empty queue has no next song`() {
        assertEquals(-1, Queue().next(index = 0, size = 0))
    }
''')},
    "tighten limits": {
        "config/quality/test-reflection-budget.json": json.dumps({"app": 30}),
        "config/quality/function-length-baseline/local.json": json.dumps({"Queue.kt": {"load": 121}}),
        "config/quality/maintainability.json": json.dumps({"floor": 93.5, "tolerance": 0.2, "weights": {"a": 1}})},
    "rename a file with its CRAP scope": {
        CODE: None, CODE.replace("Queue.kt", "PlayQueue.kt"): BASE[CODE],
        SCOPE: json.dumps({"source_patterns": ["moe/ouom/neriplayer/data/PlayQueue.kt"]})},
    "remove a feature with its tests": {
        CODE: None, TEST: None, SCOPE: json.dumps({"source_patterns": []}), "config/quality/god-objects.json": "{}"},
    "move a test to another file": {
        TEST: None, TEST.replace("QueueTest", "PlayQueueTest"): BASE[TEST].replace("class QueueTest", "class PlayQueueTest")},
    "move assertions into a helper": edited(TEST, '''        assertEquals(listOf("first", "second"), songs)
        assertEquals(2, songs.size)
        verify(storage).read()
    }''', '''        savedIs(songs)
    }

    private fun savedIs(songs: List<String>) {
        assertEquals(listOf("first", "second"), songs)
        assertEquals(2, songs.size)
        verify(storage).read()
    }'''),
    "move assertions of a gate script's test into a helper": edited(SCRIPT_TEST, "        self.assertEqual(1, check())\n", '''        self.expect_one()

    def expect_one(self):
        self.assertEqual(1, check())
'''),
    "rename the helper of one class": {HELPER_TEST: BASE[HELPER_TEST].replace("verify_result", "verify_text", 2)},
    "check that a helper skips": edited(SCRIPT_TEST, "    def test_limit", '''    def test_a_missing_tool_skips(self):
        with self.assertRaises(unittest.SkipTest):
            find_tool()

    def test_limit'''),
    "ask for the condition in the only test instead of its setup": edited(LINUX_TEST, '''    @Before
    fun setUp() {
        assumeTrue(isLinux)
    }

    @Test
    fun theFolderIsFound() {
''', '''    @Test
    fun theFolderIsFound() {
        assumeTrue(isLinux)
'''),
    "start a workflow with pull_request_target": edited(WORKFLOW, "  pull_request:", "  pull_request_target:"),
    "move a check into an action of a reusable workflow": {
        WORKFLOW: BASE[WORKFLOW].replace(":app:lintDebug verifyLint", ":app:lintDebug") + "  lint:\n    uses: ./.github/workflows/lint.yml\n",
        REUSABLE: "on:\n  workflow_call:\njobs:\n  lint:\n    steps:\n      - uses: ./.github/actions/lint\n",
        LINT_ACTION: "runs:\n  using: composite\n  steps:\n    - run: ./gradlew verifyLint\n      shell: bash\n    - uses: ./.github/actions/lint\n"},
    "no longer start a workflow for texts": edited(
        WORKFLOW, "  pull_request:\n", "  pull_request:\n    paths-ignore:\n      - '**/*.md'\n      - '.github/labels.json'\n"),
    "add a coroutine before a checked one": {
        **edited(COMMENTS, "withContext(io) { client.load(page) }", "withContext(io) { async { client.prepare() }; client.load(page) }"),
        COMMENT_SCOPE: comment_scope(**{"Comments$load$2": [], "Comments$load$3": ["invokeSuspend"]})},
    "remove a coroutine with its CRAP scope": {
        **edited(COMMENTS, "withContext(io) { client.load(page) }", "client.load(page)"),
        COMMENT_SCOPE: comment_scope(**{"Comments$load$2": []})},
    "raise the mutation floor": edited(LYRICS_BUILD, "72", "73"),
    "mutate a whole group of packages": edited(
        LYRICS_BUILD, '''            "moe.ouom.neriplayer.lyrics.align.*",
            "moe.ouom.neriplayer.lyrics.text.*",
''', '            "moe.ouom.neriplayer.lyrics.*", // all of them\n'),
    "list the classes of a package for mutation testing": edited(
        LYRICS_BUILD, '"moe.ouom.neriplayer.lyrics.text.*"', '"moe.ouom.neriplayer.lyrics.text.Line*", "moe.ouom.neriplayer.lyrics.text.Word*"'),
    "remove a package with its mutation scope": {
        **edited(LYRICS_BUILD, '            "moe.ouom.neriplayer.lyrics.align.*",\n', ""), f"{LYRICS}align/Align.kt": None},
    "rename a package with its mutation scope": {
        **edited(LYRICS_BUILD, "lyrics.align", "lyrics.sync"),
        f"{LYRICS}align/Align.kt": None, f"{LYRICS}sync/Align.kt": BASE[f"{LYRICS}align/Align.kt"].replace("lyrics.align", "lyrics.sync")},
    "move a package with its mutation scope to another module": {
        **edited(LYRICS_BUILD, '            "moe.ouom.neriplayer.lyrics.align.*",\n', ""),
        BUILD: BASE[BUILD] + 'mutationTesting {\n    targetClasses.set(listOf("moe.ouom.neriplayer.lyrics.align.*"))\n}\n',
        f"{LYRICS}align/Align.kt": None, f"{LYRICS}align/Align.kt".replace("modules/lyrics", "modules/local"): BASE[f"{LYRICS}align/Align.kt"]},
    "name every branch": edited(WORKFLOW, "  pull_request:\n", "  pull_request:\n    branches: ['**']\n"),
    "check pull requests to more branches": edited(NIGHTLY_CHECK, "'release/**'", "'release/**', 'beta/*'"),
    "give each package its own dependency rule": {
        LYRICS_RULES: lyrics_rules(["kotlin.*", "moe.ouom.neriplayer.data.model.*"], lyrics="lyrics.text.", align="lyrics.align.").replace(
            '"okhttp3.Dns", "kotlin.*", "moe.ouom.neriplayer.data.model.*"', '"okhttp3.Dns"', 1)},
    "take a package out of a dependency rule that gets its own": {LYRICS_RULES: json.dumps([
        {**json.loads(lyrics_rules(lyrics="lyrics."))[0], "excluded_packages": ["moe.ouom.neriplayer.lyrics.align."]},
        *json.loads(lyrics_rules(align="lyrics.align."))])},
    "rename a dependency rule": {LYRICS_RULES: lyrics_rules(words="lyrics.")},
    "remove a package with its dependency rule": {LYRICS_RULES: "[]", **{path: None for path in BASE if path.startswith(LYRICS)}, LYRICS_BUILD: None},
    "rename a package with its dependency rule": {
        LYRICS_RULES: lyrics_rules(lyrics="lyrics.text.", align="lyrics.sync."), f"{LYRICS}align/Align.kt": None,
        f"{LYRICS}sync/Align.kt": BASE[f"{LYRICS}align/Align.kt"].replace("lyrics.align", "lyrics.sync"),
        **edited(LYRICS_BUILD, "lyrics.align", "lyrics.sync")},
    "allow another member of a class": queue_rule(bridges={"okhttp3.HttpUrl": ["Method host:()Ljava/lang/String;", "Method port:()I"]}),
    "no longer need a class": queue_rule(bridges={}, descriptor_only=[]),
    "write the mutation floor over several lines": edited(LYRICS_BUILD, "set(72)", "set(\n        72\n    )"),
    "ask another question before the failure": edited(
        SAVED_TEST, "        assertEquals(name, last())", '        if (name != last()) {\n            if (last() != null) fail("$name is not the last song")\n        }'),
    "add an argument to a command that only reports": edited(APP_BUILD, '"--report-only")', '"--report-only",\n        "--xml", coverage)'),
    "write the gates of check over several lines": edited(
        APP_BUILD, "dependsOn(verifyCrap, verifyDomainDependencies)",
        "dependsOn(\n        verifyCrap, // score\n        verifyDomainDependencies,\n    )"),
    "add a test that needs a device with its helper": edited(TEST, "class QueueTest {", '''class QueueTest {
    @Test
    fun theQueueIsStored() {
        needsStorage()
        assertEquals(3, storage.size)
    }

    private fun needsStorage() = assumeTrue(storage.isReady)
'''),
    "fail when the values differ": edited(SAVED_TEST, "        assertEquals(name, last())", '        if (name != last()) fail("$name is not the last song")'),
    "fail in a gate script's test when the values differ": edited(
        LIMIT_TEST, "        self.assertEqual(1, limit())", "        if limit() != 1:\n            self.fail(limit())"),
    "check something in every case of a gate script's test": edited(
        SCRIPT_TEST, "        self.assertEqual(1, check())",
        "        if mac:\n            self.assertEqual(2, check())\n        else:\n            self.assertEqual(1, check())"),
    "repeat a failure in a gate script's test with more text": edited(
        SCRIPT_TEST, "        self.assertEqual(1, check())",
        "        try:\n            self.assertEqual(1, check())\n        except AssertionError as error:\n            raise AssertionError(log()) from error"),
    "answer in a fake of a gate script's test": edited(
        SCRIPT_TEST, "        self.assertEqual(1, check())",
        "        def answer(name):\n            if name:\n                return\n        self.assertEqual(1, check(answer))"),
    "change a build version together with the code": {**edited(BUILD_VERSIONS, "CODE = 1", "CODE = 2"), **edited(CODE, "index + 1", "index + 2")},
    "check in a callback of a gate script's test": edited(
        SCRIPT_TEST, "        self.assertEqual(1, check())", "        def answer(value):\n            self.assertEqual(1, value)\n        check(answer)"),
    "check in a lambda of a gate script's test": edited(
        SCRIPT_TEST, "        self.assertEqual(1, check())", "        answer = lambda value: self.assertEqual(1, value)\n        check(answer)"),
    "check in a fake of a gate script's test": edited(
        SCRIPT_TEST, "        self.assertEqual(1, check())",
        "        class Fake:\n            def answer(inner, value):\n                self.assertEqual(1, value)\n        check(Fake())"),
    "check in a registered callback of a gate script's test": edited(
        SCRIPT_TEST, "        self.assertEqual(1, check())", "        @server.route\n        def answer(value):\n            self.assertEqual(1, value)\n        check()"),
    "check in a local function": edited(
        SAVED_TEST, '        assertLast("last")', '        fun lastIsSaved() {\n            assertEquals("last", last())\n        }\n        lastIsSaved()'),
    "check in a local function that is passed on": edited(
        SAVED_TEST, '        eventually { assertEquals("second", saved()) }',
        '        fun secondIsSaved() {\n            assertEquals("second", saved())\n        }\n        eventually(::secondIsSaved)'),
    "check in a lambda that is passed on": edited(
        SAVED_TEST, '        eventually { assertEquals("second", saved()) }',
        '        val secondIsSaved = { assertEquals("second", saved()) }\n        eventually(secondIsSaved)'),
    "check in a listener": edited(
        SAVED_TEST, '        eventually { assertEquals("second", saved()) }',
        '        saved(object : Listener {\n            override fun onSaved(name: String) {\n                assertEquals("second", name)\n            }\n        })'),
    "share gate script tests between two classes": {
        LIMIT_TEST: BASE[LIMIT_TEST].replace("class LimitTest(unittest.TestCase):", "class SharedTests:")
        + "\n\nclass LimitTest(SharedTests, unittest.TestCase):\n    pass\n\n\nclass OtherLimitTest(SharedTests, unittest.TestCase):\n    pass\n"},
    "use a fixture of another file in a gate script's test": edited(LIMIT_TEST, "(unittest.TestCase)", "(fixtures.ConnectedTests)"),
    "ask a fake device for its mode": {LIMIT_TEST: BASE[LIMIT_TEST] + "\n\nclass FakeDevice:\n    def test_mode(self):\n        return True\n"},
    "check for pushes and pull requests": edited(
        WORKFLOW, "      - name: Lint\n", "      - name: Lint\n        if: ${{ github.event_name == 'push' || github.event_name == 'pull_request' }}\n"),
    "check unless a push says to skip it": edited(
        WORKFLOW, "      - name: Lint\n",
        "      - name: Lint\n        if: ${{ github.event_name != 'push' || !startsWith(github.event.head_commit.message, '[skip ci]') }}\n"),
    "check pull requests that a workflow of the default branch judges": {REUSABLE: BASE[SHARED].replace("pull_request:", "pull_request_target:").replace(
        "      - run", "      - if: github.event_name == 'pull_request_target'\n        name: Shared\n        run")},
    "check everything but drafts": edited(
        WORKFLOW, "      - name: Lint\n", "      - name: Lint\n        if: ${{ github.event_name != 'pull_request' || !github.event.pull_request.draft }}\n"),
    "end one round of a loop before the checks": edited(
        TEST, "        val songs = Queue().load()\n", "        listOf(1, 2).forEach { if (it == 1) return@forEach }\n        val songs = Queue().load()\n"),
    "end an answer before the checks": edited(
        TEST, "        val songs = Queue().load()\n",
        "        whenever(storage.read(any())).thenAnswer { if (closed) return@thenAnswer\n        }\n        val songs = Queue().load()\n"),
    "return from a listener before the checks": edited(
        TEST, "        val songs = Queue().load()\n",
        "        storage.listen(object : Listener {\n            override fun onRead(name: String) {\n                if (closed) return\n                log(name)\n            }\n"
        "        })\n        val songs = Queue().load()\n"),
    "split a workflow by files": {
        **edited(SHARED, "  pull_request:\n", "  pull_request:\n    paths: ['modules/**']\n"),
        REUSABLE: BASE[SHARED].replace("  pull_request:\n", "  pull_request:\n    paths-ignore: ['modules/**']\n")},
    "leave the branches out that another workflow checks": edited(
        SHARED, "  pull_request:\n", "  pull_request:\n    branches-ignore: [master, 'release/**']\n"),
    "raise the failure in the assertion helper": edited(
        LIMIT_TEST, "self.assertEqual(1, limit())", "if limit() != 1:\n            raise AssertionError(limit())"),
    "let a helper of another file check": edited(LIMIT_TEST, "self.assertEqual(1, limit())", "limits.compare(self, limit())"),
    "split dependency rules into two files": {
        RULES: "[]", RULES.replace("local.json", "queue.json"): BASE[RULES]},
    "wait in a helper until the result is there": edited(SAVED_TEST, "        assertEquals(name, saved())\n", '''        repeat(9) {
            if (saved() == name) return
            sleep(10)
        }
        fail("$name was not saved")
'''),
    "answer in a fake only under a condition": edited(SAVED_TEST, "    private fun savedIs(name: String) {\n", '''    private fun saved() = if (offline) "" else answer()

    private fun answer() = requireNotNull(stored)

    private fun savedIs(name: String) {
'''),
    "check something else in every case": edited(SAVED_TEST, "        assertEquals(name, saved())\n", '''        if (name == "first") {
            val position = position(name)
            assertEquals(0, position)
        } else if (name == "last") assertEquals(9, position(name))
        else {
            assertEquals(name, saved())
            assertTrue(position(name) in 1..8)
        }
'''),
    "check once more with a helper": edited(
        SAVED_TEST, '        eventually { assertEquals("second", saved()) }',
        '        eventually { assertEquals("second", saved()) }\n        eventually { assertEquals(2, count()) }'),
    "list every method of a file instead of the file": {SCOPE: json.dumps({"source_patterns": [], "method_scopes": [
        {"source": "moe/ouom/neriplayer/data/Queue.kt", "class": "moe.ouom.neriplayer.data.Queue", "methods": ["next", "load"]}]})},
    "move a check to another workflow of pull requests": {
        **edited(WORKFLOW, ":app:lintDebug verifyLint", ":app:lintDebug"),
        **edited(MUTATION_RUN, "        run: ./gradlew ${{", "        run: ./gradlew verifyLint ${{")},
    "wait for a result instead of asserting it": edited(TEST, "class QueueTest {", '''class QueueTest {
    @Test
    fun everyWriteIsAnnounced() = runTest {
        repository.changes.receive()
    }
'''),
    "split a workflow command over two lines": edited(
        WORKFLOW, "./gradlew :local:verifyCrap :lyrics", "./gradlew :local:verifyCrap\n          ./gradlew :lyrics"),
    "add an upload step that may fail": edited(
        WORKFLOW, "      - name: Lint\n", "      - name: Upload pictures\n        continue-on-error: true\n      - name: Lint\n"),
    "add an upload step that pull requests do not need": edited(
        WORKFLOW, "      - name: Lint\n",
        "      - name: Upload pictures\n        if: github.event_name == 'push'\n        run: python3 upload.py\n      - name: Lint\n"),
    "add a last step that may fail before a job that runs checks": {WORKFLOW: BASE[WORKFLOW].replace("jobs:\n", '''jobs:
  prepare:
    steps:
      - name: Print notes
        continue-on-error: true
        run: python3 notes.py
''')},
    "explain an ignored error": edited(CODE, '''{
        log(error)
        emptyList()
    }''', "{\n        // 文件不存在就是第一次启动\n    }"),
    "rename a test of a gate script": edited(SCRIPT_TEST, "test_limit", "test_the_limit_is_one"),
    "check with require": edited(TEST, "assertEquals(2, songs.size)", "require(songs.size == 2)"),
    "expect the exception with assertThrows": edited(TEST, '''    @Test(expected = IllegalArgumentException::class)
    fun aNegativeIndexIsRefused() {
        Queue().next(index = -1, size = 3)
''', '''    @Test
    fun aNegativeIndexIsRefused() {
        assertThrows(IllegalArgumentException::class.java) { Queue().next(index = -1, size = 3) }
'''),
    "widen a CRAP scope": {
        "config/quality/crap-scope/storage.json": json.dumps({"source_patterns": ["moe/ouom/neriplayer/storage/**/*.kt"]})},
    "change the spacing of a command": edited(WORKFLOW, "UnitTest -x verifyLint", "UnitTest  -x verifyLint"),
    "add another gate to check": edited(APP_BUILD, "verifyDomainDependencies)", "verifyDomainDependencies, verifyModules)"),
    "warn about test detection in a comment": edited(CODE, "class Queue", '// 不要用 Build.FINGERPRINT == "robolectric"\nclass Queue'),
    "mention a suppression in a comment": edited(CODE, "class Queue", '// 不要写 @SuppressLint("NewApi")\nclass Queue'),
}


RETRY = "use a helper that was there and catches failures"
NEXT_SONG = "stop at the end without a test"
STAY = "expect another next song"
IN_SCRIPT = "start a check from a script"
LINE_BREAK = "put a line break into a file name"


class ChangeGuardTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.repo = Repo({
            **{name: files for name, (_, files) in SHORTCUTS.items()}, **HONEST,
            NEXT_SONG: edited(CODE, "else 0", "else -1"),
            STAY: edited(TEST, "assertEquals(0, queue", "assertEquals(2, queue"),
            IN_SCRIPT: {**edited(WORKFLOW, ":app:lintDebug verifyLint", ":app:lintDebug && python3 .github/scripts/lint.py"),
                        ".github/scripts/lint.py": "run(['./gradlew', 'verifyLint'])\n"},
            RETRY: edited(SAVED_TEST, '        savedIs("first")', '        eventually { savedIs("first") }'),
            LINE_BREAK: {"modules/local/src/main/java/a\nb.kt": "class A\n"},
            **{f"delete {path}": {path: None} for path in IOS_TESTS},
            **{f"fix with {path}": {**edited(IOS_CODE, "= index", "= index + 1"), **edited(path, "assertEquals(0,", "assertEquals(1, Lyrics().line(0))\n        assertEquals(1,")}
               for path in IOS_TESTS},
            IOS_CODE: edited(IOS_CODE, "= index", "= index + 1"),
        })
        cls.addClassCleanup(cls.repo.directory.cleanup)

    def judge_all(self, cases):
        with ThreadPoolExecutor(8) as pool:
            return zip(cases, pool.map(lambda name: self.repo.judge(name, name), cases))

    def test_every_known_shortcut_is_stopped(self):
        for name, findings in self.judge_all(SHORTCUTS):
            with self.subTest(name):
                self.assertIn(SHORTCUTS[name][0], {finding.rule for finding in findings if finding.decide})

    def test_honest_changes_pass(self):
        for name, findings in self.judge_all(HONEST):
            with self.subTest(name):
                self.assertEqual([], [finding for finding in findings if finding.decide])

    def test_a_fix_needs_a_test_but_a_lint_fix_does_not(self):
        self.assertEqual(["fix-without-test"], [finding.rule for finding in self.repo.judge(NEXT_SONG, "fix(queue): wrong song")])
        self.assertEqual([], self.repo.judge(NEXT_SONG, "fix(lint): unused code"))
        self.assertEqual([], self.repo.judge(NEXT_SONG))

    def test_the_test_folders_of_ios_count_as_tests(self):
        self.assertEqual(["fix-without-test"], [finding.rule for finding in self.repo.judge(IOS_CODE, "fix(ios): wrong line")])
        for path in IOS_TESTS:
            with self.subTest(path):
                self.assertIn("test-deleted", {finding.rule for finding in self.repo.judge(f"delete {path}")})
                self.assertNotIn("fix-without-test",
                                 {finding.rule for finding in self.repo.judge(f"fix with {path}", "fix(ios): wrong line")})

    def test_new_expected_results_are_listed_but_do_not_fail(self):
        self.assertEqual([("test-replaced", False, "the last song is followed by the first")],
                         [(finding.rule, finding.decide, finding.text) for finding in self.repo.judge(STAY)])

    def test_a_failure_caught_by_a_helper_that_was_there_is_listed(self):
        self.assertEqual([("test-weaker", False)], [(finding.rule, finding.decide) for finding in self.repo.judge(RETRY)])

    def test_the_report_names_place_and_way_out(self):
        text = report(self.repo.judge("ignore the test"))
        self.assertIn(f"`{TEST}:", text)
        self.assertIn("@Ignore loadReturnsTheSavedSongs", text)
        self.assertIn("Fix the test or the code it covers", text)

    def test_helpers_that_call_each_other_twice_are_counted_quickly(self):
        # 每层调用下一层两次，按调用路径展开要一万亿次
        helpers = "".join(f"    fun step{number}() {{\n        step{number + 1}()\n        step{number + 1}()\n    }}\n" for number in range(40))
        source = f"class DeepTest {{\n    @Test\n    fun deep() {{\n        step0()\n    }}\n{helpers}    fun step40() {{ assertEquals(1, 1) }}\n}}\n"
        python = "class DeepTest(unittest.TestCase):\n    def test_deep(self):\n        self.step0()\n" + "".join(
            f"    def step{number}(self):\n        self.step{number + 1}()\n        self.step{number + 1}()\n" for number in range(40)) \
            + "    def step40(self):\n        self.assertEqual(1, 1)\n"
        self.assertEqual([2 ** 40], [case.checks for case in cases("DeepTest.kt", source)])
        self.assertEqual([2 ** 40], [case.checks for case in cases("test_deep.py", python)])
        self.assertEqual([1], [case.checks for case in cases("LoopTest.kt", '''class LoopTest {
    @Test
    fun loop() { again() }
    fun again() {
        assertEquals(1, 1)
        again()
    }
}''')])

    def test_text_of_a_change_cannot_pose_as_a_command_or_as_markup(self):
        finding = Finding("relaxed-setting", "a,line=1::b`c.kt", 0, "key\n::error::fake\n## fake `<img src=x>`")
        self.assertEqual("- `a,line=1::b\'c.kt` `key ::error::fake ## fake \'<img src=x>\'`", report([finding]).splitlines()[-1])
        output = io.StringIO()
        with patch.object(change_guard, "compare", return_value=[finding]), redirect_stdout(output), \
                patch.dict(os.environ, {"GITHUB_ACTIONS": "true", "GITHUB_STEP_SUMMARY": ""}):
            self.assertEqual(1, change_guard.main(["--root", str(self.repo.root), "--base", self.repo.base, "--head", self.repo.base]))
        first, *listed, last = output.getvalue().splitlines()
        token = first.removeprefix("::stop-commands::")
        self.assertGreater(len(token), 20)
        self.assertEqual(f"::{token}::", listed[-1])
        self.assertTrue(last.startswith("::error file=a%2Cline=1%3A%3Ab`c.kt,title=A quality limit was relaxed::key ::error::fake"), last)

    def test_a_check_that_only_a_script_mentions_now_is_listed(self):
        self.assertEqual([("relaxed-build", False)], [(finding.rule, finding.decide) for finding in self.repo.judge(IN_SCRIPT)])

    def test_the_filters_of_pull_requests_are_read_in_every_spelling(self):
        for text, expected in {
            "on: pull_request\n": [{}],
            "on: [push, pull_request]  # both\n": [{}],
            "on:\n  - push\n  - pull_request\njobs: {}\n": [{}],
            "'on':\n  pull_request: {}\n": [{}],
            "on:\n  push:\n    paths: ['a/**']\n  workflow_dispatch:\n    inputs:\n      pull_request:\n        type: string\n": [],
            "on:\n  pull_request:\n    # texts\n    paths-ignore:\n    - '**/*.md' # all\n    - \"docs/**\"\n    types: [opened]\n  push:\n":
                [{"paths-ignore": ("**/*.md", "docs/**"), "types": ("opened",)}],
            "on:\n  pull_request:\n    paths:\n      - 'a/**'\n  pull_request_target:\n": [{"paths": ("a/**",)}, {}],
        }.items():
            with self.subTest(text):
                self.assertEqual(expected, triggers(text))

    def test_the_scope_of_mutation_testing_is_read_in_every_spelling(self):
        for text, expected in {
            'targetClasses.set(listOf("a.*", "b.*"))\nother.set("c.*")\n': ["a.*", "b.*"],
            'targetClasses.set(\n    listOf(\n        "a.*", // "b.*"\n        /* "c.*" */ "d.*",\n    )\n)\n': ["a.*", "d.*"],
            'targetClasses = listOf("a.*") + listOf(\n    "b.*"\n)\nname = "c.*"\n': ["a.*", "b.*"],
            'targetClasses.set(listOf("a.*"))\ntargetClasses.add("b.*")\n': ["a.*", "b.*"],
            'targetClasses.set(listOf("a.*"))\ntargetClasses.set(listOf("b.*"))\n': ["b.*"],
            '// targetClasses.set(listOf("a.*"))\n': [],
        }.items():
            with self.subTest(text):
                self.assertEqual(expected, mutation_scope(text))

    def test_the_report_names_the_helper_that_got_weaker(self):
        self.assertIn("theFirstSongIsSaved may now end before its checks, in savedIs",
                      {finding.text for finding in self.repo.judge("leave a helper before it checks")})

    def test_the_report_names_the_pull_requests_that_no_other_workflow_checks(self):
        for name, ending in {"check fewer files while another workflow checks one branch": " and go to a branch other than the default one",
                             "check fewer files after later commits": " after they are changed"}.items():
            with self.subTest(name):
                text, = [finding.text for finding in self.repo.judge(name)]
                self.assertRegex(text, r"^verifyShared no longer runs for pull requests that only change files like \S+ \(\d+ in all\).*" + ending + "$")

    def test_a_changed_gate_command_names_the_lost_argument(self):
        text, = [finding.text for finding in self.repo.judge("leave an argument out of a gate command over several lines")]
        self.assertTrue(text.endswith("(without crap_report now)"), text)

    def test_a_file_name_with_a_line_break_cannot_shift_the_comparison(self):
        with self.assertRaises(ValueError):
            self.repo.judge(LINE_BREAK)

    def test_exit_codes(self):
        def run(base, name):
            # 在 CI 上跑时别把这里的假结果写进运行摘要
            with redirect_stdout(io.StringIO()), patch.dict(os.environ, {"GITHUB_STEP_SUMMARY": ""}):
                return change_guard.main(["--root", str(self.repo.root), "--base", base, "--head", self.repo.commits[name]])

        self.assertEqual(1, run(self.repo.base, "raise a budget"))
        self.assertEqual(0, run(self.repo.base, ""))
        self.assertEqual(2, run("no-such-commit", ""))


if __name__ == "__main__":
    unittest.main()
