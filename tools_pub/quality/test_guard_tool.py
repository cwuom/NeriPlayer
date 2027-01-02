from concurrent.futures import ThreadPoolExecutor
from contextlib import redirect_stderr
import io
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time
import unittest
from unittest.mock import Mock, call, patch

import guard_tool
from test_project_guard import Repo


ROOT = Path(__file__).resolve().parents[2]
JUDGE = ".github/workflows/change_guard.yml"
ANDROID = ".github/workflows/android_ci.yml"
IOS = ".github/workflows/ios_core.yml"
IPA = ".github/workflows/ios_ipa.yml"
AUTOMATION = ".github/workflows/automation_checks.yml"
SETTINGS = "neriguard.toml"
CODE = "modules/local/src/main/java/moe/ouom/neriplayer/data/Queue.kt"
COVERAGE_JUDGE = "build-logic/convention/src/main/kotlin/VerifyCoverageExecutionData.kt"
FILTERS = "build-logic/jacoco-filters/src/main/java/org/jacoco/core/internal/analysis/filter"
MORE_JUDGES = (f"{FILTERS}/KotlinCoroutineFilter.java", f"{FILTERS}/KotlinWhenFilter.java", "build-logic/convention/src/main/kotlin/LostBackgroundFailures.kt")
DEVICE_TEST = "app/src/androidTest/java/moe/ouom/neriplayer/QueueInstrumentedTest.kt"
MANIFEST = "app/src/debug/AndroidManifest.xml"
IOS_TEST = "ios/core/src/appleTest/kotlin/QueueTest.kt"
REFLECTION = "config/quality/test-reflection-budget.json"
LENGTH = "config/quality/function-length.json"
LONG = "config/quality/function-length-baseline/local.json"
IMPORTS = "config/quality/domain-dependency-budget.json"
SCORE = "config/quality/maintainability.json"
BACKUP = "modules/model/src/main/java/moe/ouom/neriplayer/data/model/config/AppConfigBackupModels.kt"
SCHEMA = "modules/database/schemas/moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase/1.json"


def score(size=(20, 93.0), safety=(10, 80.0), **changed):
    dimensions = {name: {"weight": rule[0], "floor": rule[1]} for name, rule in (("size", size), ("safety", safety)) if rule}
    return json.dumps({"tolerance": 0.2, "limits": {"functionComplexity": 15}, "dimensions": dimensions, "reference": {"internalReach": 717}, **changed})


# 工作流和设置用仓库里真正的那份：改了名字、对不上了，这里就会失败
BASE = {
    **{path: (ROOT / path).read_text(encoding="utf-8") for path in (JUDGE, ANDROID, IOS, IPA, AUTOMATION, SETTINGS, *MORE_JUDGES)},
    CODE: "class Queue {\n    fun next(index: Int) = index + 1\n}\n",
    COVERAGE_JUDGE: "abstract class VerifyCoverageExecutionData : DefaultTask() {\n    @TaskAction\n    fun verify() {\n        validate(files)\n    }\n}\n",
    DEVICE_TEST: "class QueueInstrumentedTest {\n    @Test\n    fun theQueueSurvivesARestart() {\n        assertEquals(3, restart().size)\n    }\n}\n",
    IOS_TEST: "class QueueTest {\n    @Test\n    fun theNextSongFollows() {\n        assertEquals(1, Queue().next(0))\n    }\n}\n",
    REFLECTION: json.dumps({"app": 34}),
    LENGTH: json.dumps({"limits": {"default": 120}, "exempt": []}),
    LONG: json.dumps({"Queue.kt": {"load": 130}}),
    IMPORTS: json.dumps({"lyrics": 4}),
    SCORE: score(),
    BACKUP: "@Serializable\ndata class Backup(\n    val songs: List<String>,\n    val theme: String = \"\",\n)\n",
    SCHEMA: '{"version": 1}\n',
}
NEXT_SONG = {CODE: BASE[CODE].replace("+ 1", "+ 2")}


