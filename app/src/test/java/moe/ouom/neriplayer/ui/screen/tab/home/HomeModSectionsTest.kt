package moe.ouom.neriplayer.ui.screen.tab.home

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.platform.testTag
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModSongInfo
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.data.model.settings.home.HomeMajorSectionIds
import moe.ouom.neriplayer.mod.audio.ModAlbum
import moe.ouom.neriplayer.mod.audio.ModExploreSection
import moe.ouom.neriplayer.mod.audio.ModHome
import moe.ouom.neriplayer.mod.audio.ModHomeContent
import moe.ouom.neriplayer.mod.audio.ModItems
import moe.ouom.neriplayer.mod.audio.ModListType
import moe.ouom.neriplayer.mod.manifest.ModCard
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModPageSpec
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.manifest.ModSourceSpec
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalSongMenuMods
import moe.ouom.neriplayer.ui.screen.mod.page.FakeModPages
import moe.ouom.neriplayer.ui.screen.mod.source.ModOpener
import moe.ouom.neriplayer.ui.screen.tab.settings.appearance.HomeModSettings
import moe.ouom.neriplayer.ui.screen.tab.settings.appearance.SettingsPersonalizationHomeCard
import moe.ouom.neriplayer.ui.settings.route.AppHomeCardsSettingsState
import moe.ouom.neriplayer.ui.settings.route.HomeSectionSettingsActions
import moe.ouom.neriplayer.ui.theme.NeriTheme
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w411dp-h1400dp-mdpi")
class HomeModSectionsTest {
    @get:Rule
    val rule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val fake = FakeModPages()
    private val mod = fake.mod(contributions = ModContributions(source = ModSourceSpec("Demo", methods = listOf("home"))), permissions = setOf("source"))
    private val songs = ModExploreSection(
        "Daily", ModItems(listOf(song(1), song(2, "Not here"))), id = "daily", type = ModListType.Songs, more = true
    )
    private val albums = ModExploreSection("New albums", ModItems(albums = listOf(ModAlbum("a.b", "9", "First album"))), id = "new, 1", type = ModListType.Albums)
    private val sections = homeModSections(listOf(mod), given(songs, albums))
    private val opened = mutableListOf<ModPageTarget>()

    private fun given(vararg sections: ModExploreSection) = mapOf("a.b" to ModHomeContent(null, sections.toList()))
    private val opener = ModOpener(null) { _, target -> opened += target }
    private val played = mutableListOf<List<Long>>()

    @Before
    fun setUp() {
        if (!AppContainer.isInitialized()) AppContainer.initialize(context)
    }

    private fun song(id: Long, disabled: String? = null) =
        SongItem(id, "Song $id", "Artist", "", 0L, 0L, null, modInfo = disabled?.let { ModSongInfo(disabled = it) })

    private fun env(mods: HomeMods) = HomeMajorSectionEnv(
        ui = HomeUiState(), showContinue = false, showTrending = false, showRadar = false, showRecommended = false, showBiliMusic = false,
        showOnlineFeeds = true, onSongClick = { list, _ -> played += list.map { it.id } }, continueListState = LazyListState(),
        radarPlaylistListState = LazyListState(), loadingText = "", registerKey = { it }, mods = mods
    )

    private fun show(mods: HomeMods, saved: List<String> = HomeMajorSectionIds.DEFAULT_ORDER) = rule.setContent {
        NeriTheme(followSystemDark = false, forceDark = false, dynamicColor = false, seedColorHex = "#6750A4", uiStyle = UiStyle.Clean, animateColors = false) {
            LazyVerticalGrid(GridCells.Fixed(2)) { mods.order(saved).forEach { mods.add(this, it, env(mods)) } }
        }
    }

    @Test
    fun sectionsOfAModLookLikeTheOthersAndOpenTheirOwnPages() {
        show(HomeMods(sections, opener, active = true))
        rule.onNodeWithText("Song 1").performClick()
        assertEquals("the song that cannot play stays out of the queue", listOf(listOf(1L)), played)
        rule.onNodeWithText("First album").performClick()
        rule.onNodeWithText("Daily").performClick()
        assertEquals("9", opened[0].album?.get("id")?.toString()?.trim('"'))
        assertEquals("daily", opened[1].section?.get("id")?.toString()?.trim('"'))
    }

    @Test
    fun theSavedOrderDecidesAndMissingSectionsDoNotLeaveAHole() {
        val (daily, new) = sections.map { it.key }
        show(HomeMods(sections, opener), saved = listOf(new, "mod:a.b:gone", "radar", daily, "continue"))
        val top = { text: String -> rule.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top }
        assertTrue(top("New albums") < top("Daily"))
        assertFalse(HomeMods().add(mock(androidx.compose.foundation.lazy.grid.LazyGridScope::class.java), "radar", env(HomeMods())))
        assertEquals(listOf("continue"), HomeMods().order(listOf("radar", daily, "continue")) { it == "continue" })
    }

