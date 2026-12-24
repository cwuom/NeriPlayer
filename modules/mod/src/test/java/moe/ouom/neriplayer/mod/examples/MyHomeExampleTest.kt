package moe.ouom.neriplayer.mod.examples

import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.page.ChartBlock
import moe.ouom.neriplayer.mod.page.ChipsBlock
import moe.ouom.neriplayer.mod.page.CoversBlock
import moe.ouom.neriplayer.mod.page.HeroBlock
import moe.ouom.neriplayer.mod.page.ModBlock
import moe.ouom.neriplayer.mod.page.ModHomes
import moe.ouom.neriplayer.mod.page.ModPageView
import moe.ouom.neriplayer.mod.page.SongsBlock
import moe.ouom.neriplayer.mod.page.TextBlock
import moe.ouom.neriplayer.mod.page.ViewBlock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** my-home.js 原样跑一遍，收听记录和歌单是编出来的 */
class MyHomeExampleTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var harness: ModTestHarness

    @Before
    fun setUp() {
        HostEngine.require()
        harness = ModTestHarness(folder.root)
        // 自带平台的封面不用申请联网就能显示
        harness.services.playlists.values.forEach { songs -> songs[0] = songs[0].copy(coverUrl = COVER) }
        runBlocking { harness.install(File(System.getProperty("neri.mod.docs"), "examples/my-home.js").readText()) }
    }

    @After
    fun tearDown() {
        if (::harness.isInitialized) harness.close()
    }

    private suspend fun home(): ModPageView {
        val target = checkNotNull(harness.manager.find(ID)?.contributions?.home?.page)
        return harness.manager.pages.openHome(ID, target).also { it.load() }
    }

    private val ModPageView.blocks: List<ModBlock> get() = state.value.blocks
    private inline fun <reified T : ModBlock> ModPageView.all(): List<T> = blocks.filterIsInstance<T>()
    private val errors get() = harness.manager.logs.of(ID).filter { it.level == 'e' }.map { it.message }

    @Test
    fun itTakesOverHomeAndGivesItBackWithThePermission() = runBlocking {
        assertEquals("", harness.log(ID))
        assertEquals(ID, ModHomes.owner(harness.manager.mods.value)?.id)
        harness.manager.setGranted(ID, ModPermission.Home, false)
        assertNull("the usual Home is back", ModHomes.owner(harness.manager.mods.value))
    }

    @Test
    fun theFirstPictureHasEveryPartAndTheCoversFollow() = runBlocking {
        harness.manager.setSetting(ID, "name", JsonPrimitive(" 小明 "))
        val view = home()
        assertNull(harness.log(ID), view.state.value.error)
        assertEquals(listOf("hero", "chips", "songs", "heading", "view", "chart", "heading", "covers"), view.blocks.map(ModBlock::type))
        val hero = view.all<HeroBlock>().single()
        assertTrue(hero.title, hero.title.startsWith("小明，"))
        assertEquals("上次听到《听过 0》", hero.detail)
        assertTrue("a cover from a host nobody allowed is left out, the icon is there instead", hero.cover == null && hero.icon != null)
        assertTrue("four songs on each page", view.all<SongsBlock>().single().paged)
        val tiles = view.all<ViewBlock>().single().inside.map { (it as ViewBlock).inside.filterIsInstance<TextBlock>().first().text }
        assertEquals("time and the artist heard most", listOf("50 分钟", "歌手"), tiles)
        val chart = view.all<ChartBlock>().single()
        assertEquals("days without music count as well", 7 to 7, chart.labels.size to chart.series.single().values.size)

        harness.waitFor("the covers") { view.all<CoversBlock>().single().items.first().cover != null }
        view.close()
        val again = home()
        assertTrue("remembered for the next time", again.all<CoversBlock>().single().items.first().cover != null)
        assertEquals(emptyList<String>(), errors)
        again.close()
    }

    @Test
    fun chipsAlwaysKeepOneListAndButtonsPlay() = runBlocking {
        val view = home()
        suspend fun pick(value: JsonPrimitive) = view.settle(checkNotNull(view.edit("lists", value)))
        fun picked() = view.all<ChipsBlock>().single().picked?.single()?.content
        assertEquals("recent", picked())
        pick(JsonPrimitive("forgotten"))
        harness.waitFor("the other list") { picked() == "forgotten" }
        assertEquals("songs last heard long ago", 5, view.all<SongsBlock>().single().items.size)
        pick(JsonNull)
        assertEquals("a second tap does not leave the page without a list", "forgotten", picked())

        view.press(checkNotNull(view.all<HeroBlock>().single().buttons.first().action?.run))
        assertTrue(harness.services.calls.toString(), harness.services.calls.any { it.startsWith("playSongs:听过 0") })
        assertEquals(emptyList<String>(), errors)
        view.close()
    }

    @Test
    fun aPartThatFailsLeavesTheRestAlone() = runBlocking {
        harness.manager.setGranted(ID, ModPermission.LibraryRead, false)
        val view = home()
        assertNull(view.state.value.error)
        assertEquals(listOf("hero", "chips", "songs", "heading", "view", "chart"), view.blocks.map(ModBlock::type))
        assertTrue("the reason is in the log", "首页少了一块" in harness.log(ID))
        view.close()
        harness.manager.setGranted(ID, ModPermission.LibraryRead, true)
        harness.manager.setSetting(ID, "playlists", JsonPrimitive(false))
        assertTrue("turned off by the user", home().all<CoversBlock>().isEmpty())
    }

    @Test
    fun aPlaylistOpensOnAPageOfItsOwn() = runBlocking {
        val target = checkNotNull(home().all<CoversBlock>().single().items.first().action?.open)
        assertEquals("playlist", target.page)
        val page = harness.manager.pages.open(ID, target).also { it.load() }
        assertEquals(listOf("hero", "songs"), page.blocks.map(ModBlock::type))
        assertEquals(target.params["title"], JsonPrimitive(page.all<HeroBlock>().single().title))
        page.close()
        val bare = harness.manager.pages.open(ID, ModPageTarget("playlist", buildJsonObject { put("from", "details") })).also { it.load() }
        assertEquals("opened without a playlist", listOf("empty"), bare.blocks.map(ModBlock::type))
        bare.close()
    }

    private companion object {
        const val ID = "com.example.my-home"
        const val COVER = "https://p1.music.126.net/1.jpg"
    }
}