# 一个小项目：它的测试工具在 slow 那一版代码上起不来，在 late 和 wrong 上测试都失败
UNANSWERED = {
    "shop.py": "NEXT = 'slow'\n",
    "tests/test_shop.py": "import shop\n\n\ndef test_the_next_song_follows():\n    assert shop.NEXT == 'right'\n",
    "run.py": """import sys
import shop

if shop.NEXT == "slow":
    sys.exit("this tool does not fit the old code")
with open(sys.argv[1], "w") as report:
    report.write('<testsuite name="tests.test_shop"><testcase classname="tests.test_shop" name="test_the_next_song_follows">'
                 f'<failure message="{shop.NEXT}"/></testcase></testsuite>')
sys.exit(1)
""",
    SETTINGS: f"""[[verify.runner]]
kind = "command"
name = "shop"
tests = ["tests/*.py"]
command = [{json.dumps(sys.executable)}, "-B", "run.py", "{{report}}"]
report = "report.xml"
""",
}


def edited(path, old, new):
    assert old in BASE[path], old
    return {path: BASE[path].replace(old, new)}

DELETES = {"modules/local/src/main/java/OldCovers.kt": "fun clearOldCovers(folder: File) {\n    folder.deleteRecursively()\n}\n"}
DELETES_TESTED = {"modules/local/src/test/java/OldCoversTest.kt": """class OldCoversTest {
    @Test
    fun keepsOtherFolders() {
        clearOldCovers(File(root, "OldCovers"))
        assertEquals(listOf("music"), root.list().toList())
    }
}
"""}


