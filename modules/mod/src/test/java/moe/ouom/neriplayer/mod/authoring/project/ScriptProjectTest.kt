package moe.ouom.neriplayer.mod.authoring.project

import moe.ouom.neriplayer.mod.authoring.script.ScriptCompletionTest
import moe.ouom.neriplayer.mod.authoring.script.ScriptDesk
import moe.ouom.neriplayer.mod.authoring.script.ScriptMention
import moe.ouom.neriplayer.mod.authoring.script.ScriptProblem
import moe.ouom.neriplayer.mod.authoring.script.ScriptProblemKind.Manifest
import moe.ouom.neriplayer.mod.authoring.script.ScriptProblemKind.MissingFile
import moe.ouom.neriplayer.mod.authoring.script.ScriptProblemKind.Syntax
import moe.ouom.neriplayer.mod.authoring.script.ScriptScanner
import moe.ouom.neriplayer.mod.authoring.script.ScriptSuggestion
import moe.ouom.neriplayer.mod.authoring.script.syntaxProblem
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.mod.pack.PackPaths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 几个文件放在一起查 */
class ScriptProjectTest {
    private val desk = ScriptDesk(ScriptCompletionTest.api, chinese = true, language = "zh")

    private fun entry(body: String, vararg tags: String) =
        "/**\n * @neri 1\n * @id com.example.a\n * @name A\n${tags.joinToString("") { " * $it\n" }} */\n$body"

    private fun project(entry: String, vararg files: Pair<String, String>) = ScriptProject(mapOf(PackPaths.ENTRY to entry) + files)

    private fun review(entry: String, vararg files: Pair<String, String>) = desk.review(project(entry, *files))

    private fun found(problems: List<ScriptProblem>) = problems.map { "${it.kind.name} ${it.file}:${it.line} ${it.detail}" }

    /** 一直点修复，直到没有能修的 */
    private fun fixed(project: ScriptProject): Map<String, String> {
        var current = project
        while (true) {
            val edit = desk.review(current).firstNotNullOfOrNull(ScriptProblem::fix) ?: return current.texts
            current = ScriptProject(current.texts + (edit.file to current.texts.getValue(edit.file).replaceRange(edit.from, edit.to, edit.text)))
        }
    }

    private fun links(text: String) = ScriptLinks.of(text, ScriptScanner(text).scan())

    @Test
    fun everyFormOfImportIsRead() {
        val links = links(
            """
            import './a.js'
            import b from "./b.js"
            import * as c from './c.js'
            import d, { e, f as g, default as h } from './d.js'
            // import x from './commented.js'
            const later = async () => (await import('./later.js')).default
            const text = "import y from './text.js'"
            console.log(import.meta)
            import {
            """.trimIndent()
        )
        assertEquals(listOf("./a.js", "./b.js", "./c.js", "./d.js", "./later.js"), links.imports.map(ScriptImport::path))
        assertEquals(listOf("", "default", "", "default e f default", ""), links.imports.map { it.names.joinToString(" ", transform = ScriptMention::name) })
    }

    @Test
    fun everyFormOfExportIsRead() {
        val links = links(
            """
            export const one = () => { const inner = 1, other = 2 }, two = [1, 2]
            export let three
            export function four() {}
            export async function* five() {}
            export class Six {}
            const hidden = 1
            export const { seven, eight: nine } = hidden
            export { hidden as ten, one as default }
            export { eleven } from './e.js'
            export * from './all.js'
            export * as twelve from './t.js'
            """.trimIndent()
        )
        assertEquals("default eleven five four nine one seven Six ten three twelve two", links.exports.sortedWith(String.CASE_INSENSITIVE_ORDER).joinToString(" "))
        assertEquals(setOf("./all.js"), links.passesOn)
        assertEquals(listOf("./e.js", "./all.js", "./t.js"), links.imports.map(ScriptImport::path))
        assertEquals(setOf("default"), links("export default { a: 1 }").exports)
        assertEquals(
            "the braces of a template are part of the text", listOf("one", "two", "three"),
            links("export const one = (id) => `/a/\${id}/b/\${[id].join('/')}`\nexport const two = `\${1}`, three = 3\nconst hidden = 4").exports.toList()
        )
    }

