package moe.ouom.neriplayer.mod.authoring

import java.io.File
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.authoring.icon.ModGlyphTest
import moe.ouom.neriplayer.mod.authoring.icon.ModIconChoice
import moe.ouom.neriplayer.mod.authoring.icon.SvgIcon
import moe.ouom.neriplayer.mod.authoring.project.ScriptProject
import moe.ouom.neriplayer.mod.authoring.script.OutlineKind
import moe.ouom.neriplayer.mod.authoring.script.ScriptCompletionTest
import moe.ouom.neriplayer.mod.authoring.script.ScriptDesk
import moe.ouom.neriplayer.mod.authoring.script.ScriptOutline
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.mod.manifest.ModIconLayer
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.pack.ModWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModStartersTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val identity = ModIdentity("my.mod-abc", "我的 */ 模组\n第二行", "作者", "说明", listOf("https://music.example.org/v1", "cdn.example.org"))

    private val shelf = File(System.getProperty("neri.mod.assets"), "starters")
    private var language = "zh"
    private val authoring = ModAuthoring({ HostEngine.runtimeScript(it) }, { language })

    private fun starter(key: String, chinese: Boolean = true): ModStarter {
        language = if (chinese) "zh" else "en"
        return authoring.starter(key)
    }

    @Test
    fun everyFileIsListed() {
        val folders = checkNotNull(shelf.listFiles(File::isDirectory)).associateBy(File::getName)
        assertEquals(folders.keys.sorted(), ModStarter.KEYS.sorted())
        for ((key, starterFolder) in folders) {
            val present = starterFolder.walk().filter(File::isFile).map { it.relativeTo(starterFolder).invariantSeparatorsPath }.toSet()
            val built = starter(key).build(identity)
            val expected = present - setOf("README.zh.md", "README.en.md") + if (present.size > 1) setOf("README.md") else emptySet()
            assertEquals("$key, see starters/files.json", expected, built.sizes.keys)
            assertEquals("only the script for LX Music stays one file", key != "lx", built.isPackage)
        }
    }

    @Test
    fun everyStarterIsCleanInBothLanguages() {
        val desk = ScriptDesk(ScriptCompletionTest.api, chinese = true, language = "zh")
        for (key in ModStarter.KEYS) for (chinese in listOf(true, false)) {
            val starter = starter(key, chinese)
            val built = starter.build(if (chinese) identity else ModIdentity("my.mod-abc", "Mine"))
            val name = "$key ${if (chinese) "zh" else "en"}"
            val project = ScriptProject.of(built)
            assertEquals(name, emptyList<String>(), desk.review(project).map { "${it.file}:${it.line} ${it.kind} ${it.detail}" })
            for ((path, text) in project.texts) {
                assertFalse("$name $path still has marks", "//zh" in text || "//en" in text || "{{" in text)
                // 清单里两种语言都写着，代码里只有专门给中文界面写的那几行
                val shown = text.substringAfter("*/").lines().filterNot { "'zh'" in it || "zh:" in it }.joinToString("\n")
                if (!chinese && path != "i18n/zh.json") assertFalse("$name $path", Regex("\\p{IsHan}").containsMatchIn(shown))
            }
            assertEquals("$name says something in its own language", chinese, Regex("\\p{IsHan}").containsMatchIn(starter.manifest.name))
            assertTrue("$name shows what to change", project.texts.values.flatMap(ScriptOutline::of).any { it.kind == OutlineKind.Todo })
            assertEquals(name, starter.permissions, ModManifestParser.parse(built.script).requestedPermissions)
        }
    }

    @Test
    fun theReadmeSaysWhichFileDoesWhat() {
        for (key in ModStarter.KEYS) for (chinese in listOf(true, false)) {
            val built = starter(key, chinese).build(ModIdentity("my.mod-abc", "Mine", description = "What it is for"))
            val text = built.text("README.md") ?: continue
            assertTrue(text, text.startsWith("# Mine\n\nWhat it is for\n\n|"))
            for (path in built.sizes.keys - "README.md") {
                assertTrue("$key does not explain $path", "`$path`" in text || "`${path.substringBefore('/')}/`" in text)
            }
            for (path in Regex("`([\\w-]+/[\\w./-]+)`").findAll(text).map { it.groupValues[1] }) assertTrue("$key names $path", path in built.sizes)
        }
        assertTrue("nothing entered: the text of the starter", "\n\n${starter("source").manifest.description}\n\n" in checkNotNull(starter("source").build(ModIdentity("my.a", "A")).text("README.md")))
    }

    private fun gaps(text: String) = Regex("\\{(\\w+)\\}").findAll(text).map { it.value }.toSet()

    @Test
    fun bothLanguagesHaveTheSameTexts() {
        for (key in ModStarter.KEYS) {
            val built = starter(key).build(identity)
            val (chinese, english) = listOf("i18n/zh.json", "i18n/en.json").map { path -> built.text(path)?.let { ModWords.parse(path, it) }.orEmpty() }
            assertEquals(key, chinese.keys, english.keys)
            assertEquals("$key: the same gaps are filled in", chinese.mapValues { gaps(it.value) }, english.mapValues { gaps(it.value) })
        }
    }

    @Test
    fun theGuideTextStaysOutOfTheNewMod() {
        for (key in ModStarter.KEYS) for (chinese in listOf(true, false)) {
            val starter = starter(key, chinese)
            assertTrue("$key says what to expect", starter.result.isNotBlank())
            for (text in starter.needs + starter.result) assertEquals("$key: $text", chinese, Regex("\\p{IsHan}").containsMatchIn(text))
            val source = starter.build(identity).script
            assertFalse(key, "@result" in source || "@needs" in source || "//icons" in source || "//end" in source)
        }
        assertEquals("one text per language", starter("source").needs.size, starter("source", chinese = false).needs.size)
        assertEquals(ModStarterGroup.entries.toSet(), ModStarter.KEYS.map { starter(it).group }.toSet())
    }

    @Test
    fun theChosenIconAndColorReplaceTheOnesOfTheStarter() {
        val line = SvgIcon.read("<svg viewBox='0 0 24 24' fill='none' stroke='red' stroke-width='1.5'><path d='M4 4H20'/></svg>")
        val manifest = ModManifestParser.parse(starter("menu").build(identity.copy(icon = line.manifestText, color = "#336699")).script)
        assertEquals("stroke=1.5 M4 4H20", manifest.icon)
        assertEquals("#336699", manifest.color)
        assertEquals(ModIconLayer("M4 4H20", stroke = 1.5f), ModIcon.ofManifest(manifest.icon).layers.single())
        val plain = ModManifestParser.parse(starter("menu").build(identity.copy(icon = "", color = "")).script)
        assertEquals("nothing chosen shows the first letter", "" to "", plain.icon to plain.color)
        assertEquals("left alone it keeps its own", starter("menu").manifest.icon, ModManifestParser.parse(starter("menu").build(identity).script).icon)
    }

    @Test
    fun chosenNavigationIconsAreWrittenIntoTheCode() = runBlocking {
        HostEngine.require()
        val glyph = ModGlyphTest.glyphs().first { it.key == "Home" }
        val own = ModIconChoice(SvgIcon.read("<svg viewBox='0 0 24 24'><path fill-rule='evenodd' d='M4 4H20'/><path fill='none' stroke='red' d='M0 0H9'/></svg>").shapes)
        val source = starter("icons").build(identity.copy(icons = linkedMapOf("nav.home" to ModIconChoice(glyph), "home.title" to own))).script
        assertFalse("the example is gone", "M4 11L12 4L20 11V20H4Z" in source)
        ModTestHarness(folder.root).use { harness ->
            val mod = harness.install(source)
            assertEquals(harness.log(mod.id), setOf("nav.home", "home.title"), mod.contributions.ui.icons.keys)
            assertEquals(ModIconChoice(glyph).icon(), mod.contributions.ui.icons["nav.home"])
            assertEquals(own.icon(), mod.contributions.ui.icons["home.title"])
        }
    }

    @Test
    fun theExampleIconOnlyStaysWhenNobodyWasAsked() {
        val example = "M4 11L12 4L20 11V20H4Z"
        assertTrue(example in starter("icons").build(identity).script)
        assertFalse("every icon was taken away again", example in starter("icons").build(identity.copy(icons = emptyMap())).script)
    }

    @Test
    fun theAnswersEndUpInTheHeader() {
        val built = starter("source").build(identity)
        val manifest = ModManifestParser.parse(built.script)
        assertEquals("my.mod-abc", manifest.id)
        assertEquals("a name cannot end the comment early", "我的 模组 第二行", manifest.name)
        assertEquals("作者", manifest.author)
        assertEquals(listOf("music.example.org", "cdn.example.org"), manifest.networkHosts)
        assertTrue("https://music.example.org'" in checkNotNull(built.text("lib/api.js")))
        assertTrue(starter("source").asksForHosts)
        assertFalse(starter("login").asksForHosts)
        assertEquals("", ModManifestParser.parse(starter("menu").build(ModIdentity("my.a", "A")).script).author)
    }

    @Test
    fun everyStarterRuns() = runBlocking {
        HostEngine.require()
        ModTestHarness(folder.root).use { harness ->
            for (key in ModStarter.KEYS) for (chinese in listOf(true, false)) {
                val starter = starter(key, chinese)
                val built = starter.build(ModIdentity("my.$key", key))
                assertNull(key, harness.manager.checkSyntax(built))
                harness.language = language
                val mod = harness.install(built)
                val declared = mod.contributions
                if (key != "blank") assertEquals("$key: ${harness.log(mod.id)}", "", harness.log(mod.id))
                assertTrue("$key declares nothing", key == "blank" || declared != ModContributions())
                assertEquals(key == "lx", mod.manifest.kind == ModKind.Lx)
            }
        }
    }

    @Test
    fun syntaxIsCheckedWithoutRunning() = runBlocking {
        HostEngine.require()
        ModTestHarness(folder.root).use { harness ->
            assertNull(harness.manager.checkSyntax("neri.nothing.at.all(); while (true) {}"))
            val failure = checkNotNull(harness.manager.checkSyntax("const a = 1\n\nfunction (\n"))
            assertTrue(failure, failure.startsWith("SyntaxError"))
            assertEquals(3, scriptLine(failure))
            assertEquals("the sandbox is shared and stays for the next check", 1, harness.connector.connections.get())
        }
    }

    @Test
    fun newIdsDiffer() {
        val first = ModStarter.newId(1_800_000_000_000)
        assertTrue(first, first.startsWith("my.mod-"))
        assertFalse(first == ModStarter.newId(1_800_000_001_000))
    }
}
