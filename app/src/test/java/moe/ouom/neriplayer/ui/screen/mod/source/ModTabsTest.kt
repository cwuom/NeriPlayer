package moe.ouom.neriplayer.ui.screen.mod.source

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModListKind
import moe.ouom.neriplayer.mod.manifest.ModSourceSpec
import moe.ouom.neriplayer.mod.manifest.ModSourceTag
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalSongMenuMods
import moe.ouom.neriplayer.ui.screen.mod.page.FakeModPages
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryMainTabs
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab
import moe.ouom.neriplayer.ui.screen.tab.library.rememberLibraryTabOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w900dp-h900dp-mdpi")
class ModTabsTest {
    @get:Rule
    val rule = createComposeRule()

    private val defaults = listOf("local", "favorite", MOD_TAB_ANCHOR)

    @Before
    fun setUp() {
        if (!AppContainer.isInitialized()) AppContainer.initialize(ApplicationProvider.getApplicationContext())
    }

    @Test
    fun everySourceHasItsOwnTabAndScriptsShareOne() {
        val tabs = modTabs(
            listOf(entry("a.b", "A"), entry("neri.lx/tx", "QQ", "LX"), entry("c.d/library/x", "Page"), entry("neri.lx/wy", "NetEase", "LX"))
        )
        assertEquals(listOf("a.b" to "A", "neri.lx" to "LX", "c.d/library/x" to "Page"), tabs.map { it.id to it.name })
        assertEquals(listOf("QQ", "NetEase"), tabs[1].sources.map { it.name })
        assertEquals("the order is stored between commas", "a%2Cb", modTabs(listOf(entry("a,b", "A"))).single().id)
    }

    private fun entry(id: String, name: String, family: String = name) = ModSourceEntry(id, name, setOf("search"), family = family)

    @Test
    fun tabsThatWereNeverMovedStandWhereTheSharedTabWas() {
        assertEquals(listOf("local", "favorite", "mod:a", "mod:b", "mods"), tabOrder(emptyList(), defaults, listOf("mod:a", "mod:b")))
        assertEquals(listOf("mod:a", "mod:b", "mods", "favorite", "local"), tabOrder(listOf("mods", "favorite"), defaults, listOf("mod:a", "mod:b")))
        assertEquals(listOf("mod:b", "mod:a", "mods", "local", "favorite"), tabOrder(listOf("mod:b", "mods"), defaults, listOf("mod:a", "mod:b")))
    }

    @Test
    fun aHiddenTabKeepsItsPlaceWhileOthersMove() {
        val saved = listOf("mod:off", "local", "mod:on", "favorite", "mod:gone", "mods")
        val order = tabOrderAfterReorder(saved, defaults, listOf("mod:on", "favorite", "local"), installed = setOf("off", "on"))
        assertEquals(listOf("mod:off", "mod:on", "favorite", "local", "mods"), order)
        assertEquals("pages belong to their mod", listOf("mod:off/library/x", "local", "favorite", "mods"),
            tabOrderAfterReorder(listOf("mod:off/library/x"), defaults, listOf("local", "favorite"), setOf("off")))
    }

    @Test
    fun everyTabRemembersItsPlaceKindAndTag() {
        val source = ModSourceEntry(
            "a.b", "A", emptySet(), kinds = listOf(ModListKind("songs", type = "songs"), ModListKind("albums", type = "albums")),
            tags = listOf(ModSourceTag("pop", "Pop"))
        )
        val states = ModTabStates()
        states.of("a.b").run { kind = "albums"; tag = "pop" }
        states.of("c.d").run { kind = "gone"; tag = "gone" }
        val restored = ModTabStates.Saver.restore(with(ModTabStates.Saver) { SaverScope { true }.save(states) }!!)!!
        assertEquals("albums", restored.of("a.b").kindOf(source)?.id)
        assertEquals("pop", restored.of("a.b").tagOf(source))
        assertEquals("a kind the mod no longer has falls back to the first", "songs", restored.of("c.d").kindOf(source)?.id)
        assertNull(restored.of("c.d").tagOf(source))
        assertNull(restored.of("e.f").kind)
    }

    @Test
    fun aSourceWithOnlySavedAlbumsOrArtistsHasATabToo() {
        val fake = FakeModPages()
        fun source(id: String, vararg methods: String) = fake.mod(
            contributions = ModContributions(source = ModSourceSpec(id, methods = methods.toList())), permissions = setOf("source")
        ).let { it.copy(manifest = it.manifest.copy(id = id)) }
        fake.installed.value = listOf(source("a.b", "savedAlbums"), source("c.d", "search", "savedArtists"), source("e.f", "search"))
        var tabs: List<ModTab>? = null
        rule.setContent { CompositionLocalProvider(LocalSongMenuMods provides fake.mods) { tabs = rememberModTabs(*ModLibraryMethods) } }
        rule.waitUntil(5_000) { tabs != null }
        assertEquals("searching is not a reason to be in Library", setOf("a.b", "c.d"), tabs!!.map { it.id }.toSet())
    }

