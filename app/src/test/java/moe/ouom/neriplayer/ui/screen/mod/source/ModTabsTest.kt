package moe.ouom.neriplayer.ui.screen.mod.source

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.mod.audio.ModCatalog
import moe.ouom.neriplayer.core.mod.source.ModSourceActions
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.mod.hook.ModLists
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModListKind
import moe.ouom.neriplayer.mod.manifest.ModLoginSpec
import moe.ouom.neriplayer.mod.manifest.ModPageSpec
import moe.ouom.neriplayer.mod.manifest.ModPageTab
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.manifest.ModSourceSpec
import moe.ouom.neriplayer.mod.manifest.ModSourceTag
import moe.ouom.neriplayer.mod.page.ModPageState
import moe.ouom.neriplayer.mod.page.TextBlock
import moe.ouom.neriplayer.mod.source.ModCollections
import moe.ouom.neriplayer.mod.source.ModRadio
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.testing.startTestContainer
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalSongMenuMods
import moe.ouom.neriplayer.ui.screen.mod.page.FakeModPages
import moe.ouom.neriplayer.ui.screen.podcast.lastPodcastSetting
import moe.ouom.neriplayer.ui.screen.tab.explore.ExploreSourceOrder
import moe.ouom.neriplayer.ui.screen.tab.explore.ModPlaylistRow
import moe.ouom.neriplayer.ui.screen.tab.explore.LocalShelfRows
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryMainTabs
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTabOrder
import moe.ouom.neriplayer.ui.screen.tab.explore.rememberExploreSourceOrder
import moe.ouom.neriplayer.ui.screen.tab.library.rememberLibraryTabOrder
import moe.ouom.neriplayer.ui.viewmodel.mod.ModBrowseViewModel
import moe.ouom.neriplayer.ui.viewmodel.tab.SearchSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w900dp-h900dp-mdpi")
class ModTabsTest {
    @get:Rule
    val rule = createComposeRule()

    private val defaults = listOf("local", "favorite", MOD_TAB_ANCHOR)

