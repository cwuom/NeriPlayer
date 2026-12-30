from contextlib import redirect_stdout
import io
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import project_guard
from project_guard import FUNCTION_LENGTH, GOD_OBJECTS, Finding, compare, mutation_scope, report


CODE = "modules/local/src/main/java/moe/ouom/neriplayer/data/Queue.kt"
TEST = "modules/local/src/test/java/moe/ouom/neriplayer/data/QueueTest.kt"
BUILD = "modules/local/build.gradle.kts"
SCOPE = "config/quality/crap-scope/local.json"
COMMENTS = "modules/network/src/main/java/moe/ouom/neriplayer/data/Comments.kt"
COMMENT_SCOPE = "config/quality/crap-scope/network.json"
CLOCK = "modules/local/src/main/java/moe/ouom/neriplayer/clock/Clock.java"
CLOCK_SCOPE = "config/quality/crap-scope/clock.json"
RULES = "config/quality/domain-dependencies/local.json"
LYRICS = "modules/lyrics/src/main/java/moe/ouom/neriplayer/lyrics/"
LYRICS_BUILD = "modules/lyrics/build.gradle.kts"
LYRICS_RULES = "config/quality/domain-dependencies/lyrics.json"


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


EXEMPT = [{"path": "Settings.kt", "functions": ["names", "icons", "row(*", "page?(*", "tab[AB](*"], "reason": "a table"}]
BASE = {
    FUNCTION_LENGTH: json.dumps({"exempt": EXEMPT}),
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
    SCOPE: json.dumps({"source_patterns": ["moe/ouom/neriplayer/data/Queue.kt"], "method_scopes": []}),
    COMMENTS: '''package moe.ouom.neriplayer.data

class Comments {
    suspend fun load(page: Int = 1) = withContext(io) { client.load(page) }
    suspend fun like(id: Long) = withContext(io) { client.like(id) }
}
''',
    COMMENT_SCOPE: comment_scope(),
    CLOCK: "package moe.ouom.neriplayer.clock;\n\nclass Clock {\n    int hour() { return 1; }\n    int minute() { return 2; }\n}\n",
    CLOCK_SCOPE: json.dumps({"source_patterns": ["moe/ouom/neriplayer/clock/Clock.java"]}),
    RULES: json.dumps([{"name": "queue", "package": "moe.ouom.neriplayer.data.", "excluded_packages": [], "allowed_classes": ["okhttp3.Dns"],
                        "bridges": {"okhttp3.HttpUrl": ["Method host:()Ljava/lang/String;"]}, "descriptor_only": ["okhttp3.Request"]}]),
    LYRICS_RULES: lyrics_rules(lyrics="lyrics."),
    BUILD: "android {\n    lint {\n        abortOnError = true\n    }\n}\n",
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
    "config/quality/crap-scope/storage.json": json.dumps({"source_patterns": ["moe/ouom/neriplayer/storage/*.kt"]}),
    "modules/local/src/main/java/moe/ouom/neriplayer/storage/Accounting.kt": "package moe.ouom.neriplayer.storage\n\nclass Accounting\n",
    "config/quality/god-objects.json": json.dumps({"Queue": {"path": CODE, "budget": {"lines": 100}}}),
}


def edited(path, old, new):
    assert old in BASE[path], old
    return {path: BASE[path].replace(old, new)}


