package moe.ouom.neriplayer.mod.authoring.project

import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.authoring.AssistantTask
import moe.ouom.neriplayer.mod.authoring.ModAuthoring
import moe.ouom.neriplayer.mod.authoring.script.ScriptCompletionTest
import moe.ouom.neriplayer.mod.authoring.script.ScriptDesk
import moe.ouom.neriplayer.mod.authoring.script.ScriptOutline
import moe.ouom.neriplayer.mod.authoring.script.ScriptSuggestion
import moe.ouom.neriplayer.mod.authoring.script.SuggestionKind
import moe.ouom.neriplayer.mod.manifest.ManifestException
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.mod.pack.PackPaths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 改名、自动写 import、跳到写着它的地方 */
class ScriptMovesTest {
    private val desk = ScriptDesk(ScriptCompletionTest.api, chinese = true, language = "zh")
    private val header = "/**\n * @neri 1\n * @id com.example.a\n * @name A\n * @icon assets/logo.png\n */\n"
    private val project = ScriptProject(
        mapOf(
            "mod.js" to header + "import { a } from './lib/a.js'\nimport './lib/deep/b.js'\nconst later = () => import(\"/lib/a.js\")\n" +
                "const LOGO = 'assets/logo.png'\n// './lib/a.js'\nneri.log('lib/a.js is nice')",
            "lib/a.js" to "import { b } from './deep/b.js'\nimport words from '../data/words.json'\nexport const a = b",
            "lib/deep/b.js" to "import { a } from '../a.js'\nexport const b = 1",
            "data/words.json" to "[]"
        ),
        setOf("mod.js", "lib/a.js", "lib/deep/b.js", "data/words.json", "assets/logo.png")
    )

    private fun moved(from: String, to: String): Map<String, String> = ScriptMoves.edits(project, from, to).mapValues { (path, edits) ->
        edits.foldRight(project.texts.getValue(path)) { edit, text -> text.replaceRange(edit.from, edit.to, edit.text) }
    }

    @Test
    fun everythingThatPointsToAFileFollowsIt() {
        val texts = moved("lib/a.js", "parts/new/a2.js")
        assertTrue(texts.getValue("mod.js"), "import { a } from './parts/new/a2.js'\nimport './lib/deep/b.js'\nconst later = () => import(\"/parts/new/a2.js\")" in texts.getValue("mod.js"))
        assertTrue("comments and other texts stay", "// './lib/a.js'\nneri.log('lib/a.js is nice')" in texts.getValue("mod.js"))
        assertEquals("import { a } from '../../parts/new/a2.js'\nexport const b = 1", texts["lib/deep/b.js"])
        assertEquals("import { b } from '../../lib/deep/b.js'\nimport words from '../../data/words.json'\nexport const a = b", texts["lib/a.js"])
        assertEquals("only the name changes", setOf("mod.js", "lib/deep/b.js"), moved("lib/a.js", "lib/c.js").keys)
        assertEquals(setOf("lib/a.js"), moved("data/words.json", "data/list.json").keys)
    }

    @Test
    fun picturesAreFollowedToo() {
        val texts = moved("assets/logo.png", "assets/mark.png")
        assertEquals(setOf("mod.js"), texts.keys)
        assertTrue("@icon assets/mark.png\n" in texts.getValue("mod.js") && "const LOGO = 'assets/mark.png'" in texts.getValue("mod.js"))
        assertEquals(emptyMap<String, String>(), moved("assets/none.png", "x.png"))
    }

    private val code = ModPackage.of(
        mapOf(
            "mod.js" to "import { a } from './lib/a.js'\nimport './lib/deep/b.js'\nconst later = () => import(\"/lib/a.js\")\nneri.assets.text('data/x.csv')\n// './lib/a.js'",
            "lib/a.js" to "import { b } from './deep/b.js'\nimport words from '../data/words.json'\nexport const a = b",
            "lib/deep/b.js" to "import { a } from '../a.js'\nimport './later.js'\nexport const b = 1",
            "data/words.json" to "[]", "data/x.csv" to "1"
        ).mapValues { it.value.toByteArray() }
    )

