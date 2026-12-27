package moe.ouom.neriplayer.mod

import java.io.File
import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import moe.ouom.neriplayer.mod.manifest.ManifestException
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.LxMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BundledModsTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val opened = ArrayList<ModTestHarness>()

    @Before
    fun requireEngine() = HostEngine.require()

    @After
    fun close() = opened.forEach(ModTestHarness::close)

    private fun open(stamp: String = "1") = ModTestHarness(folder.root, ModTestHarness.assets(stamp)).also(opened::add)

    @Test
    fun everyBundledFileCarriesItsOwnIdentityInBothLanguages() {
        val bundle = ModTestHarness.assets()
        for (id in bundle.ids) {
            val chinese = ModManifestParser.parse(bundle.read(id), "zh-CN")
            val english = ModManifestParser.parse(bundle.read(id), "en")
            assertEquals(id, chinese.id)
            assertTrue(id, chinese.description.isNotEmpty() && chinese.icon.isNotEmpty() && chinese.color.isNotEmpty())
            for (text in listOf(english.name, english.description) + english.settings.map { it.title }) {
                assertFalse("$id: $text", text.any { it in '\u4e00'..'\u9fff' })
            }
        }
    }

    @Test
    fun onlyTheSourceHostAndFestivalsAreOnAtFirstAndEveryModCanBeTurnedOn() = runBlocking {
        val harness = open()
        val manager = harness.manager
        assertEquals(BundledMods.IDS, manager.mods.value.map { it.id })
        assertEquals(listOf(BundledMods.LX_HOST, FESTIVAL), manager.mods.value.filter { it.enabled }.map { it.id })
        harness.waitFor("festivals to describe themselves") { manager.find(FESTIVAL)?.contributions?.ui?.schedule?.isNotEmpty() == true }
        assertTrue("an ordinary day looks as usual", manager.appearance.value.icons.isEmpty())
        for (id in BundledMods.IDS - BundledMods.LX_HOST) {
            manager.setEnabled(id, true)
            val ui = checkNotNull(manager.find(id)).contributions.ui
            assertTrue("$id: ${harness.log(id)}", ui.background != null || ui.effects.isNotEmpty() || ui.schedule.isNotEmpty())
        }
        manager.uninstall("neri.snow")
        assertNotNull("bundled mods can only be turned off", manager.find("neri.snow"))
    }

    /** 早先装上时它是关着的，更新后打开一次；用户再关掉就不再动它 */
    @Test
    fun festivalsAreTurnedOnOnceAndThenLeftToTheUser() = runBlocking {
        val index = folder.root.resolve("index.json")
        val first = open()
        // 自带的模组一个一个登记，要等全部写完，否则晚到的那次写入会盖掉下面改过的内容
        first.waitFor("the index") { index.exists() && ModTestHarness.assets().ids.all { it in index.readText() } }
        first.close()
        val old = Json.parseToJsonElement(index.readText()).jsonArray.map { mod ->
            JsonObject(mod.jsonObject - "defaulted" - "enabled")
        }
        index.writeText(JsonArray(old).toString())

        val updated = open(stamp = "2")
        assertEquals(true, updated.manager.find(FESTIVAL)?.enabled)
        assertEquals("other choices are kept", false, updated.manager.find(BundledMods.LX_HOST)?.enabled)
        updated.manager.setEnabled(FESTIVAL, false)
        updated.waitFor("the index") {
            Json.parseToJsonElement(index.readText()).jsonArray.map { it.jsonObject }
                .any { it["defaulted"] == JsonPrimitive(true) && it["enabled"] != JsonPrimitive(true) }
        }
        updated.close()
        assertEquals(false, open(stamp = "3").manager.find(FESTIVAL)?.enabled)
    }

    @Test
    fun festivalsFollowTheCalendarWithoutRunningAnything() = runBlocking {
        val harness = open()
        harness.manager.setEnabled(FESTIVAL, true)
        for (date in listOf("2026-10-30", "2026-12-25", "2027-01-01", "2027-02-05", "2027-02-13", "2027-02-20", "2027-09-15", "2030-02-03")) {
            harness.today = LocalDate.parse(date)
            harness.manager.refreshToday()
            harness.waitFor(date) { harness.manager.appearance.value.icons.keys == ICON_SLOTS }
        }
        for (date in listOf("2026-03-20", "2026-11-01")) {
            harness.today = LocalDate.parse(date)
            harness.manager.refreshToday()
            harness.waitFor(date) { harness.manager.appearance.value.icons.isEmpty() }
        }
        harness.today = LocalDate.parse("2026-10-31")
        harness.manager.refreshToday()
        harness.waitFor("the greeting") { harness.manager.appearance.value.texts("zh-CN")["home_greeting_evening"] == "万圣节快乐" }
        assertEquals("Happy Halloween", harness.manager.appearance.value.texts("en")["home_greeting_noon"])
        assertTrue("the player page keeps its look", harness.manager.appearance.value.layers.isEmpty())
    }

    @Test
    fun oneFestivalCanStayAllYear() = runBlocking {
        val harness = open()
        val manager = harness.manager
        manager.setEnabled(FESTIVAL, true)
        assertTrue(manager.appearance.value.icons.isEmpty())
        manager.setSetting(FESTIVAL, "always", JsonPrimitive("spring"))
        harness.waitFor("Spring Festival") { manager.appearance.value.texts("zh")["home_greeting_noon"] == "新春快乐" }
        val pinned = manager.appearance.value.icons
        assertEquals(ICON_SLOTS, pinned.keys)
        harness.today = LocalDate.parse("2026-10-31")
        manager.refreshToday()
        manager.setSetting(FESTIVAL, "badge", JsonPrimitive(false))
        harness.waitFor("the ornament to go away") { manager.appearance.value.icons == pinned - ModIcon.HOME_TITLE }
        manager.setSetting(FESTIVAL, "always", JsonPrimitive("auto"))
        harness.waitFor("Halloween") { manager.appearance.value.texts("en")["home_greeting_noon"] == "Happy Halloween" }
        manager.setSetting(FESTIVAL, "halloween", JsonPrimitive(false))
        harness.waitFor("the usual look") { manager.appearance.value.icons.isEmpty() }
    }

    @Test
    fun editedSourceSurvivesAppUpdatesUntilItIsRestored() = runBlocking {
        val first = open().manager
        val original = first.source(SNOW)
        val edited = original.replace("@name 飘雪", "@name 我的雪")
        assertTrue(edited != original)
        assertThrows(ManifestException::class.java) { first.inspect(edited) }
        val preview = first.inspectEdit(SNOW, edited)
        assertFalse(preview.needsConsent)
        first.install(preview, preview.manifest.requestedPermissions)
        assertEquals("我的雪", first.find(SNOW)?.manifest?.name)
        opened.last().waitFor("the index to be saved") { "我的雪" in folder.root.walk().filter { it.extension == "json" }.joinToString { it.readText() } }

        val updated = open(stamp = "2").manager
        assertEquals("我的雪", updated.find(SNOW)?.manifest?.name)
        assertEquals(edited, updated.source(SNOW))
        updated.restore(SNOW)
        assertEquals("飘雪", updated.find(SNOW)?.manifest?.name)
        assertEquals(original, updated.source(SNOW))
        assertThrows(ManifestException::class.java) { updated.inspectEdit(SNOW, edited.replace("@id neri.snow", "@id neri.other")) }
        Unit
    }

    @Test
    fun manifestTextFollowsTheInterfaceLanguage() = runBlocking {
        val harness = open()
        assertEquals("飘雪", harness.manager.find(SNOW)?.manifest?.name)
        harness.language = "en"
        harness.manager.refreshLanguage()
        assertEquals("Snowfall", harness.manager.find(SNOW)?.manifest?.name)
        assertEquals("Festivals", harness.manager.find(FESTIVAL)?.manifest?.name)
    }

    /** 换到一半出错，剩下的下次再换。先换好的那个也还没有重新运行过 */
    @Test
    fun aSyncThatStoppedHalfwayStillRestartsWhatItReplaced() = runBlocking {
        val (first, second) = listOf("neri.first", "neri.second")
        fun script(id: String, title: String) = "/**\n * @neri 1\n * @id $id\n * @name x\n * @permission ui.menu\n */\nneri.menu({ id: 'm', title: '$title', onClick: () => 1 })"
        fun title(harness: ModTestHarness) = harness.manager.find(first)?.contributions?.menu?.singleOrNull()?.title
        fun start(bundle: BundledMods) = ModTestHarness(folder.root, bundle).also(opened::add)

        val before = start(BundledMods("1", listOf(first, second)) { script(it, "old") })
        before.manager.setEnabled(first, true)
        before.waitFor("the old menu on disk") { "old" in folder.root.resolve("index.json").readText() }
        var full = true
        val after = start(BundledMods("2", listOf(first, second)) { id ->
            if (id == second && full) throw IOException("no space left")
            script(id, "new")
        })
        assertEquals("not run yet", "old", title(after))
        full = false
        after.manager.refreshLanguage()
        after.waitFor("the new menu") { title(after) == "new" }
    }

    /** 新的脚本已经记进列表，还没启动应用就关了。旧的菜单还在，但它不是这一版说的 */
    @Test
    fun aBundledModReplacedJustBeforeTheAppClosedIsStartedNextTime() = runBlocking {
        val id = "neri.first"
        val bundle = BundledMods("1", listOf(id)) { "/**\n * @neri 1\n * @id $id\n * @name x\n * @permission ui.menu\n */\nneri.menu({ id: 'm', title: 'new', onClick: () => 1 })" }
        fun title(harness: ModTestHarness) = harness.manager.find(id)?.contributions?.menu?.singleOrNull()?.title
        val before = ModTestHarness(folder.root, bundle).also(opened::add)
        before.manager.setEnabled(id, true)
        val index = folder.root.resolve("index.json")
        before.waitFor("the menu on disk") { """"title":"new"""" in index.readText() && "declaredBy" in index.readText() }
        before.close()
        index.writeText(index.readText().replace(""""title":"new"""", """"title":"old"""").replace(Regex(""""declaredBy":"\w+""""), """"declaredBy":"1""""))
        val after = ModTestHarness(folder.root, bundle).also(opened::add)
        after.waitFor("the menu of this version") { title(after) == "new" }
    }

    @Test
    fun importedLxScriptsObeyTheirHost() = runBlocking {
        val harness = open()
        val manager = harness.manager
        val imported = harness.install(LX_SCRIPT)
        assertEquals(ModKind.Lx, imported.manifest.kind)
        assertTrue(harness.log(imported.id), imported.running && imported.isGranted(ModPermission.Source))
        manager.setLxMode(BundledMods.LX_HOST, LxMode.Always)
        assertEquals("one switch covers every script", LxMode.Always, manager.find(imported.id)?.lxMode)
        manager.setGranted(BundledMods.LX_HOST, ModPermission.Source, false)
        assertFalse(checkNotNull(manager.find(imported.id)).isGranted(ModPermission.Source))
        manager.setEnabled(BundledMods.LX_HOST, false)
        assertFalse(checkNotNull(manager.find(imported.id)).running)
        val refused = assertThrows(IOException::class.java) {
            runBlocking { manager.call(imported.id, "source.url", JsonNull, ModPermission.Network) }
        }
        assertEquals("mod is not running", refused.message)
        val another = harness.install(LX_SCRIPT.replace("Demo", "Other"))
        assertTrue("importing a script turns the host back on", checkNotNull(manager.find(another.id)).running)
    }

    /** 新建模组用的模板和文档里的那一份必须是同一个文件，否则两边会慢慢走样 */
    @Test
    fun newModsStartFromTheDocumentedTemplate() {
        val template = File(System.getProperty("neri.mod.assets"), "template.js").readText()
        assertEquals(File(System.getProperty("neri.mod.examples"), "safe-template.js").readText(), template)
        assertEquals("com.example.safe-template", ModManifestParser.parse(template).id)
    }

    private companion object {
        const val SNOW = "neri.snow"
        const val FESTIVAL = "neri.festival"
        val ICON_SLOTS = setOf("nav.home", "nav.explore", "nav.library", "nav.settings", ModIcon.HOME_TITLE)
        val LX_SCRIPT = """
            /*!
             * @name Demo
             * @description demo
             * @version 1
             * @author someone
             * @homepage https://example.com
             */
            const { EVENT_NAMES, on, send } = globalThis.lx
            on(EVENT_NAMES.request, () => Promise.resolve('https://example.com/a.mp3'))
            send(EVENT_NAMES.inited, { sources: { kw: { name: 'kw', type: 'music', actions: ['musicUrl'], qualitys: ['128k'] } } })
        """.trimIndent()
    }
}
