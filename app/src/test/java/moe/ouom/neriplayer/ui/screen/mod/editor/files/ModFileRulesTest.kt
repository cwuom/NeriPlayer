package moe.ouom.neriplayer.ui.screen.mod.editor.files

import java.io.File
import java.io.IOException
import moe.ouom.neriplayer.mod.authoring.script.ScriptEdit
import moe.ouom.neriplayer.mod.authoring.script.ScriptProblem
import moe.ouom.neriplayer.mod.authoring.script.ScriptProblemKind
import moe.ouom.neriplayer.mod.engine.ScriptPosition
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.mod.pack.PackPaths
import moe.ouom.neriplayer.mod.pack.WorkingChanges
import moe.ouom.neriplayer.mod.pack.WorkingCopy
import moe.ouom.neriplayer.mod.pack.WorkingFile
import moe.ouom.neriplayer.ui.screen.mod.editor.ModProblemRow
import moe.ouom.neriplayer.ui.screen.mod.editor.assistantFiles
import moe.ouom.neriplayer.ui.screen.mod.editor.fixesOf
import moe.ouom.neriplayer.ui.screen.mod.editor.mostRelevant
import moe.ouom.neriplayer.ui.screen.mod.editor.packageOf
import moe.ouom.neriplayer.ui.screen.mod.editor.placeText
import moe.ouom.neriplayer.ui.screen.mod.editor.problemMarks
import moe.ouom.neriplayer.ui.screen.mod.editor.problemRows
import moe.ouom.neriplayer.ui.viewmodel.mod.ModFileDesk
import moe.ouom.neriplayer.ui.viewmodel.mod.ModFileEntry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 编辑多个文件时不碰界面的那些规则 */
class ModFileRulesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun copy(vararg files: Pair<String, String>) = WorkingCopy.of(WorkingChanges(true, files.associate { it.first to WorkingFile(it.second) }))

    // ---------- 路径 ----------

    @Test
    fun aPathIsCheckedBeforeTheFileIsMade() {
        val paths = setOf("mod.js", "lib/api.js", "assets/封面.png")
        fun issue(written: String, own: String? = null) = ModFilePaths.issueOf(ModFilePaths.completed(written), paths, own)
        assertEquals("lib/a.js", ModFilePaths.completed(" ./lib/a "))
        assertNull(issue("lib/a"))
        assertNull(issue("assets/新 图.png"))
        assertEquals(ModPathIssue.Empty, issue(""))
        assertEquals(ModPathIssue.Empty, issue("lib/"))
        assertEquals(ModPathIssue.Script, issue("lib/接口.js"))
        assertEquals(ModPathIssue.Characters, issue("a:b.txt"))
        assertEquals(ModPathIssue.Characters, issue("../a.txt"))
        assertEquals(ModPathIssue.Kind, issue("tool.exe"))
        assertEquals("other systems do not tell the case", ModPathIssue.Taken, issue("Lib/API.js"))
        assertEquals(ModPathIssue.Folder, issue("mod.js/a.js"))
        assertEquals(ModPathIssue.Folder, ModFilePaths.issueOf("a.txt", setOf("a.txt/b.txt")))
        assertNull("its own name is free", issue("lib/Api.js", own = "lib/api.js"))
        assertEquals("a picture does not become text", ModPathIssue.Kind, issue("assets/a.json", own = "assets/封面.png"))
        assertEquals(ModPathIssue.Full, ModFilePaths.issueOf("a.js", List(ModPackage.MAX_FILES) { "f$it.js" }.toSet()))
    }

    @Test
    fun newFilesGetAnUsefulNameAndStart() {
        val paths = setOf("mod.js", "lib/api.js", "i18n/ja.json", "README.md")
        fun name(kind: ModFileKind, language: String = "ja") = ModFilePaths.suggested(kind, paths, language)
        assertEquals("lib/api-2.js", name(ModFileKind.Code))
        assertEquals("i18n/en.json", name(ModFileKind.Words))
        assertEquals("i18n/fr.json", name(ModFileKind.Words, "fr"))
        assertEquals("README-2.md", name(ModFileKind.Notes))
        assertEquals("data/list.json", name(ModFileKind.Data))
        assertEquals("looks/background.agsl", name(ModFileKind.Shader))

        val content = copy("mod.js" to "", "i18n/zh.json" to "{\"a\": \"甲\"}", "i18n/en.json" to "{\"a\": \"A\"}")
        fun text(path: String) = ModFileTemplates.textOf(path, content, "Words")
        assertEquals("the words to translate are already there", "{\"a\": \"A\"}", text("i18n/fr.json"))
        assertTrue("\"hello\"" in ModFileTemplates.textOf("i18n/fr.json", copy("mod.js" to ""), ""))
        assertTrue("export function playList()" in text("lib/play-list.js"))
        assertTrue("export function run()" in text("lib/2.js"))
        assertEquals("{\n  \n}\n", text("data/a.json"))
        assertTrue("half4 main" in text("looks/a.agsl"))
        assertEquals("# Words\n\n", text("README.md"))
        assertEquals("", text("notes.txt"))
    }

    @Test
    fun pastedTextTellsWhatItIs() {
        assertEquals(ModFileKind.Data, kindOf(" [1]"))
        assertEquals(ModFileKind.Data, kindOf("{}"))
        assertEquals(ModFileKind.Shader, kindOf("uniform float x;\nhalf4 main(float2 p) {}"))
        assertEquals(ModFileKind.Notes, kindOf("# Hello"))
        assertEquals(ModFileKind.Code, kindOf("export const a = 1"))
        assertEquals(4..6, nameRange("lib/api.js"))
        assertEquals("lib/", "lib/api.js".removeRange(nameRange("lib/api.js")).take(4))
        assertEquals(0..5, nameRange("README"))
    }

    @Test
    fun pickedFilesFindTheirPlace() {
        assertEquals("assets/my-pic.png", ModFilePaths.placeFor("my:pic.PNG".replace("PNG", "png")))
        assertEquals("lib/my-lib.js", ModFilePaths.placeFor("my lib.js"))
        assertEquals("lib/file.js", ModFilePaths.placeFor("脚本.js"))
        assertEquals("mod.js", ModFilePaths.placeFor("mod.js"))
        assertEquals("README.md", ModFilePaths.placeFor("README.md"))
        assertEquals("looks/a.agsl", ModFilePaths.placeFor("a.agsl"))
        assertEquals("data/a.json", ModFilePaths.placeFor("a.json"))
        assertNull(ModFilePaths.placeFor("a.exe"))
        assertNull("only for editors on a computer", ModFilePaths.placeFor("neri-mod.d.ts"))
    }

    @Test
    fun largeOrBrokenFilesAreLeftOutAndNamed() {
        fun source(name: String, size: Int) = ModFileSource(name) { ByteArray(size).inputStream() }
        val picked = readPicked(
            listOf(
                source("a.png", 3), source("a.png", 4), source("big.png", ModPackage.MAX_FILE_BYTES + 1), source("tool.exe", 1),
                ModFileSource("gone.png") { null }, ModFileSource("bad.png") { throw IOException("no") }, ModFileSource("secret.png") { throw SecurityException("no") }
            )
        )
        assertEquals(listOf("assets/a.png", "assets/a-2.png"), picked.files.keys.toList())
        assertEquals(4L, picked.files.getValue("assets/a-2.png").size)
        assertEquals(listOf("big.png", "tool.exe", "gone.png", "bad.png", "secret.png"), picked.skipped)
        val many = readPicked(List(3) { source("$it.wav", ModPackage.MAX_FILE_BYTES) })
        assertEquals("a package cannot hold more", listOf("2.wav"), many.skipped)
    }

    // ---------- 列表 ----------

    private val entries = listOf("mod.js", "README.md", "assets/a.png", "lib/a.js", "lib/b.js").map { ModFileEntry(it, 1) }

    private fun rows(query: String = "", collapsed: Set<String> = emptySet()) = fileRows(entries, query, collapsed).joinToString(" ", transform = ModFileRow::key)

    @Test
    fun filesAreGroupedByFolder() {
        assertEquals("mod.js README.md assets/ assets/a.png lib/ lib/a.js lib/b.js", rows())
        assertEquals("mod.js README.md assets/ assets/a.png lib/", rows(collapsed = setOf("lib")))
        assertEquals("a search looks into closed folders", "assets/ assets/a.png lib/ lib/a.js", rows(" A.", setOf("lib")))
        assertEquals("", rows("nothing"))
        assertEquals("api.js", tabTitle("lib/api.js", listOf("mod.js", "lib/api.js")))
        assertEquals("lib/api.js", tabTitle("x/lib/api.js", listOf("other/api.js", "x/lib/api.js")))
    }

    @Test
    fun theDeskKnowsWhatChangedAndWhatIsOpen() {
        val desk = ModFileDesk()
        val installed = copy("mod.js" to "a", "lib/b.js" to "b", "lib/a.js" to "a")
        desk.start(installed, installed, "mod.js")
        assertEquals(listOf("mod.js", "lib/a.js", "lib/b.js"), desk.entries.map(ModFileEntry::path))
        assertFalse("the same words", desk.write("mod.js", "a"))
        assertTrue(desk.write("mod.js", "ab"))
        assertEquals(setOf("mod.js"), desk.changed)
        desk.write("mod.js", "a")
        assertEquals(emptySet<String>(), desk.changed)
        desk.enter("lib/a.js")
        desk.enter("lib/b.js")
        assertEquals("lib/b.js", desk.leave("mod.js"))
        assertEquals("the next one takes its place", "lib/a.js", desk.leave("lib/b.js"))
        desk.enter("lib/a.js")
        desk.move("lib/a.js", "c.js")
        assertEquals("c.js" to listOf("c.js"), desk.open to desk.recent)
        assertEquals(setOf("c.js"), desk.changed)
        desk.rebase(desk.content)
        assertEquals(emptySet<String>(), desk.changed)
        assertEquals("the entry is always there", PackPaths.ENTRY, desk.leave("c.js"))
        repeat(20) { desk.enter("$it.js") }
        assertTrue(desk.recent.size <= 8)
        desk.clear()
        assertFalse(desk.isPackage)
    }

    // ---------- 问题 ----------

    private fun problem(kind: ScriptProblemKind, file: String, line: Int, fix: ScriptEdit? = null) = ScriptProblem(kind, "x", line, fix, null, file)

    @Test
    fun problemsAreGroupedAndFixedByFile() {
        val problems = listOf(
            problem(ScriptProblemKind.UnusedPermission, "mod.js", 3, ScriptEdit(4, 6, "", "mod.js")),
            problem(ScriptProblemKind.MissingFile, "lib/b.js", 1, ScriptEdit(9, 12, "b", "lib/b.js")),
            problem(ScriptProblemKind.MissingPermission, "lib/b.js", 7, ScriptEdit(5, 8, "x", "mod.js"))
        )
        val rows = problemRows(problems, "lib/b.js", isPackage = true)
        assertEquals("lib/b.js 2, 1, 7, mod.js 1, 3", rows.joinToString { if (it is ModProblemRow.File) "${it.path} ${it.count}" else (it as ModProblemRow.Problem).problem.line.toString() })
        assertEquals(3, problemRows(problems, "mod.js", isPackage = false).size)
        assertEquals(setOf(2), problemMarks(problems).keys)
        assertEquals(setOf(0, 6), problemMarks(problems, "lib/b.js").keys)
        assertEquals(problems[2], mostRelevant(problems, 7, "lib/b.js"))
        assertEquals("the worst one, here first", problems[1], mostRelevant(problems, 7, "mod.js"))
        assertEquals(2 to ScriptProblemKind.Severity.Error, problemCounts(problems)["lib/b.js"])
        val fixes = fixesOf(problems)
        assertEquals("they overlap, so the second waits", listOf(4), fixes.getValue("mod.js").map(ScriptEdit::from))
        assertEquals(1, fixes.getValue("lib/b.js").size)
        assertEquals(":3", placeText(ScriptPosition("mod.js", 3)))
        assertEquals("lib/b.js:3", placeText(ScriptPosition("lib/b.js", 3)))
    }

    // ---------- 写进代码 ----------

    @Test
    fun pathsAreQuotedWhenNeeded() {
        assertEquals("'assets/a.png'", quotedPath("url()", 4, "assets/a.png"))
        assertEquals("assets/a.png", quotedPath("url('')", 5, "assets/a.png"))
        assertEquals("'a.png'", quotedPath("", 0, "a.png"))
        assertEquals("\"it's.png\"", quotedPath("", 0, "it's.png"))
        assertEquals("a\nb", shortList(listOf("a", "b")))
        assertTrue(shortList(List(9) { "$it" }).endsWith("… +3"))
    }

    // ---------- AI 的回答 ----------

    private fun shown(diff: ModLineDiff) = diff.shown.joinToString("\n") {
        when (it.kind) { ModDiffKind.Same -> " "; ModDiffKind.Added -> "+"; ModDiffKind.Removed -> "-"; ModDiffKind.Gap -> "~" } + it.text
    }

    @Test
    fun onlyTheChangedLinesAreShown() {
        val before = List(12) { "line $it" }
        val after = before.toMutableList().apply { this[5] = "changed"; add(12, "new") }
        val diff = ModLineDiff(before.joinToString("\n"), after.joinToString("\n", postfix = "\n"))
        assertEquals(2 to 1, diff.added to diff.removed)
        assertEquals("~\n line 3\n line 4\n-line 5\n+changed\n line 6\n line 7\n~\n line 10\n line 11\n+new", shown(diff))
        assertEquals("-a\n b\n+c", shown(ModLineDiff("a\nb", "b\nc")))
        assertEquals("nothing left to say", 0, ModLineDiff("a", "a\n").let { it.added + it.removed })
        assertEquals("a new file takes nothing away", "+a", shown(ModLineDiff("", "a\n")))
        val huge = ModLineDiff(List(2_000) { "a$it" }.joinToString("\n"), List(2_000) { "b$it" }.joinToString("\n"))
        assertEquals("too long to compare line by line", 2_000 to 2_000, huge.added to huge.removed)
    }

    @Test
    fun anAnswerIsComparedWithWhatIsThere() {
        val now = copy("mod.js" to "a\n", "lib/b.js" to "b")
        val files = answerFiles(mapOf("lib/c.js" to "c\n", "lib/b.js" to "b\n", "mod.js" to "b\n"), now)
        assertEquals("mod.js false, lib/c.js true", files.joinToString { "${it.path} ${it.isNew}" })
    }

    @Test
    fun anAnswerCanBecomeANewMod() {
        val entry = "/**\n * @neri 1\n */"
        assertFalse(checkNotNull(packageOf("```js\n$entry\n```")).isPackage)
        val several = checkNotNull(packageOf("```js mod.js\n$entry\nimport './lib/a.js'\n```\n```js lib/a.js\nexport {}\n```"))
        assertEquals(setOf("mod.js", "lib/a.js"), several.sizes.keys)
        assertNull(packageOf("no code at all"))
        assertNull("a file and a folder of the same name", packageOf("```js mod.js\n$entry\n```\n```txt a.txt\nx\n```\n```txt a.txt/b.txt\nx\n```"))
    }

    @Test
    fun thePromptHoldsTheImportantFilesFirst() {
        val content = copy("mod.js" to "m", "data/a.json" to "[]", "lib/a.js" to "a", "lib/open.js" to "o".repeat(3_000), "lib/large.js" to "l\n".repeat(50_000), "assets/a.png" to "x")
        val (files, others) = assistantFiles(content, "lib/open.js")
        assertEquals(listOf("mod.js", "lib/open.js", "lib/a.js", "data/a.json"), files.keys.toList())
        assertEquals(listOf("assets/a.png", "lib/large.js"), others)
    }

    // ---------- 导出 ----------

    @Test
    fun exportedFilesHaveSafeNamesAndDoNotPileUp() {
        assertEquals("a-b", exportName(" a/b. "))
        assertEquals("mod", exportName("???"))
        assertEquals("歌词 工具.zip", ModExport("歌词 工具") { ModPackage.ofScript("") }.fileName)
        var now = 10_000_000L
        val files = ModExportFiles(folder.root) { now }
        val first = files.write("a.zip", byteArrayOf(1))
        first.parentFile!!.setLastModified(now)
        now += 60_000
        val second = files.write("a.zip", byteArrayOf(2))
        second.parentFile!!.setLastModified(now)
        assertArrayEquals(byteArrayOf(1), first.readBytes())
        now += 60 * 60 * 1000L
        files.write("b.zip", byteArrayOf(3))
        assertFalse(first.exists())
        assertTrue("someone may still be reading it", File(second.path).exists())
    }

    @Test
    fun picturesAreReadSmall() {
        assertEquals(1, sampleSize(1200, 800))
        assertEquals(1, sampleSize(2000, 100))
        assertEquals(4, sampleSize(5000, 3000))
    }
}