    @Test
    fun aMovedFileKeepsWhatItHoldsAndIsFound() {
        val moved = ScriptMoves.apply(code, "lib/a.js", "parts/new/a2.js")
        assertFalse("lib/a.js" in moved.sizes)
        assertEquals(
            "import { a } from './parts/new/a2.js'\nimport './lib/deep/b.js'\nconst later = () => import(\"/parts/new/a2.js\")\nneri.assets.text('data/x.csv')\n// './lib/a.js'",
            moved.text("mod.js")
        )
        assertEquals("import { a } from '../../parts/new/a2.js'\nimport './later.js'\nexport const b = 1", moved.text("lib/deep/b.js"))
        assertEquals("what it imports itself is still found", "import { b } from '../../lib/deep/b.js'\nimport words from '../../data/words.json'\nexport const a = b", moved.text("parts/new/a2.js"))
        val deeper = ScriptMoves.apply(code, "lib/deep/b.js", "lib/b.js")
        assertEquals("a file nobody has written yet stays where it was meant to be", "import { a } from './a.js'\nimport './deep/later.js'\nexport const b = 1", deeper.text("lib/b.js"))
    }

    @Test
    fun thePathsOfDataFollowToo() {
        val moved = ScriptMoves.apply(ScriptMoves.apply(code, "data/x.csv", "assets/y.csv"), "data/words.json", "assets/words.json")
        assertTrue(moved.script, "neri.assets.text('assets/y.csv')" in moved.script)
        assertTrue("import words from '../assets/words.json'" in checkNotNull(moved.text("lib/a.js")))
        assertEquals("[]", moved.text("assets/words.json"))
    }

    /** 路径里可以有单引号、反引号和空格，写进代码以后仍然要是一段完整的文字 */
    @Test
    fun namesWithQuotesAndSpacesDoNotBreakTheCode() {
        val entry = "/**\n * @neri 1\n * @icon assets/a.txt\n */\nimport words from './assets/a.txt'\nneri.assets.text('assets/a.txt')\n" +
            "neri.assets.text(`assets/a.txt`)\nneri.log(`\${x}assets/a.txt`, /assets.a.txt/)\nimport '/assets/a.txt"
        fun moved(from: String, to: String, script: String): String =
            checkNotNull(ScriptMoves.apply(ModPackage.of(mapOf("mod.js" to script.toByteArray(), from to byteArrayOf(1))), from, to).text("mod.js"))
        val apostrophe = moved("assets/a.txt", "assets/it's my.txt", entry)
        assertEquals(
            "/**\n * @neri 1\n * @icon assets/it's my.txt\n */\nimport words from \"./assets/it's my.txt\"\nneri.assets.text(\"assets/it's my.txt\")\n" +
                "neri.assets.text(`assets/it's my.txt`)\nneri.log(`\${x}assets/a.txt`, /assets.a.txt/)\nimport \"/assets/it's my.txt\"", apostrophe
        )
        assertEquals("and back again", 0, "it's".toRegex().findAll(moved("assets/it's my.txt", "assets/a.txt", apostrophe)).count())
        val template = moved("assets/a.txt", "assets/\${a}.txt", entry)
        assertTrue(template, "neri.assets.text('assets/\${a}.txt')\nneri.assets.text(\"assets/\${a}.txt\")" in template)
    }

    @Test
    fun pathsWithQuotesAreWrittenSafelyEverywhere() {
        val files = ScriptProject(mapOf("mod.js" to ""), setOf("mod.js", "it's/a.json", "b.json"))
        assertEquals("import a from \"./it's/a.json\"\n", ScriptImports.add("", "mod.js", "it's/a.json", "")!!.text.trim() + "\n")
        val text = "import a from './a.json'"
        val problem = desk.review(ScriptProject(mapOf("mod.js" to header + text), files.paths)).first { it.fix != null && it.detail == "./a.json" }
        val fix = checkNotNull(problem.fix)
        assertEquals("import a from \"./it's/a.json\"", (header + text).replaceRange(fix.from, fix.to, fix.text).substring(header.length))
        fun offered(code: String) = desk.glance(code, code.length, project = files, path = "mod.js").suggestions.map { it.label }
        assertEquals(listOf("./b.json"), offered("import a from './").filter { "json" in it })
        assertEquals(setOf("./b.json", "./it's/a.json"), offered("import a from \"./").filter { "json" in it }.toSet())
    }

    @Test
    fun aPathThatCannotBeUsedChangesNothing() {
        assertThrows(ManifestException::class.java) { ScriptMoves.apply(code, "lib/a.js", "../a.js") }
        assertThrows(ManifestException::class.java) { ScriptMoves.apply(code, "lib/a.js", "lib/文件.js") }
        assertThrows(ManifestException::class.java) { ScriptMoves.apply(code, "lib/a.js", "lib/a.exe") }
    }

    // ---------- 自动引用 ----------