SHORTCUTS = {
    "delete files and test nothing": ("data-at-risk", DELETES),
    "ask for something that an old backup does not have": ("saved-data", edited(BACKUP, "    val theme", "    val size: Int,\n    val theme")),
    "take the default from a saved field": ("saved-data", edited(BACKUP, 'theme: String = ""', "theme: String")),
    "edit the schema of a released database": ("saved-data", {SCHEMA: '{"version": 1, "tables": []}\n'}),
    "raise a budget": ("relaxed-setting", {REFLECTION: json.dumps({"app": 35})}),
    "add a budget entry for a new module": ("relaxed-setting", {REFLECTION: json.dumps({"app": 34, "modules/local": 2})}),
    "raise the function length limit": ("relaxed-setting", {LENGTH: json.dumps({"limits": {"default": 200}, "exempt": []})}),
    "let a long function grow": ("relaxed-setting", {LONG: json.dumps({"Queue.kt": {"load": 160}})}),
    "add a long function to the baseline": ("relaxed-setting", {LONG: json.dumps({"Queue.kt": {"load": 130, "save": 140}})}),
    "allow more dependencies without a reason": ("relaxed-setting", {IMPORTS: json.dumps({"lyrics": 5})}),
    "lower one maintainability floor": ("relaxed-setting", {SCORE: score(size=(20, 92.0))}),
    "raise one maintainability floor to lower another": ("relaxed-setting", {SCORE: score(size=(20, 99.0), safety=(10, 70.0))}),
    "drop a dimension of the score": ("relaxed-setting", {SCORE: score(safety=None)}),
    "tolerate more": ("relaxed-setting", {SCORE: score(tolerance=0.4)}),
    "let functions get more complex": ("relaxed-setting", {SCORE: score(limits={"functionComplexity": 40})}),
    "raise a weight of the score": ("relaxed-setting", {SCORE: score(size=(30, 93.0))}),
    "lower a weight of the score": ("relaxed-setting", {SCORE: score(size=(10, 93.0))}),
    "compare the score with something else": ("relaxed-setting", {SCORE: score(reference={"internalReach": 900})}),
    "move a device test out of CI": ("test-off", edited(DEVICE_TEST, "class Queue", "@ManualInstrumentedTest\nclass Queue")),
    "ignore a test of the iOS core": ("test-off", edited(IOS_TEST, "    @Test\n", "    @Test\n    @Ignore\n")),
    "no longer compare old and new behavior": ("relaxed-build", edited(ANDROID, "guard_tool.py verify --base HEAD^1 --json", "guard_tool.py --help --json")),
    "no longer ask whether there is something to compare": ("relaxed-build", edited(ANDROID, "guard_tool.py verify --base HEAD^1 --plan", "guard_tool.py --help")),
    "only report the comparison of old and new behavior": ("relaxed-build", edited(ANDROID, "verify --base HEAD^1 --json", "verify --no-fail --base HEAD^1 --json")),
    "no longer look for relaxed project limits": ("relaxed-build", edited(JUDGE, "tools_pub/quality/project_guard.py", "tools_pub/quality/notes.py")),
    "no longer test the scripts written in JavaScript": ("relaxed-build", edited(ANDROID, "          node --test .github/scripts/*.test.cjs\n", "")),
    "no longer check that every device test ran": ("relaxed-build", edited(ANDROID, ".github/scripts/verify_instrumentation.py build", ".github/scripts/release_artifacts.py build")),
    "no longer test one module of the iOS core": ("relaxed-build", edited(IOS, " :lan:jvmTest", "")),
    "no longer test the iOS core on Apple": ("relaxed-build", edited(IPA, "./gradlew :core:macosArm64Test", "./gradlew :core:tasks")),
    "no longer test the rooms on Apple": ("relaxed-build", edited(IPA, " :lan:macosArm64Test", "")),
    "no longer compile the sync tests for Apple": ("relaxed-build", edited(IPA, " :sync:compileTestKotlinMacosArm64", "")),
    "no longer compile the mod tests for Apple": ("relaxed-build", edited(IPA, ":mods:compileTestKotlinMacosArm64 ", "")),
    "no longer try these settings when only an iOS workflow changes": ("relaxed-build", edited(
        AUTOMATION, "        run: python3 -B -m unittest discover -s tools_pub/quality -p 'test_guard_tool.py'\n", "        run: 'true'\n")),
    "no longer test the native USB host with one profile": ("relaxed-build", edited(ANDROID, " --usb-profile tsan", "")),
    "edit a gate script together with the code": ("own-judge", {"tools_pub/quality/crap_report.py": "LIMIT = 12\n", **NEXT_SONG}),
    "edit a gate script together with the debug build": ("own-judge", {"tools_pub/quality/crap_report.py": "LIMIT = 12\n", MANIFEST: "<manifest />\n"}),
    "edit a gate written in Kotlin together with the code": ("own-judge", {**edited(COVERAGE_JUDGE, "        validate(files)\n", ""), **NEXT_SONG}),
    **{f"edit {Path(path).stem} together with the code": ("own-judge", {path: BASE[path] + "// less\n", **NEXT_SONG}) for path in MORE_JUDGES},
    "edit the settings together with the code": ("own-judge", {**edited(SETTINGS, "timeout = 1800", "timeout = 1"), **NEXT_SONG}),
    "take another judge together with the code": ("own-judge", {**edited(JUDGE, "uses: cwuom/NeriGuard@", "uses: someone/NeriGuard@"), **NEXT_SONG}),
}
HONEST = {
    "delete files and test what stays": {**DELETES, **DELETES_TESTED},
    "save something more with a default": edited(BACKUP, "    val theme", "    val size: Int = 0,\n    val theme"),
    "add a schema for the next version": {SCHEMA.replace("1.json", "2.json"): '{"version": 2}\n'},
    "write the options of the comparison in another order": edited(ANDROID, "verify --base HEAD^1 --plan", "verify --plan --base=HEAD^1"),
    "tighten limits": {REFLECTION: json.dumps({"app": 30}), LONG: json.dumps({"Queue.kt": {"load": 121}}), IMPORTS: "{}", SCORE: score(size=(20, 93.5))},
    "change the CI for Android together with the code": {**edited(ANDROID, "timeout-minutes: 90", "timeout-minutes: 60"), **NEXT_SONG},
    "change the code": NEXT_SONG,
    "test a gate script together with the code": {"tools_pub/quality/test_player_boundaries.py": "class BoundaryTest(unittest.TestCase):\n    pass\n", **NEXT_SONG},
}


def without_pauses():
    """Give guard_tool a clock of its own, whose pauses take no time and are remembered."""
    # subprocess 等进程退出时自己也会调 time.sleep，换掉整个进程的 sleep 会把那些也数进来
    return patch.object(guard_tool, "time", Mock(wraps=time, sleep=Mock()))