    /** 从歌单返回时媒体库重新搭一遍，标签不能先少一个再补上 */
    @Test
    fun theTabsOfModsAreThereAtOnceWhenLibraryIsBuiltAgain() {
        val fake = FakeModPages()
        fake.installed.value = listOf(
            fake.mod(contributions = ModContributions(source = ModSourceSpec("A", methods = listOf("playlists"))), permissions = setOf("source"))
        )
        var open by mutableStateOf(true)
        val seen = mutableListOf<List<LibraryTab>>()
        rule.setContent {
            CompositionLocalProvider(LocalSongMenuMods provides fake.mods) { if (open) seen += rememberLibraryTabOrder(isInternational = false).tabs }
        }
        rule.waitUntil(5_000) { seen.lastOrNull()?.contains(LibraryTab.Mod("a.b")) == true }
        rule.runOnIdle { open = false }
        rule.runOnIdle {
            seen.clear()
            open = true
        }
        rule.waitForIdle()
        assertTrue(seen.isNotEmpty())
        assertEquals("every frame has it", emptyList<List<LibraryTab>>(), seen.filterNot { LibraryTab.Mod("a.b") in it })
    }

    @Test
    fun theTabOfAModThatIsStartingIsWaitedForButNotForever() {
        val fake = FakeModPages()
        val up = ModContributions(source = ModSourceSpec("A", methods = listOf("playlists")))
        fake.installed.value = listOf(fake.mod(contributions = up, permissions = setOf("source")))
        var returning: (String) -> Boolean = { false }
        rule.setContent { CompositionLocalProvider(LocalSongMenuMods provides fake.mods) { returning = rememberReturningModTabs() } }
        rule.waitForIdle()
        assertFalse("it is running and has said what it has", returning("a.b"))

        rule.runOnIdle { fake.installed.value = listOf(fake.mod("2", ModContributions(), setOf("source"))) }
        rule.waitForIdle()
        assertTrue(returning("a.b"))
        assertTrue("its pages come back together with it", returning("a.b/library/x"))
        assertFalse("a mod that is not installed", returning("c.d"))

        rule.mainClock.advanceTimeBy(6_000)
        rule.waitForIdle()
        assertFalse("it does not start", returning("a.b"))
        rule.runOnIdle { fake.installed.value = listOf(fake.mod("3", ModContributions(), setOf("source")).copy(enabled = false)) }
        rule.waitForIdle()
        assertFalse("switched off", returning("a.b"))
    }

    /** 旧版本里所有模组共用一个标签，更新以后它原地变成每个模组一个 */
    @Test
    fun anOrderSavedByAnEarlierVersionShowsOneTabPerModInItsPlace() {
        val fake = FakeModPages()
        fun source(name: String) = ModContributions(source = ModSourceSpec(name, methods = listOf("playlists")))
        val first = fake.mod(contributions = source("First"), permissions = setOf("source"))
        val second = first.copy(manifest = first.manifest.copy(id = "c.d", name = "Second"), contributions = source("Second"))
        fake.installed.value = listOf(first, second)
        runBlocking {
            AppContainer.settingsRepo.setLibraryTabOrder(listOf("local", "mods", "favorite", "netease", "youtube_music", "bilibili", "my_music"))
        }
        var shown = emptyList<LibraryTab>()
        rule.setContent {
            CompositionLocalProvider(LocalSongMenuMods provides fake.mods) {
                MaterialTheme {
                    val order = rememberLibraryTabOrder(isInternational = false)
                    shown = order.tabs
                    LibraryMainTabs(order.tabs, 0, {})
                }
            }
        }
        rule.waitUntil(5_000) { shown.firstOrNull() == LibraryTab.LOCAL && shown.any { it is LibraryTab.Mod } }
        assertEquals(listOf(LibraryTab.LOCAL, LibraryTab.Mod("a.b"), LibraryTab.Mod("c.d"), LibraryTab.FAVORITE), shown.take(4))
        rule.onNodeWithText("First").assertIsDisplayed()
        rule.onNodeWithText("Second").assertIsDisplayed()

        fake.installed.value = listOf(first.copy(enabled = false), second)
        rule.waitForIdle()
        rule.onAllNodesWithText("First").assertCountEquals(0)
        assertEquals(listOf(LibraryTab.LOCAL, LibraryTab.Mod("c.d"), LibraryTab.FAVORITE), shown.take(3))
    }
}