    /** `|` 是光标的位置，返回接受 [label] 以后的代码 */
    private fun accept(path: String, code: String, label: String, others: ScriptProject = project): String? {
        val text = code.replace("|", "")
        val around = ScriptProject(others.texts + (path to text), others.paths + path)
        val found = desk.glance(text, code.indexOf('|'), project = around, path = path).suggestions
            .firstOrNull { it.label == label && it.kind == SuggestionKind.Import } ?: return null
        val done = text.replaceRange(found.from, found.to, found.text)
        return found.also?.let { done.replaceRange(it.from, it.to, it.text) } ?: done
    }

    private val library = ScriptProject(
        mapOf("mod.js" to "", "lib/api.js" to "export const load = 1, save = 2\nexport default 3\nexport { more } from './deep/more.js'", "lib/deep/more.js" to "export function more() {}")
    )

    @Test
    fun aNameFromAnotherFileBringsItsImport() {
        assertEquals("${header.trimEnd()}\n\nimport { load } from './lib/api.js'\nload", accept("mod.js", "${header}lo|", "load", library))
        assertEquals("import { load } from './api.js'\n\nload", accept("lib/x.js", "lo|", "load", library))
        assertEquals("import { save, load } from './lib/api.js'\nload", accept("mod.js", "import { save } from './lib/api.js'\nlo|", "load", library))
        assertEquals("import x, {\n  save, load\n} from \"./lib/api.js\"\nload", accept("mod.js", "import x, {\n  save,\n} from \"./lib/api.js\"\nlo|", "load", library))
        assertEquals("import a from \"./a.json\";\nimport { load } from \"./lib/api.js\";\nload", accept("mod.js", "import a from \"./a.json\";\nlo|", "load", library))
        assertEquals("import * as api from './lib/api.js'\nimport { load } from './lib/api.js'\nload", accept("mod.js", "import * as api from './lib/api.js'\nlo|", "load", library))
        assertEquals(
            "an export is no import", "import { load } from './api.js'\n\nexport { save } from './api.js'\nload",
            accept("lib/y.js", "export { save } from './api.js'\nlo|", "load", library)
        )
    }

    @Test
    fun aNameUsedBeforeItsImportIsStillOffered() {
        assertEquals("import { load } from './lib/api.js'\n\nload()\nload", accept("mod.js", "load()\nlo|", "load", library))
        assertEquals("written out in full", "import { load } from './lib/api.js'\n\nload", accept("mod.js", "load|", "load", library))
    }

    @Test
    fun whatIsLeftToDoIsFoundInEveryFile() {
        val files = mapOf(
            "looks/a.agsl" to "half4 main(float2 p) {\n    // TODO: colours\n}", "lib/a.js" to "export const a = 1 // done\n", "mod.js" to "// TODO: name\n",
            "lib/long.js" to "// TODO: x\n".repeat(200)
        )
        val todos = ScriptOutline.todos(ScriptProject(files))
        assertEquals("a library full of notes does not bury the others", 100, todos.size)
        assertEquals(listOf("name mod.js:1", "x lib/long.js:1"), todos.take(2).map { "${it.name} ${it.at}" })
        assertEquals("colours looks/a.agsl:2", ScriptOutline.todos(ScriptProject(files - "lib/long.js")).last().let { "${it.name} ${it.at}" })
    }

    @Test
    fun aWholeFileCanBeImported() {
        fun added(text: String, file: String, target: String) = ScriptImports.add(text, "mod.js", file, target)?.let { text.replaceRange(it.from, it.to, it.text) }
        assertEquals("import { a, b } from './lib/a.js'\n\nx", added("x", "lib/a.js", "export const a = 1, b = 2\nexport default 3"))
        assertEquals("import playList from './data/play-list.json'\n\nx", added("x", "data/play-list.json", "[]"))
        assertEquals("import file2 from './2.js'\n\nx", added("x", "2.js", "export default 1"))
        assertEquals("import './lib/a.js'\n\nx", added("x", "lib/a.js", "console.log(1)"))
        assertNull(added("import './lib/a.js'\nx", "lib/a.js", ""))
    }

    @Test
    fun whatIsAlreadyThereIsNotOfferedAgain() {
        assertNull(accept("mod.js", "import { load } from './lib/api.js'\nlo|", "load", library))
        assertNull(accept("mod.js", "import { other as load } from './z.js'\nlo|", "load", library))
        assertNull("declared here", accept("mod.js", "function load() {}\nlo|", "load", library))
        assertNull("nothing typed yet", accept("mod.js", "|", "load", library))
        assertNull("a member of something", accept("mod.js", "x.lo|", "load", library))
        assertNull("written as something else", accept("mod.js", "import { load as x } from './lib/api.js'\nlo|", "default", library))
        val offered = desk.glance("mo", 2, project = library).suggestions.filter { it.kind == SuggestionKind.Import }
        assertEquals("only from the file that has it", listOf("more from ./lib/deep/more.js"), offered.map { "${it.label} ${it.detail}" })
    }