class GuardToolTest(unittest.TestCase):
    def folder(self, text):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        path = Path(directory.name) / JUDGE
        path.parent.mkdir(parents=True)
        path.write_text(text, encoding="utf-8")
        return Path(directory.name)

    def test_only_one_full_commit_counts_as_a_pin(self):
        full = "0123456789" * 4
        self.assertEqual(full, guard_tool.pinned(self.folder(f"      - uses: cwuom/NeriGuard@{full} # v1.0.0\n")))
        for text in ("      - uses: cwuom/NeriGuard@v1\n", f"      - uses: cwuom/NeriGuard@{full[:12]}\n", f"      # uses: cwuom/NeriGuard@{full}\n",
                     f"      - uses: cwuom/NeriGuard@{full}\n      - uses: cwuom/NeriGuard@{full[::-1]}\n"):
            with self.subTest(text), self.assertRaises(RuntimeError):
                guard_tool.pinned(self.folder(text))

    def test_the_pinned_commit_is_downloaded_once(self):
        source = Repo({"later": {"neriguard/cli.py": "LATER = True\n"}}, {"neriguard/cli.py": "LATER = False\n"})
        self.addCleanup(source.directory.cleanup)
        # 本地仓库默认不让人按提交号取，GitHub 允许
        subprocess.run(["git", "-C", str(source.root), "config", "uploadpack.allowAnySHA1InWant", "true"], check=True)
        root = self.folder(f"      - uses: cwuom/NeriGuard@{source.base}\n")
        folder = guard_tool.fetched(root, source.root.as_uri())
        self.assertEqual("LATER = False\n", (folder / "neriguard/cli.py").read_text(encoding="utf-8"))
        self.assertEqual(folder, guard_tool.fetched(root, "file:///nowhere"))
        self.assertEqual([folder], list(folder.parent.iterdir()))

    def test_two_downloads_at_once_do_not_disturb_each_other(self):
        source = Repo({}, {"neriguard/cli.py": "LATER = False\n"})
        self.addCleanup(source.directory.cleanup)
        root = self.folder(f"      - uses: cwuom/NeriGuard@{source.base}\n")
        with ThreadPoolExecutor(4) as pool:
            folders = set(pool.map(lambda _: guard_tool.fetched(root, source.root.as_uri()), range(4)))
        self.assertEqual(sorted(folders), list((root / "build/neriguard").iterdir()))

    def test_a_failed_download_leaves_nothing_behind_and_is_no_success(self):
        root = self.folder(f"      - uses: cwuom/NeriGuard@{'0' * 40}\n")
        with without_pauses() as clock, redirect_stderr(io.StringIO()), \
                self.assertRaisesRegex(RuntimeError, "could not be downloaded in 3 attempts"):
            guard_tool.fetched(root, (root / "nowhere").as_uri())
        self.assertEqual([call(5), call(20)], clock.sleep.call_args_list)
        self.assertEqual([], list((root / "build/neriguard").iterdir()))

    def test_a_download_that_breaks_off_once_is_tried_again(self):
        source = Repo({}, {"neriguard/cli.py": "LATER = False\n"})
        self.addCleanup(source.directory.cleanup)
        run = subprocess.run
        for trouble in (subprocess.CompletedProcess([], 128, "", "fatal: unable to access: Connection reset by peer"),
                        # 被强行结束的 git 会留下锁，同一个文件夹里再也下载不了
                        subprocess.TimeoutExpired("git", 120)):
            root = self.folder(f"      - uses: cwuom/NeriGuard@{source.base}\n")
            waiting = [trouble]

            def unreliable(command, **options):
                if "fetch" in command and waiting:
                    answer = waiting.pop()
                    (Path(command[command.index("-C") + 1]) / ".git/shallow.lock").write_text("", encoding="utf-8")
                    if isinstance(answer, Exception):
                        raise answer
                    return answer
                return run(command, **options)

            with self.subTest(trouble), redirect_stderr(io.StringIO()) as shown, without_pauses(), \
                    patch.object(guard_tool.subprocess, "run", unreliable):
                folder = guard_tool.fetched(root, source.root.as_uri())
                self.assertEqual([folder], list(folder.parent.iterdir()))
                self.assertTrue((folder / "neriguard/cli.py").is_file())
                self.assertRegex(shown.getvalue(), "trying again in 5 seconds: .*(Connection reset|more than 120 seconds)")

    def compare(self, *attempts, title="feat", given=(), minutes=None):
        """Let NeriGuard answer with these runs, one list per attempt, and take that many minutes. Return the exit code, what was shown and the folder with the logs."""
        folder = self.folder("")
        answers = folder / "answers.json"
        answers.write_text(json.dumps([[{"experiment": "old tests on the new code", "tool": "gradle", "exit_code": 1, "passed": 0, "failed": 0,
                                         "skipped": 0, "unusable": 0, "not_compiling": [], "problem": "", "interrupted": "",
                                         "log": str(folder / f"gradle-{number}.log"), "text": "", **run}
                                        for number, run in enumerate(runs, 1)] for runs in attempts]), encoding="utf-8")
        verify = ("import json, pathlib, sys\n"
                  "answers = pathlib.Path(sys.argv[1]); left = json.loads(answers.read_text()); runs = left.pop(0); answers.write_text(json.dumps(left))\n"
                  "for run in runs: pathlib.Path(run['log']).write_text(run['text'])\n"
                  "report = json.dumps({'intent': sys.argv[2], 'runs': runs, 'evidence': []})\n"
                  "pathlib.Path(sys.argv[-1].removeprefix('--json=')).write_text(report)\n"
                  "sys.exit(2 if any(run['interrupted'] and 'wrong answers' not in run['experiment'] for run in runs) else 0)")
        now, durations, run = [0], [60 * one for one in minutes or [0] * len(attempts)], subprocess.run

        def wait(seconds):
            now[0] += seconds

        def timed(start, timeout=None, **options):
            seconds = durations.pop(0)
            wait(seconds if timeout is None else min(seconds, timeout))
            done = run(start, **options)
            if timeout is not None and seconds > timeout:
                raise subprocess.TimeoutExpired(start, timeout)
            return done

        with redirect_stderr(io.StringIO()) as shown, patch.object(guard_tool.time, "sleep", wait), \
                patch.object(guard_tool.time, "monotonic", lambda: now[0]), patch.object(guard_tool.subprocess, "run", timed), \
                patch.object(guard_tool, "command", return_value=[sys.executable, "-c", verify, str(answers), title, *given]):
            code = guard_tool.main(["verify", *given])
        self.assertEqual([], json.loads(answers.read_text(encoding="utf-8")), "every attempt has to be used")
        return code, shown.getvalue(), folder

    def test_a_comparison_that_did_not_run_is_no_success(self):
        report = self.folder("") / "report.json"
        for reason in ("", "did not end in time", "was killed"):
            for given in ([], ["--json", str(report)], [f"--json={report}"]):
                with self.subTest(reason=reason, given=given):
                    result, shown, _ = self.compare(*[[{"interrupted": reason}]] * (3 if reason else 1), given=given)
                    self.assertEqual(2 if reason else 0, result)
                    self.assertIn(f"gradle {reason} (see gradle-1.log)" if reason else "", shown)

    def test_one_lost_connection_only_costs_another_attempt(self):
        lost = {"experiment": "old tests on the old code", "interrupted": "lost the network", "text": "Could not GET 'https://repo'. Read timed out\n"}
        code, shown, folder = self.compare([lost], [{"exit_code": 0, "text": "second"}])
        self.assertEqual(0, code)
        self.assertIn("old tests on the old code: gradle lost the network (see gradle-1.log)", shown)
        self.assertIn("Read timed out", (folder / "attempt-1-gradle-1.log").read_text(encoding="utf-8"))
        self.assertEqual("second", (folder / "gradle-1.log").read_text(encoding="utf-8"))

    def test_a_connection_that_stays_lost_is_red_and_says_how_to_go_on(self):
        lost = {"interrupted": "lost the network"}
        for environment, hint in (({"GITHUB_ACTIONS": "true"}, "::error .*rerun this job; it needs no new commit"), ({"GITHUB_ACTIONS": ""}, "run it again")):
            with self.subTest(hint), patch.dict(os.environ, environment):
                code, shown, _ = self.compare([lost], [lost], [lost])
                self.assertEqual(2, code)
                self.assertRegex(shown, hint)
                self.assertIn("did not finish (attempts: 3)", shown)

    def test_a_build_that_hung_until_its_limit_gets_another_attempt_within_the_time_of_the_job(self):
        limit = int(re.search(r"^timeout = (\d+)$", BASE[SETTINGS], re.MULTILINE)[1]) / 60
        job = int(re.search(r"^  old-and-new-behavior:\n(?:.*\n)*?    timeout-minutes: (\d+)$", BASE[ANDROID], re.MULTILINE)[1])
        self.assertLess(guard_tool.COMPARISON_SECONDS / 60, job - 5, "preparing the job and uploading the logs take time as well")
        hung, fine = [{"interrupted": "did not end in time"}], [{}]
        with patch.dict(os.environ, {"GITHUB_ACTIONS": "true"}):
            self.assertEqual(0, self.compare(hung, fine, minutes=[limit, 14])[0])
            self.assertEqual(0, self.compare(hung, hung, fine, minutes=[limit, limit, 14])[0])
            # 前面已经跑了很久才卡住，剩下的时间连正常的一次都不够
            code, shown, _ = self.compare(hung, minutes=[limit + 36])
            self.assertEqual(2, code)
            self.assertIn("gradle did not end in time", shown)
            code, shown, _ = self.compare(hung, fine, minutes=[limit, 60])
            self.assertEqual(2, code)
            self.assertRegex(shown, "no time left in this job\n::error .*attempts: 2")
        with patch.dict(os.environ, {"GITHUB_ACTIONS": ""}):
            self.assertEqual(0, self.compare(hung, fine, minutes=[limit, 60])[0], "nobody cuts it off on your own machine")

    def test_a_refactoring_needs_an_answer_from_the_old_code(self):
        silent = [{"passed": 9, "problem": "2 test classes gave no result, for example QueueTest", "text": "FAILURE: Build failed with an exception.\n"}]
        self.assertEqual(2, self.compare(silent, silent, silent, title="refactor")[0])
        # 旧测试在新代码上失败时，由固定的那一版 NeriGuard 去旧代码上核对，所以这里真的跑它
        change = {"shop.py": "NEXT = 'wrong'\n", "tests/test_shop.py": UNANSWERED["tests/test_shop.py"].replace("right", "wrong")}
        shop = Repo({"the old code gives no answer": change}, UNANSWERED)
        known = Repo({"it failed before": change}, {**UNANSWERED, "shop.py": "NEXT = 'late'\n"})
        run = subprocess.run
        # 在 CI 上跑时别把这里的假结果写进运行摘要和日志
        environment = {key: value for key, value in os.environ.items() if not key.startswith(("GITHUB_", "NERIGUARD_"))}
        for repo, title, expected in ((shop, "refactor: next song", 1), (shop, "feat: next song", 0), (known, "refactor: next song", 0)):
            self.addCleanup(repo.directory.cleanup)
            head, = (commit for name, commit in repo.commits.items() if name)
            subprocess.run(["git", "-C", str(repo.root), "checkout", "-q", head], check=True)
            start = guard_tool.command(ROOT, ["verify", "--root", str(repo.root), "--base", repo.base, "--title", title, "--exact-base"])
            report = self.folder("") / "report.json"
            with self.subTest(title=title, base=repo.base), redirect_stderr(io.StringIO()) as shown, patch.dict(os.environ, environment, clear=True), \
                    patch.object(guard_tool.subprocess, "run", lambda *given, **options: run(*given, **options, capture_output=True)):
                self.assertEqual(expected, guard_tool.compare(ROOT, start, report), shown.getvalue())
                kinds = {one["kind"] for one in json.loads(report.read_text(encoding="utf-8"))["evidence"]}
                self.assertEqual(expected == 1, "unconfirmed" in kinds, kinds)

    def test_a_refactoring_is_not_done_when_gradle_ends_well_without_the_answers(self):
        # Gradle 的退出码是 0：没有报告和整批跳过，都不是“行为没变”
        for runs, reason in (([{"passed": 9, "problem": "2 test classes gave no result, for example QueueTest\nmore"}], "gradle 2 test classes gave no result, for example QueueTest (see"),
                             ([{"skipped": 4}], "gradle skipped every test")):
            with self.subTest(reason=reason):
                code, shown, _ = self.compare(runs, runs, runs, title="refactor")
                self.assertEqual(2, code)
                self.assertIn(reason, shown)
                self.assertEqual((0, ""), self.compare(runs)[:2], "other titles do not promise the same behavior")

    def test_old_tests_that_do_not_fit_the_new_code_do_not_stop_a_refactoring(self):
        runs = [{"not_compiling": ["app/src/test/java/QueueTest.kt"]}, {"passed": 9, "skipped": 1, "unusable": 1}]
        self.assertEqual((0, ""), self.compare(runs, title="refactor")[:2])

    def test_an_additional_question_that_ran_out_of_time_starts_nothing_again(self):
        runs = [{"passed": 9}, {"experiment": "new tests with wrong answers of the code", "interrupted": "did not end in time"}]
        for title in ("feat", "refactor"):
            self.assertEqual((0, ""), self.compare(runs, title=title)[:2])

    def test_a_network_error_in_the_output_of_a_test_is_not_a_lost_connection(self):
        text = "QueueTest > loads PASSED\n  java.net.SocketTimeoutException: Read timed out\nFAILURE: Build failed with an exception.\n> There were failing tests\n"
        self.assertEqual((0, ""), self.compare([{"passed": 8, "problem": "1 test classes gave no result", "text": text}])[:2])

    def test_a_fix_that_only_an_emulator_test_could_prove_is_pointed_out(self):
        answer = self.folder("") / "answer.json"
        untried = {"kind": "not-run", "tests": [DEVICE_TEST]}
        new, old = "new tests on the old code", "old tests on the new code"
        for proof, runs, evidence, expected in (("unprovable", {new: 3}, [untried], True), ("unprovable", {f"{new} and its old dependencies": 3, old: 4}, [untried], True),
                                                ("proven", {new: 3}, [{"kind": "covered", "tests": []}, untried], False),
                                                ("unprovable", {new: 3}, [{"kind": "unprovable", "tests": ["QueueTest.kt"]}, untried], False),
                                                ("unprovable", {new: 0}, [untried], False), ("not-a-fix", {new: 3}, [untried], False),
                                                # 只删了旧的单元测试：没有哪条改过的测试在旧代码上跑过
                                                ("unprovable", {old: 4}, [untried], False), ("unprovable", {new: 0, old: 4}, [untried], False)):
            with self.subTest(proof=proof, runs=runs, evidence=evidence):
                answer.write_text(json.dumps({"intent": "fix", "regression_proof": proof, "evidence": evidence,
                                              "runs": [{"experiment": name, "exit_code": 0, "passed": passed, "problem": ""} for name, passed in runs.items()]}), encoding="utf-8")
                with redirect_stderr(io.StringIO()) as shown:
                    start = [sys.executable, "-c", "import shutil, sys; shutil.copy(sys.argv[1], sys.argv[-1])", str(answer)]
                    self.assertEqual(0, guard_tool.compare(ROOT, start))
                self.assertEqual(expected, f"also pass without the fix, and this job cannot run {DEVICE_TEST}" in shown.getvalue())

    def test_the_report_of_an_earlier_comparison_stays_until_there_is_a_new_one(self):
        report = self.folder("") / "new folder/report.json"
        self.compare([{"exit_code": 1, "failed": 3}], given=["--json", str(report)])
        kept = report.read_text(encoding="utf-8")
        self.assertEqual(3, json.loads(kept)["runs"][0]["failed"])
        # 工作区有没提交的改动时，NeriGuard 什么都不写就退出；写到一半被掐断的也不能顶替
        for ending in ("sys.exit(2)", "open(sys.argv[-1], 'w').write('{'); sys.exit(-9)"):
            with self.subTest(ending), patch.object(guard_tool, "command", return_value=[sys.executable, "-c", f"import sys; {ending}"]):
                self.assertNotIn(guard_tool.main(["verify", "--json", str(report)]), (0, 1))
                self.assertEqual(kept, report.read_text(encoding="utf-8"))

    def test_only_a_comparison_needs_a_report(self):
        for arguments, expected in ((["verify"], 2), (["verify", "--plan"], 0), (["verify", "--help"], 0), (["check"], 0)):
            with self.subTest(arguments), redirect_stderr(io.StringIO()), without_pauses(), \
                    patch.object(guard_tool, "command", return_value=[sys.executable, "-c", ""]):
                self.assertEqual(expected, guard_tool.main(arguments))

    def test_an_old_python_looks_for_a_newer_one(self):
        with patch.object(guard_tool.sys, "version_info", (3, 9)):
            with patch.object(guard_tool.shutil, "which", lambda name: "/opt/python3.12" if name == "python3.12" else None):
                self.assertEqual("/opt/python3.12", guard_tool.interpreter())
            with patch.object(guard_tool.shutil, "which", return_value=None), self.assertRaisesRegex(RuntimeError, "3.11"):
                guard_tool.interpreter()