    /** 没有写分号时，加一减一后面换行就是下一句。漏掉的话，给那个文件改名时这里不会跟着改 */
    @Test
    fun aStatementAfterCountingUpIsReadToo() {
        for (step in listOf("count++", "count--", "count++ ", "a + count++")) {
            val links = links("let count = 0, a = 1\nexport const b = $step\nimport('./other.js')\nexport const c = 1")
            assertEquals(step, listOf("./other.js") to listOf("b", "c"), links.imports.map(ScriptImport::path) to links.exports.toList())
        }
        assertEquals("the sum goes on in the next line", listOf("b", "c"), links("export const b = 1 +\nfunction () {}, c = 2").exports.toList())
        assertEquals(listOf("b", "c"), links("export const b = count+++\nfunction () {}, c = 2").exports.toList())
    }

    @Test
    fun permissionsAndHostsOfEveryFileGoIntoTheOneHeader() {
        val project = project(
            entry("import { load } from './lib/api.js'\nneri.hook('lyrics.load', load)", "@permission storage"),
            "lib/api.js" to "export const load = () => {\n  neri.settings.get('key')\n  return neri.http.fetch('https://a.example.com/x')\n}\nconst idle = () => { neri.player.next() }"
        )
        assertEquals(
            listOf("MissingPermission mod.js:8 lyrics.modify", "MissingPermission lib/api.js:3 network", "UndeclaredSetting lib/api.js:2 key", "UnusedPermission mod.js:5 storage"),
            found(desk.review(project))
        )
        val texts = fixed(project)
        assertEquals(project.texts["lib/api.js"], texts["lib/api.js"])
        assertTrue(texts.getValue("mod.js"), "@permission network a.example.com" in texts.getValue("mod.js") && "@permission storage" !in texts.getValue("mod.js"))
        assertEquals(emptyList<String>(), found(desk.review(ScriptProject(texts))))
        val other = review(entry("import './x.js'", "@permission network b.example.com"), "x.js" to "neri.http.fetch('https://c.example.com')\nneri.ui.tost('x')")
        assertEquals(listOf("UnknownCall x.js:2 neri.ui.tost", "MissingHost x.js:1 c.example.com"), found(other))
    }

    @Test
    fun aHalfWrittenImportIsNoImport() {
        val unfinished = listOf(
            "import", "import {", "import a", "import * as", "import * as a", "import a from", "import a from 5", "import('", "import(`./\${x}.js`)", "import.meta.url",
            "export *", "export * as", "export * as a", "export * from"
        )
        for (text in unfinished) assertEquals(text, emptyList<ScriptImport>(), links(text).imports)
        val named = links("export * as all from './b.js'")
        assertEquals(listOf(setOf("all"), setOf("all"), emptySet()), listOf(named.exports, named.brought, named.passesOn))
        assertEquals(mapOf("all" to ScriptLinks.ALL, "x" to ScriptLinks.DEFAULT), links("import x, * as all from './b.js'").imports.single().bindings)
    }

    @Test
    fun everyNameOfATakenApartValueIsExported() {
        val taken = mapOf(
            "export const [first, second] = [1, 2]" to setOf("first", "second"),
            "export const [a, , [b = [other, 1], ...c]] = list, d = 1" to setOf("a", "b", "c", "d"),
            "export const { a, b: c, d = other(1, x), 'e-f': g, ...h } = value\nneri.log(z)" to setOf("a", "c", "d", "g", "h"),
            "export let { a: { b }, c: [d], e } = value; const f = 1" to setOf("b", "d", "e"),
            "export const a = [x, y], { b } = z" to setOf("a", "b"),
            "export const [half" to setOf("half"), "export const {" to emptySet(),
            // 没有分号时，下一句从哪里开始和缩进没有关系
            "export const a = 1\n  export const b = 2\n\texport function c() {}" to setOf("a", "b", "c"),
            "export const a = b++\nexport const c = 1" to setOf("a", "c"),
            "export const a =\n  async () => 1, b =\n    new Set(), c = d\n      instanceof e, f = 1" to setOf("a", "b", "c", "f"),
            "export const a = this\n  function b() {}\n  export { d }" to setOf("a", "d"), "export const of = 1, a = `x\${\n new Y()}`, b = 1" to setOf("of", "a", "b")
        )
        for ((text, names) in taken) assertEquals(text, names, links(text).exports)
        val problems = review(entry("import { first, third } from './a.js'\nconsole.log(first, third)"), "a.js" to "export const [first, second] = [1, 2]")
        assertEquals(listOf("MissingExport mod.js:6 third"), found(problems))
    }