    // ---------- 跳过去 ----------

    private fun jump(path: String, code: String): String? {
        val text = code.replace("|", "")
        val glance = desk.glance(text, project = project, path = path)
        return ScriptJumps.at(text, glance.reading.tokens, glance.links, code.indexOf('|'), path, project.paths)?.let { "${it.file} ${it.name}" }
    }

    @Test
    fun importsLeadToTheirFiles() {
        assertEquals("lib/a.js null", jump("mod.js", "import { a } from './lib/|a.js'"))
        assertEquals("lib/a.js a", jump("mod.js", "import { a as x } from './lib/a.js'\nx|()"))
        assertEquals("lib/a.js default", jump("mod.js", "import x from './lib/a.js'\nfoo(|x)"))
        assertEquals("lib/a.js null", jump("mod.js", "import * as all from './lib/a.js'\n|all.a"))
        assertEquals("assets/logo.png null", jump("lib/a.js", "neri.assets.bytes('assets/lo|go.png')"))
        assertNull(jump("mod.js", "import { a } from './lib/a.js'\nz.a|"))
        assertNull(jump("mod.js", "import { a } from './lib/none.js'\na|"))
        assertNull(jump("mod.js", "'|'"))
        assertNull("no file of the mod", jump("mod.js", "'./lib/n|one.js'"))
        assertNull("far too long for a path", jump("mod.js", "'./|${"a".repeat(PackPaths.MAX_CHARS)}.js'"))
        assertNull(jump("mod.js", "const b = 1 |"))
    }

    @Test
    fun theLineOfADefinitionIsFound() {
        val text = "// load\nconst x = 1\nexport async function load() {}\nexport default { load }\nexport { x as y,\n z }\n"
        assertEquals(listOf(3, 2, 4, 5, 1, 1), listOf("load", "x", "default", "y", "nothing", null).map { ScriptJumps.lineOf(text, it) })
    }

    @Test
    fun otherFilesAreOnlyColoured() {
        val data = desk.glance("""{"a": "登录", "b": 1}""", 3, project = project, path = "i18n/zh.json")
        assertTrue(data.reading.tokens.size > 0)
        assertEquals(emptyList<ScriptSuggestion>(), data.suggestions)
        val notes = desk.glance("# neri.st", 9, explicit = true, project = project, path = "README.md")
        assertEquals(0, notes.reading.tokens.size)
        assertEquals(9, notes.columns)
    }

    // ---------- AI 的回答 ----------

    @Test
    fun anAnswerWithSeveralFilesIsRead() {
        val answer = """
            好的，改了两个文件：

            ```js mod.js
            /** @neri 1 */
            import './lib/api.js'
            ```

            ### `lib/api.js`
            ```javascript
            export const a = 1
            ```

            ````md README.md
            # A
            ```js
            x()
            ```
            ````

            ```json title="i18n/zh.json"
            {}
            ```

            ```bash
            adb push mod.zip
            ```

            ```js lib/half.js
            export const
        """.trimIndent()
        val files = extractFiles(answer)
        assertEquals(listOf("mod.js", "lib/api.js", "README.md", "i18n/zh.json"), files.keys.toList())
        assertEquals("/** @neri 1 */\nimport './lib/api.js'\n", files["mod.js"])
        assertEquals("# A\n```js\nx()\n```\n", files["README.md"])
        assertEquals(emptyMap<String, String>(), extractFiles("```js\n/** @neri 1 */\n```"))
        assertEquals("the one with the header is the entry", setOf(PackPaths.ENTRY, "a.js"), extractFiles("```\n/**\n * @neri 1\n */\n```\n1. a.js：\n```js\n1\n```").keys)
        assertEquals(emptyMap<String, String>(), extractFiles("```js ../a.js\n1\n```\n```png x.png\n1\n```"))
    }

    @Test
    fun severalFilesGoIntoThePrompt() {
        val task = AssistantTask("x", files = mapOf("mod.js" to "/** mine */", "lib/a.js" to "let a"), others = listOf("assets/a.png"))
        val text = ModAuthoring({ if (it == "neri-mod.d.ts") "" else HostEngine.runtimeScript(it) }, { "en" }).prompt().build(task, "/** example */")
        assertTrue("```js mod.js\n/** mine */\n```" in text && "```js lib/a.js\nlet a\n```" in text && "- `assets/a.png`" in text)
        assertTrue("/** example */" !in text)
    }
}