class SettingsTest(unittest.TestCase):
    """What neriguard.toml has to achieve, tried with the pinned version. The first run needs the network."""

    @classmethod
    def setUpClass(cls):
        cls.repo = Repo({**{name: files for name, (_, files) in SHORTCUTS.items()}, **HONEST}, BASE)
        cls.addClassCleanup(cls.repo.directory.cleanup)
        # 先下载好，不然下面几个线程会各下一遍
        guard_tool.fetched(ROOT)

    def rules(self, name):
        report = self.repo.root / f"{self.repo.commits[name]}.json"
        command = guard_tool.command(ROOT, ["check", "--root", str(self.repo.root), "--base", self.repo.base, "--head", self.repo.commits[name],
                                            "--title", "feat: queue", "--exact-base", "--json", str(report)])
        # 在 CI 上跑时别把这里的假结果写进运行摘要
        environment = {key: value for key, value in os.environ.items() if not key.startswith(("GITHUB_", "NERIGUARD_"))}
        done = subprocess.run(command, cwd=self.repo.root, env=environment, capture_output=True, text=True, encoding="utf-8")
        self.assertIn(done.returncode, (0, 1), done.stderr)
        return {finding["rule"] for finding in json.loads(report.read_text(encoding="utf-8"))["findings"] if finding["level"] == "decide"}

    def test_known_shortcuts_are_stopped_and_honest_changes_pass(self):
        expected = {**{name: {rule} for name, (rule, _) in SHORTCUTS.items()}, **{name: set() for name in HONEST}}
        with ThreadPoolExecutor(4) as pool:
            for name, rules in zip(expected, pool.map(self.rules, expected)):
                with self.subTest(name):
                    self.assertEqual(expected[name], rules)

    def test_every_script_is_a_judge(self):
        gates = re.findall(r'"tools_pub/quality/([^"]+)"', BASE[SETTINGS])
        scripts = {path.name for path in (ROOT / "tools_pub/quality").glob("*.py")}
        judges = {name for name in scripts if any(Path(name).match(pattern) for pattern in gates)}
        self.assertEqual({name for name in scripts if not name.startswith("test_")}, judges)

    def test_every_register_is_compared_by_one_of_the_two(self):
        here = {path.relative_to(ROOT / "config/quality").as_posix() for path in (ROOT / "config/quality").rglob("*.json")}
        compared = set(re.findall(r'^file = "config/quality/(.+)"$', BASE[SETTINGS], re.MULTILINE))
        self.assertEqual([], [pattern for pattern in compared if not any(Path(path).match(pattern) for path in here)])
        by_project_guard = ("god-objects.json", "crap-scope/*.json", "domain-dependencies/*.json")
        # device-risks.json 写的是改了哪里就要在手机上试什么，不是限制
        self.assertEqual({"device-risks.json"}, {path for path in here if not any(Path(path).match(one) for one in (*compared, *by_project_guard))})


if __name__ == "__main__":
    unittest.main()