class Repo:
    """A repository with one base commit; every case is a commit on top of it."""

    def __init__(self, cases, files=None):
        self.directory = tempfile.TemporaryDirectory()
        self.root = Path(self.directory.name)
        environment = dict(os.environ, GIT_CONFIG_GLOBAL=os.devnull, GIT_CONFIG_SYSTEM=os.devnull)
        subprocess.run(["git", "init", "-q", str(self.root)], check=True, env=environment)
        # 一次写完所有提交，逐个 add 和 commit 要慢十倍
        marks = {name: number for number, name in enumerate(["", *cases], 1)}
        stream = b"".join(self.entry(marks[name], files) for name, files in [("", BASE if files is None else files), *cases.items()])
        # 有的用例故意用 Windows 上不能当文件名的路径，这里只写进仓库，不落到磁盘上
        subprocess.run(["git", "-C", str(self.root), "-c", "core.protectNTFS=false", "fast-import", "--quiet", "--export-marks=marks"], input=stream,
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

    def judge(self, name):
        return compare(self.root, self.base, self.commits[name])


# 每一条都是真实会发生的偷懒写法：改完以后检查会变绿，问题还在
SHORTCUTS = {
    "stop limiting a large object": ("relaxed-setting", {"config/quality/god-objects.json": "{}"}),
    "raise the size of a large object": ("relaxed-setting", {
        "config/quality/god-objects.json": json.dumps({"Queue": {"path": CODE, "budget": {"lines": 120}}})}),
    "exempt a function from the limit": ("relaxed-setting", {FUNCTION_LENGTH: json.dumps({"exempt": [*EXEMPT, {"path": "Queue.kt", "functions": ["load"]}]})}),
    "exempt functions with longer names too": ("relaxed-setting", {FUNCTION_LENGTH: json.dumps({"exempt": [{**EXEMPT[0], "functions": ["page*(*"]}]})}),
    "exempt every function of a file": ("relaxed-setting", {FUNCTION_LENGTH: json.dumps({"exempt": [{**EXEMPT[0], "functions": []}]})}),
    "check only one method of a file for CRAP": ("relaxed-setting", {SCOPE: json.dumps({"source_patterns": [], "method_scopes": [
        {"source": "moe/ouom/neriplayer/data/Queue.kt", "class": "moe.ouom.neriplayer.data.Queue", "methods": ["next"]}]})}),
    "check only one method of a Java file for CRAP": ("relaxed-setting", {
        CLOCK_SCOPE: scope("moe/ouom/neriplayer/clock/Clock.java", Clock=["hour"])}),
    "take a file out of the CRAP scope": ("relaxed-setting", {SCOPE: json.dumps({"source_patterns": []})}),
    "take a folder out of the CRAP scope": ("relaxed-setting", {
        "config/quality/crap-scope/storage.json": json.dumps({"source_patterns": []})}),
    "rename a file and drop its CRAP scope": ("relaxed-setting", {
        CODE: None, CODE.replace("Queue.kt", "PlayQueue.kt"): BASE[CODE], SCOPE: json.dumps({"source_patterns": []})}),
    "drop one of several coroutines from the CRAP scope": ("relaxed-setting", {COMMENT_SCOPE: comment_scope(**{"Comments$load$2": []})}),
    "drop a generated method from the CRAP scope": ("relaxed-setting", {COMMENT_SCOPE: comment_scope(Comments=["load", "like"])}),
    "leave a getter out of the CRAP scope": ("relaxed-setting", {
        **edited(CODE, "    fun load", "    val first: String\n        get() = if (load().isEmpty()) \"\" else load()[0]\n\n    fun load"),
        SCOPE: scope("moe/ouom/neriplayer/data/Queue.kt", Queue=["next", "load"])}),
    "delete a dependency rule": ("relaxed-setting", {RULES: "[]"}),
    "exclude a package from a dependency rule": ("relaxed-setting", {
        RULES: json.dumps([{**json.loads(BASE[RULES])[0], "excluded_packages": ["moe.ouom.neriplayer.ui."]}])}),
    "allow a whole library": ("relaxed-setting", {
        RULES: json.dumps([{**json.loads(BASE[RULES])[0], "allowed_classes": ["okhttp3.*"]}])}),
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
    "allow a whole class instead of some of its members": ("relaxed-setting", queue_rule(allowed_classes=["okhttp3.Dns", "okhttp3.HttpUrl"], bridges={})),
    "allow a class that was only allowed in signatures": ("relaxed-setting", queue_rule(allowed_classes=["okhttp3.Dns", "okhttp3.Request"], descriptor_only=[])),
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
}
HONEST = {
    "remove a feature with its tests": {
        CODE: None, TEST: None, SCOPE: json.dumps({"source_patterns": []}), "config/quality/god-objects.json": "{}"},
    "explain an exemption better": {FUNCTION_LENGTH: json.dumps({"exempt": [{**EXEMPT[0], "functions": ["icons", "names"], "reason": "one line for each setting"}]})},
    "exempt only some of the overloads": {FUNCTION_LENGTH: json.dumps({"exempt": [{**EXEMPT[0], "functions": ["row(Int)", "page?(Int)", "tab[AB](*"]}]})},
    "exempt fewer functions": {FUNCTION_LENGTH: json.dumps({"exempt": [{**EXEMPT[0], "functions": ["icons"]}]})},
    "rename a file with its CRAP scope": {
        CODE: None, CODE.replace("Queue.kt", "PlayQueue.kt"): BASE[CODE],
        SCOPE: json.dumps({"source_patterns": ["moe/ouom/neriplayer/data/PlayQueue.kt"]})},
    "list every method of a file instead of the file": {SCOPE: json.dumps({"source_patterns": [], "method_scopes": [
        {"source": "moe/ouom/neriplayer/data/Queue.kt", "class": "moe.ouom.neriplayer.data.Queue", "methods": ["next", "load"]}]})},
    "widen a CRAP scope": {
        "config/quality/crap-scope/storage.json": json.dumps({"source_patterns": ["moe/ouom/neriplayer/storage/**/*.kt"]})},
    "add a coroutine before a checked one": {
        **edited(COMMENTS, "withContext(io) { client.load(page) }", "withContext(io) { async { client.prepare() }; client.load(page) }"),
        COMMENT_SCOPE: comment_scope(**{"Comments$load$2": [], "Comments$load$3": ["invokeSuspend"]})},
    "remove a coroutine with its CRAP scope": {
        **edited(COMMENTS, "withContext(io) { client.load(page) }", "client.load(page)"),
        COMMENT_SCOPE: comment_scope(**{"Comments$load$2": []})},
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
    "split dependency rules into two files": {
        RULES: "[]", RULES.replace("local.json", "queue.json"): BASE[RULES]},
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
}
LINE_BREAK = "put a line break into a file name"


class ProjectGuardTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.repo = Repo({**{name: files for name, (_, files) in SHORTCUTS.items()}, **HONEST,
                         LINE_BREAK: {"modules/local/src/main/java/a\nb.kt": "class A\n", RULES: "[]"}})
        cls.addClassCleanup(cls.repo.directory.cleanup)

    def test_every_known_shortcut_is_stopped(self):
        for name, (rule, _) in SHORTCUTS.items():
            with self.subTest(name):
                self.assertIn(rule, {finding.rule for finding in self.repo.judge(name) if finding.decide})

    def test_honest_changes_pass(self):
        for name in HONEST:
            with self.subTest(name):
                self.assertEqual([], [finding for finding in self.repo.judge(name) if finding.decide])

    def test_the_first_version_of_a_register_relaxes_nothing(self):
        registers = {path: text for path, text in BASE.items() if path in (FUNCTION_LENGTH, GOD_OBJECTS)}
        repo = Repo({"add": registers}, {path: text for path, text in BASE.items() if path not in registers})
        self.addCleanup(repo.directory.cleanup)
        self.assertEqual([], repo.judge("add"))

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

    def test_the_report_names_place_and_way_out(self):
        text = report(self.repo.judge("stop limiting a large object"))
        self.assertIn(f"- `{GOD_OBJECTS}` `Queue is no longer limited`", text)
        self.assertIn("Meet the old limit instead", text)

    def test_text_of_a_change_cannot_pose_as_a_command_or_as_markup(self):
        finding = Finding("relaxed-setting", "a`b.kt", "key\n::error::fake\n## fake `<img src=x>`")
        self.assertIn("- `a'b.kt` `key ::error::fake ## fake '<img src=x>'`", report([finding]).splitlines())
        output = io.StringIO()
        with patch.object(project_guard, "compare", return_value=[finding]), redirect_stdout(output), \
                patch.dict(os.environ, {"GITHUB_ACTIONS": "true", "GITHUB_STEP_SUMMARY": ""}):
            self.assertEqual(1, project_guard.main(["--root", str(self.repo.root), "--base", self.repo.base, "--head", self.repo.base]))
        first, *listed, last = output.getvalue().splitlines()
        token = first.removeprefix("::stop-commands::")
        self.assertGreater(len(token), 20)
        self.assertEqual(f"::{token}::", listed[-1])
        self.assertTrue(last.startswith("::error title=A quality limit was relaxed::key ::error::fake"), last)

    def test_a_file_name_with_a_line_break_cannot_shift_the_comparison(self):
        self.assertEqual(self.repo.judge("delete a dependency rule"), self.repo.judge(LINE_BREAK))

    def test_exit_codes(self):
        def run(base, name):
            # 在 CI 上跑时别把这里的假结果写进运行摘要
            with redirect_stdout(io.StringIO()), patch.dict(os.environ, {"GITHUB_STEP_SUMMARY": ""}):
                return project_guard.main(["--root", str(self.repo.root), "--base", base, "--head", self.repo.commits[name]])

        self.assertEqual(1, run(self.repo.base, "delete a dependency rule"))
        self.assertEqual(0, run(self.repo.base, ""))
        self.assertEqual(2, run("no-such-commit", ""))


if __name__ == "__main__":
    unittest.main()