    @Test
    fun wrongImportsAreExplainedAndRepaired() {
        val project = project(
            entry("import { a, bee } from './lib/x'\nimport nothing from './lib/x.js'\nimport list from './data.json'\nimport image from './a.png'\nimport y from './y.js'\nimport { deep } from './lib/x.js'\nconsole.log(a, bee, nothing, list, image, y, deep)"),
            "lib/x.js" to "export const a = 1, been = 2\nexport * from './more.js'", "lib/more.js" to "export const deep = 1\nexport default 2", "data.json" to "[]", "a.png" to "", "other/y.js" to "export default 1"
        )
        val problems = desk.review(project)
        assertEquals(
            listOf("MissingFile mod.js:6 ./lib/x", "MissingExport mod.js:7 default", "NotImportable mod.js:9 ./a.png", "MissingFile mod.js:10 ./y.js"), found(problems)
        )
        assertEquals(listOf("./lib/x.js", null, null, "./other/y.js"), problems.map { it.fix?.text })
        val repaired = fixed(project).getValue("mod.js")
        assertTrue(repaired, "import { a, been } from './lib/x.js'" in repaired && "from './other/y.js'" in repaired)
        val outside = review(entry("import '../../x.js'\nimport 'lodash'"))
        assertEquals(listOf(MissingFile, MissingFile), outside.map(ScriptProblem::kind))
    }

    @Test
    fun aCircleOfFilesIsNoProblem() {
        val problems = review(
            entry("import { a } from './a.js'\nconsole.log(a)"), "a.js" to "export * from './b.js'\nexport const a = 1", "b.js" to "export * from './a.js'\nexport * from './gone.js'"
        )
        assertEquals(listOf("MissingFile b.js:2 ./gone.js"), found(problems))
    }

    @Test
    fun assetsAndTextsHaveToExist() {
        val problems = review(
            entry(
                "neri.assets.text('./a.txt')\nneri.assets.json('b.json')\nneri.assets.bytes('covers/' + name)\nneri.assets.text(`c/\${name}`)\n" +
                    "neri.t('login.title')\nneri.t('login.gone', { a: 1 })\nneri.t('login.' + name)"
            ),
            "a.txt" to "", "i18n/zh.json" to """{"login":{"title":"登录"}}"""
        )
        assertEquals(listOf("MissingFile mod.js:7 b.json", "UnknownText mod.js:11 login.gone"), found(problems))
    }

    @Test
    fun brokenDataFilesAreFound() {
        val problems = review(entry("console.log(1)"), "data/a.json" to "{\n  \"a\": 1,\n  oops }", "i18n/en.json" to "{ nope", "i18n/zh.json" to """{"a":[1]}""")
        assertEquals(setOf("data/a.json", "i18n/en.json", "i18n/zh.json"), problems.map(ScriptProblem::file).toSet())
        assertEquals(3, problems.first { it.file == "data/a.json" }.line)
        assertEquals(listOf(Manifest), problems.filter { it.file == "i18n/zh.json" }.map(ScriptProblem::kind))
        assertTrue(problems.filter { it.file != "i18n/zh.json" }.all { it.kind == Syntax })
    }

    /** 清单里的名字可以来自语言文件，那时不能说它没有名字 */
    @Test
    fun theHeaderIsReadWithItsTexts() {
        assertEquals(emptyList<String>(), found(review(entry("console.log(neri.t('name'))").replace("@name A", "@name %name%"), "i18n/en.json" to """{"name":"Sea"}""")))
        val broken = review(entry("import './x.js'").replace("@id com.example.a", "@id A"), "x.js" to "")
        assertEquals(listOf("Manifest mod.js:3 A"), found(broken))
        assertEquals("nothing is known without the entry", emptyList<String>(), found(desk.review(ScriptProject(mapOf("a.js" to "neri.nope()")))))
    }

    @Test
    fun chinesePunctuationIsFixedInItsOwnFile() {
        val texts = fixed(project(entry("import { a } from './a.js'\nconsole.log(a)"), "a.js" to "export const a = f（1）"))
        assertEquals("export const a = f(1)", texts["a.js"])
    }

    @Test
    fun theProjectOfAPackageKnowsPicturesByPathOnly() {
        val code = ModPackage.ofScript("x").with("a.png", "png").with("b.json", "{}").with("big.txt", " ".repeat(300 * 1024)).with("i18n/en.json", "{}")
        val project = ScriptProject.of(code)
        assertEquals(setOf("mod.js", "b.json", "i18n/en.json"), project.texts.keys)
        assertEquals(code.sizes.keys, project.paths)
        assertEquals("x", project.entry)
        assertEquals("", ScriptProject(emptyMap()).entry)
    }