    @Test
    fun onlyRunningModsThatOfferHomeAreShown() {
        assertEquals(listOf("mod:a.b:daily", "mod:a.b:new%2C+1"), sections.map { it.key })
        assertTrue(homeModSections(listOf(mod.copy(enabled = false)), given(songs)).isEmpty())
        assertEquals("a section without a title is called like its mod", "Demo", homeModSections(listOf(mod), given(songs.copy(title = ""))).single().title)
    }

    /** 自带的部分全关了时没有首页标签，刚装的音源没有存着的内容，也要有人去问它 */
    @Test
    fun aSourceNobodyAskedYetBringsHomeBack() {
        val home = mock(ModHome::class.java)
        val answers = MutableStateFlow(emptyMap<String, ModHomeContent>())
        `when`(home.sections).thenReturn(answers)
        `when`(fake.manager.home).thenReturn(home)
        runBlocking { doAnswer { answers.value = given(songs) }.`when`(home).refresh(force = false) }
        fake.installed.value = emptyList()
        var offline by mutableStateOf(true)
        var held: Boolean? = null
        rule.setContent { CompositionLocalProvider(LocalSongMenuMods provides fake.mods) { held = rememberHomeHeldByMods(offline) } }
        rule.waitUntil(5_000) { rule.waitForIdle(); held == false }
        fake.installed.value = listOf(mod)
        rule.waitForIdle()
        runBlocking { verify(home, never()).refresh(force = false) }
        assertEquals("nothing is known while offline", false, held)
        offline = false
        rule.waitUntil(5_000) { rule.waitForIdle(); held == true }
        fake.installed.value = listOf(mod.copy(enabled = false))
        rule.waitUntil(5_000) { rule.waitForIdle(); held == false }
    }

    /** 只放了一张卡片也算首页有东西，标签没有了就再也看不到它 */
    @Test
    fun aCardAloneKeepsHome() {
        val home = mock(ModHome::class.java)
        `when`(home.sections).thenReturn(MutableStateFlow(emptyMap()))
        `when`(fake.manager.home).thenReturn(home)
        val page = ModContributions(pages = listOf(ModPageSpec("report", "Report")), cards = listOf(ModCard("c", "home", ModPageTarget("report"))))
        fake.installed.value = listOf(fake.mod(contributions = page, permissions = setOf("ui.page", "ui.bar")))
        var held: Boolean? = null
        rule.setContent { CompositionLocalProvider(LocalSongMenuMods provides fake.mods) { held = rememberHomeHeldByMods(offline = true) } }
        rule.waitUntil(5_000) { rule.waitForIdle(); held == true }
        fake.installed.value = listOf(fake.mod(contributions = page, permissions = setOf("ui.page")))
        rule.waitUntil(5_000) { rule.waitForIdle(); held == false }
    }

    @Test
    fun settingsListTheSectionsWithTheirModAndCanHideThem() {
        val actions = mock(HomeSectionSettingsActions::class.java)
        val (daily, new) = sections.map { it.key }
        rule.setContent {
            NeriTheme(followSystemDark = false, forceDark = false, dynamicColor = false, seedColorHex = "#6750A4", uiStyle = UiStyle.Clean, animateColors = false) {
                SettingsPersonalizationHomeCard(
                    internationalEnabled = false, homeStartAvailable = true, state = AppHomeCardsSettingsState(true, true, true, true, true),
                    actions = actions, mods = HomeModSettings(sections, hidden = setOf(new), installed = setOf("a.b"))
                )
            }
        }
        rule.onAllNodesWithText("Demo", useUnmergedTree = true).assertCountEquals(2)
        val top = { text: String -> rule.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top }
        assertTrue(top(context.getString(CoreCommonR.string.player_continue)) < top("Daily"))
        assertTrue(top("Daily") < top(context.getString(CoreCommonR.string.settings_home_card_netease_radar)))
        rule.onNode(isToggleable() and hasContentDescription("New albums")).assertIsOff()
        rule.onNode(isToggleable() and hasContentDescription("Daily")).performClick()
        verify(actions).setMajorVisible(daily, false)
    }

    @Test
    fun pullingDownRefreshesUntilTheModsHaveAnswered() {
        var refreshing by mutableStateOf(false)
        var asked = 0
        rule.setContent {
            HomeRefreshBox(
                HomeMods(sections, opener, active = true, refreshing = refreshing), { asked++; refreshing = true }, { true }, Modifier.testTag("pull").fillMaxSize()
            ) { LazyVerticalGrid(GridCells.Fixed(1), Modifier.fillMaxSize()) { item { Box(Modifier.fillMaxSize()) } } }
        }
        rule.mainClock.autoAdvance = false
        rule.onNodeWithTag("pull").performTouchInput { swipeDown() }
        rule.mainClock.advanceTimeBy(1_000)
        assertEquals(1, asked)
        refreshing = false
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        rule.onNodeWithTag("pull").assertIsDisplayed()
    }
}