    @Before
    fun setUp() {
        startTestContainer(ApplicationProvider.getApplicationContext())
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

    @Test
    fun whatAScriptNamedTwiceIsShownOnce() {
        val fake = FakeModPages()
        val source = ModSourceSpec("A", kinds = List(2) { ModListKind("songs") }, tags = listOf("pop", "pop", "rock").map { ModSourceTag(it, it) })
        val shown = modSources(listOf(fake.mod(contributions = ModContributions(source = source), permissions = setOf("source"))), LxSourceNames("LX", emptyMap())).single()
        assertEquals(listOf("songs") to listOf("pop", "rock"), shown.kinds.map { it.id } to shown.tags.map { it.id })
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
    fun aSourceWithOnlySavedAlbumsArtistsOrARadioHasATabToo() {
        val fake = FakeModPages()
        fun source(id: String, vararg methods: String) = fake.mod(
            contributions = ModContributions(source = ModSourceSpec(id, methods = methods.toList())), permissions = setOf("source")
        ).let { it.copy(manifest = it.manifest.copy(id = id)) }
        fake.installed.value = listOf(source("a.b", "savedAlbums"), source("c.d", "search", "savedArtists"), source("e.f", "search"), source("g.h", "radio"))
        var tabs: List<ModTab>? = null
        rule.setContent { CompositionLocalProvider(LocalSongMenuMods provides fake.mods) { tabs = rememberModTabs(*ModLibraryMethods) } }
        rule.waitUntil(5_000) { tabs != null }
        assertEquals("searching is not a reason to be in Library", setOf("a.b", "c.d", "g.h"), tabs!!.map { it.id }.toSet())
    }

    /** 从歌单返回时媒体库重新搭一遍，标签不能先少一个再补上，也不能先换个位置 */
    @Test
    fun theTabsOfModsAreThereAtOnceWhenLibraryIsBuiltAgain() {
        val fake = FakeModPages()
        val source = ModContributions(source = ModSourceSpec("A", methods = listOf("playlists")))
        fake.installed.value = listOf(fake.mod(contributions = source, permissions = setOf("source")))
        runBlocking { AppContainer.settingsRepo.setLibraryTabOrder(listOf("mod:a.b", "local", "favorite")) }
        var open by mutableStateOf(true)
        val seen = mutableListOf<LibraryTabOrder>()
        rule.setContent {
            CompositionLocalProvider(LocalSongMenuMods provides fake.mods) { if (open) seen += rememberLibraryTabOrder(international = false) }
        }
        rule.waitUntil(5_000) { seen.lastOrNull()?.run { loaded && tabs.first() == LibraryTab.Mod("a.b") } == true }
        rule.runOnIdle { open = false }
        rule.runOnIdle {
            seen.clear()
            open = true
        }
        rule.waitForIdle()
        assertEquals("every frame starts with it", listOf(LibraryTab.Mod("a.b")), seen.map { it.tabs.first() }.distinct())
    }

    /** 冷启动时播客开关晚一点才读出来，这时不能当成关着：开着的播客标签会被换成别的 */
    @Test
    fun podcastsAreNotTakenForTurnedOffBeforeTheirSwitchIsKnown() {
        val fake = FakeModPages()
        runBlocking { AppContainer.settingsRepo.setNeteasePodcastEnabled(true) }
        var open by mutableStateOf(true)
        val library = mutableListOf<LibraryTabOrder>()
        val explore = mutableListOf<ExploreSourceOrder>()
        rule.setContent {
            CompositionLocalProvider(LocalSongMenuMods provides fake.mods) {
                if (open) {
                    library += rememberLibraryTabOrder(international = false)
                    explore += rememberExploreSourceOrder(isInternational = false)
                }
            }
        }
        fun bothKnown() = library.lastOrNull()?.loaded == true && explore.lastOrNull()?.loaded == true
        rule.waitUntil(5_000) { bothKnown() }
        rule.runOnIdle { open = false }
        rule.runOnIdle {
            library.clear()
            explore.clear()
            lastPodcastSetting = null
            open = true
        }
        rule.waitForIdle()
        rule.waitUntil(5_000) { bothKnown() }
        assertFalse("only the switch was not known yet", library.first().loaded || explore.first().loaded)
        assertTrue(explore.filter { it.loaded }.all { SearchSource.NETEASE_PODCAST in it.sources })
    }

    /** 更新期间标签留在原处，里面还是旧版本取到的内容，所以要自己重新取一次 */
    @Test
    fun anUpdatedModLoadsItsListsAgain() {
        val fake = FakeModPages()
        val source = ModContributions(source = ModSourceSpec("A", methods = listOf("playlists")))
        fun version(sha256: String) = fake.mod(sha256, source, setOf("source"))
        val actions = mock(ModSourceActions::class.java)
        `when`(actions.radio).thenReturn(mock(ModRadio::class.java))
        `when`(fake.mods.sources).thenReturn(actions)
        fake.installed.value = listOf(version("1"))
        val asked = AtomicInteger()
        val catalog = mock(ModCatalog::class.java) { call -> if (call.method.name == "playlists") emptyList<ModPlaylist>().also { asked.incrementAndGet() } else null }
        val vm = ModBrowseViewModel(catalog, mock(ModLists::class.java), emptyFlow(), mock(ModCollections::class.java))
        rule.setContent {
            CompositionLocalProvider(LocalSongMenuMods provides fake.mods) {
                MaterialTheme { ModLibraryTab("a.b", rememberLazyListState(), offlineMode = false, canPull = false, vm = vm) }
            }
        }
        rule.waitUntil(5_000) { asked.get() == 1 }
        fake.installed.value = listOf(version("1").copy(settingsRevision = 1))
        rule.waitForIdle()
        assertEquals("the same version keeps what it loaded", 1, asked.get())
        fake.installed.value = listOf(version("2"))
        rule.waitUntil(5_000) { asked.get() == 2 }
    }

    /** 模组自己画这一页，没登录时应用照样提醒。换了账号，页面也要重新载入 */
    @Test
    fun aPageOfTheModKeepsTheReminderToSignIn() {
        val fake = FakeModPages()
        val page = ModPageTarget("report")
        val contributions = ModContributions(
            source = ModSourceSpec("Demo", methods = listOf("search"), login = ModLoginSpec()), pages = listOf(ModPageSpec("report", "Mine")),
            tabs = listOf(ModPageTab("report", "library", page, source = true))
        )
        val mod = fake.mod(contributions = contributions, permissions = setOf("source", "account", "ui.page", "ui.bar"))
        fake.installed.value = listOf(mod)
        fake.state.value = ModPageState("Mine", listOf(TextBlock("words", "drawn by the mod")), ready = true)
        rule.setContent {
            CompositionLocalProvider(LocalSongMenuMods provides fake.mods) {
                MaterialTheme { ModLibraryTab("a.b", rememberLazyListState(), offlineMode = false, canPull = true) }
            }
        }
        rule.waitUntil(5_000) { rule.onAllNodesWithText("drawn by the mod").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Sign in").assertIsDisplayed()
        rule.onNodeWithText("drawn by the mod").performTouchInput { swipeDown(startY = 0f, endY = 700f) }
        rule.waitUntil(5_000) { mockingDetails(fake.view).invocations.any { it.method.name == "load" } }
        val before = renewals(fake)
        fake.installed.value = listOf(mod.copy(accountName = "me"))
        rule.waitUntil(5_000) { renewals(fake) == before + 1 }
        rule.onNodeWithText("Sign in").assertDoesNotExist()
    }

    private fun renewals(fake: FakeModPages) = mockingDetails(fake.view).invocations.count { it.method.name == "renew" }

    /** 媒体库里模组的歌单和内置的歌单对齐：封面离屏幕 32，一行 84。要用真的字体来量，不然两行字比封面还高 */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun rowsInLibraryLineUpWithTheLocalPlaylists() {
        var shelf by mutableStateOf(true)
        rule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalShelfRows provides shelf) {
                    Column {
                        for (id in 1..2) ModPlaylistRow(ModPlaylist("a.b", "$id", "List $id", songCount = 1), false) {}
                    }
                }
            }
        }
        fun edges() = listOf("List 1", "List 2").map { rule.onNodeWithText(it, useUnmergedTree = true).getUnclippedBoundsInRoot() }
        val (first, second) = edges()
        assertEquals("the title stands behind a cover of 56 and a gap of 16", 104.dp, first.left)
        assertEquals(84.dp, second.top - first.top)
        shelf = false
        rule.waitForIdle()
        assertEquals("search results stay as they were", 86.dp, edges().first().left)
    }

    @Test
    fun nothingCountsAsReadBeforeTheModsAndTheRegionAreKnown() {
        val fake = FakeModPages()
        val known = MutableStateFlow<List<InstalledMod>?>(null)
        `when`(fake.manager.steadyMods).thenReturn(known)
        var region by mutableStateOf<Boolean?>(false)
        lateinit var order: LibraryTabOrder
        rule.setContent { CompositionLocalProvider(LocalSongMenuMods provides fake.mods) { order = rememberLibraryTabOrder(region) } }
        rule.waitForIdle()
        assertFalse(order.loaded)

        known.value = emptyList()
        rule.waitUntil(5_000) { order.loaded }
        region = null
        rule.waitForIdle()
        assertFalse(order.loaded)
        assertTrue("built-in tabs are shown anyway", LibraryTab.LOCAL in order.tabs)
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
                    val order = rememberLibraryTabOrder(international = false)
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