    @Test
    fun pathsAreResolvedLikeTheEngineDoes() {
        fun resolve(from: String, written: String) = PackPaths.resolve(from, written)
        assertEquals(listOf("a.js", "lib/a.js", "a.js", "lib/x/a.js"), listOf(resolve("mod.js", "./a.js"), resolve("lib/b.js", "./a.js"), resolve("lib/b.js", "../a.js"), resolve("lib/b.js", "/lib/./x/a.js")))
        for (written in listOf("../a.js", "a.js", "https://a.example/x.js")) assertNull(written, resolve("mod.js", written))
        for ((from, to) in listOf("mod.js" to "lib/a.js", "lib/a.js" to "mod.js", "lib/a.js" to "lib/b.js", "a/b/c.js" to "a/d/e.js", "a/b.js" to "a/b/c.js")) {
            assertEquals("$from → $to", to, resolve(from, PackPaths.relative(from, to)))
        }
        assertEquals("./b.js", PackPaths.relative("lib/a.js", "lib/b.js"))
    }

    @Test
    fun theFileOfASyntaxErrorIsKnown() {
        val problem = syntaxProblem("SyntaxError: unexpected token\n    at lib/a.js:3:7\n    at mod.js:1")
        assertEquals("unexpected token lib/a.js:3", "${problem.detail} ${problem.file}:${problem.line}")
        assertEquals("mod.js:1", syntaxProblem("nothing known").let { "${it.file}:${it.line}" })
    }

    // ---------- 补全 ----------

    private val shelf = project(
        entry("import { load } from './lib/api.js'\nneri.http.fetch('https://a.example.com')", "@setting {\"key\":\"speed\",\"type\":\"switch\",\"title\":\"x\"}"),
        "lib/api.js" to "export const load = 1, save = 2\nexport default 3\nexport { more } from './deep/more.js'", "lib/deep/more.js" to "export const more = 1",
        "data/a.json" to "[]", "images/a b.png" to "", "i18n/zh.json" to """{"login":{"title":"登录"}}"""
    )

    /** `|` 是光标的位置 */
    private fun suggest(path: String, code: String): List<ScriptSuggestion> {
        val text = code.replace("|", "")
        return desk.glance(text, code.indexOf('|'), project = shelf, path = path).suggestions
    }

    private fun labels(path: String, code: String) = suggest(path, code).map(ScriptSuggestion::label)

    @Test
    fun importsOfferTheFilesAndTheirNames() {
        assertEquals(listOf("./data/a.json", "./lib/api.js", "./lib/deep/more.js"), labels("mod.js", "import x from '|'").filterNot { "i18n" in it })
        assertEquals(listOf("./deep/more.js"), labels("lib/api.js", "import './de|"))
        assertEquals(listOf("../api.js"), labels("lib/deep/more.js", "const a = await import(\"../ap|\")"))
        assertEquals(listOf("load", "save", "more"), labels("mod.js", "import { | } from './lib/api.js'"))
        assertEquals(listOf("save"), labels("mod.js", "import { load as x, more, s| } from './lib/api.js'"))
        assertEquals(emptyList<String>(), labels("mod.js", "import { | }"))
        val whole = suggest("mod.js", "import x from './li|b/api.js'").first { it.label == "./lib/api.js" }
        assertEquals("the rest of the old path is replaced", "import x from './lib/api.js'", "import x from './lib/api.js'".replaceRange(whole.from, whole.to, whole.text))
    }

    @Test
    fun assetsTextsAndSettingsAreOfferedByName() {
        assertEquals(listOf("images/a b.png"), labels("mod.js", "neri.assets.bytes('images/|')"))
        val text = suggest("lib/api.js", "neri.t('|')").single()
        assertEquals("login.title 登录", "${text.label} ${text.about}")
        assertEquals(listOf("speed"), labels("lib/api.js", "neri.settings.get('|')"))
        assertEquals(listOf("a.example.com"), labels("lib/api.js", "/**\n * @permission network |"))
        assertEquals("without the other files there is nothing to offer", emptyList<ScriptSuggestion>(), desk.glance("neri.assets.text('')", 18).suggestions)
    }
}
