package moe.ouom.neriplayer.ui.screen.mod.source

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import kotlinx.coroutines.flow.MutableSharedFlow
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.crash.ExceptionHandler
import moe.ouom.neriplayer.core.download.host.media.AndroidLocalMediaCovers
import moe.ouom.neriplayer.core.download.host.media.AndroidLocalMediaDownloads
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.core.mod.source.ModSourceActions
import moe.ouom.neriplayer.data.local.media.source.CrashLogCleanup
import moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.mod.audio.ModAlbum
import moe.ouom.neriplayer.mod.audio.ModArtist
import moe.ouom.neriplayer.mod.audio.ModArtistPage
import moe.ouom.neriplayer.mod.audio.ModCatalog
import moe.ouom.neriplayer.mod.audio.ModItems
import moe.ouom.neriplayer.mod.audio.ModPage
import moe.ouom.neriplayer.mod.hook.ModLists
import moe.ouom.neriplayer.mod.manifest.ModListKind
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.source.ModCollections
import moe.ouom.neriplayer.ui.navigation.miniplayer.LocalMiniPlayerScrollReveal
import moe.ouom.neriplayer.ui.screen.tab.explore.ExploreSongRowActions
import moe.ouom.neriplayer.ui.theme.NeriTheme
import moe.ouom.neriplayer.ui.screen.mod.page.FakeModPages
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.mockito.stubbing.Answer
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w411dp-h1200dp-mdpi")
class ModArtistScreenTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val artist = ModArtist("a.b", "7", "Neri")
    private var page = ModArtistPage(
        artist.copy(detail = "Singer"), description = "A short biography", facts = listOf("1.2M fans", "30 albums"),
        tabs = listOf(ModListKind("hot", "Hot songs", "songs"), ModListKind("records", "Records", "albums"))
    )
    private var offline = false
    private var reveals = 0
    private val asked = mutableListOf<String>()
    private val opened = mutableListOf<ModPageTarget>()
    private val played = mutableListOf<Pair<List<String>, Boolean>>()
    private val catalog = mock(ModCatalog::class.java, Answer { call ->
        if (offline) throw IOException("offline")
        when (call.method.name) {
            "artist" -> page
            "artistItems" -> {
                val (_, tab, number) = call.arguments
                asked += "${(tab as ModListKind).id} $number"
                if (tab.id == "hot") ModPage(ModItems(listOf(song(number as Int))), hasMore = number == 1)
                else ModPage(ModItems(albums = listOf(ModAlbum("a.b", "9", "First record"))), hasMore = false)
            }
            else -> RETURNS_DEFAULTS.answer(call)
        }
    })
    private val sources = mock(ModSourceActions::class.java).also { `when`(it.collections).thenReturn(mock(ModCollections::class.java)) }
    private val mods = mock(AppMods::class.java, Answer { call ->
        if (call.method.name == "openPage") opened += call.arguments[1] as ModPageTarget
        RETURNS_DEFAULTS.answer(call)
    }).also {
        `when`(it.catalog).thenReturn(catalog)
        `when`(it.lists).thenReturn(mock(ModLists::class.java))
        `when`(it.sources).thenReturn(sources)
    }
    private val installed = FakeModPages()

    @Before
    fun setUp() = LocalMediaHostAccess.bind(AndroidLocalMediaDownloads, AndroidLocalMediaCovers, CrashLogCleanup(ExceptionHandler::clearCrashLogs))

    private fun song(id: Int) = SongItem(id.toLong(), "Song $id", "Neri", "", 0L, 0L, null, audioId = "$id")

    private fun show(style: UiStyle = UiStyle.Clean) {
        `when`(mods.editedPlaylists).thenReturn(MutableSharedFlow())
        installed.installed.value = listOf(installed.mod("1"))
        `when`(mods.manager).thenReturn(installed.manager)
        val none = ExploreSongRowActions({}, {}, {}, {}, {}, {}, {})
        val actions = ModArtistActions(
            onBack = {}, rows = { ModSongRows({ false }, favoriteEnabled = true, offlineMode = false) { _, _, _ -> none } },
            play = { songs, shuffled -> played += songs.map { it.name } to shuffled }, follow = { Text("slot for ${it.artist.name}") },
            bar = { Text("bar for ${it.name}") }
        )
        rule.setContent {
            NeriTheme(followSystemDark = false, forceDark = false, dynamicColor = false, seedColorHex = "#6750A4", uiStyle = style, animateColors = false) {
                CompositionLocalProvider(LocalMiniPlayerScrollReveal provides { reveals++ }) { ModArtistScreen(artist, actions, mods) }
            }
        }
        rule.waitForIdle()
    }

    private fun assertPage() {
        rule.onNodeWithText("1.2M fans", substring = true).assertIsDisplayed()
        rule.onNodeWithText("A short biography").assertIsDisplayed()
        rule.onNodeWithText("slot for Neri").assertIsDisplayed()
        rule.onNodeWithText("bar for Neri").assertIsDisplayed()
        rule.onNodeWithText("Song 1").assertIsDisplayed()
        rule.onNodeWithText("Song 2").assertIsDisplayed()
        rule.onNodeWithContentDescription(rule.activity.getString(CoreCommonR.string.player_play_all)).assertIsEnabled().performClick()
        rule.onNodeWithText(rule.activity.getString(CoreCommonR.string.player_shuffle_play)).performClick()
        assertEquals(listOf(listOf("Song 1", "Song 2") to false, listOf("Song 1", "Song 2") to true), played)

        rule.onNodeWithText("Records").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("First record").performClick()
        assertEquals("9", opened.single().album?.get("id")?.toString()?.trim('"'))
        rule.onNodeWithText("Hot songs").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Song 2").assertIsDisplayed()
        assertEquals("going back to a tab asks nothing again", listOf("hot 1", "hot 2", "records 1"), asked)
    }

    @Test
    fun switchingTheTabBringsTheStowedMiniPlayerBack() {
        show()
        rule.onNodeWithText("Song 1").assertIsDisplayed()
        assertEquals("loading the page is no switch", 0, reveals)
        rule.onNodeWithText("Records").performClick()
        rule.waitForIdle()
        assertEquals(1, reveals)
    }

    /** 从歌手页回到旧版本取到的列表，和更新以后的模组就对不上了 */
    @Test
    fun anUpdatedModLoadsThePageAndItsListsAgain() {
        show()
        rule.onNodeWithText("Song 1").assertIsDisplayed()
        asked.clear()
        page = page.copy(description = "A new biography")
        rule.runOnIdle { installed.installed.value = listOf(installed.mod("2")) }
        rule.waitForIdle()
        rule.onNodeWithText("A new biography").assertIsDisplayed()
        assertEquals("hot 1", asked.first())
    }

    @Test
    fun theCleanPageHasEverythingANativeArtistHas() {
        show()
        assertPage()
    }

    @Test
    fun theGlassPageHasEverythingANativeArtistHas() {
        show(UiStyle.Material)
        assertPage()
    }

    @Test
    fun songsCanBePlayedBeforeTheirTabIsOpened() {
        page = page.copy(tabs = page.tabs.reversed())
        show()
        rule.onNodeWithText("First record").assertIsDisplayed()
        rule.onNodeWithContentDescription(rule.activity.getString(CoreCommonR.string.player_play_all)).assertIsEnabled().performClick()
        assertEquals(listOf(listOf("Song 1") to false), played)
        rule.onNodeWithText("Hot songs").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Song 1").assertIsDisplayed()
        assertEquals("the tab uses what was loaded for the button", 1, asked.count { it == "hot 1" })
    }

    @Test
    @Config(qualifiers = "en-w1200dp-h800dp-mdpi")
    fun aWideWindowPutsTheArtistBesideTheList() {
        show()
        val name = rule.onAllNodesWithText("A short biography").onFirst().fetchSemanticsNode().boundsInRoot
        val song = rule.onNodeWithText("Song 1").fetchSemanticsNode().boundsInRoot
        assertEquals(true, name.right <= song.left)
    }

    @Test
    fun aFailureStillShowsTheNameAndCanBeRetried() {
        offline = true
        show()
        rule.onAllNodesWithText("Neri").onFirst().assertIsDisplayed()
        offline = false
        rule.onNodeWithText(rule.activity.getString(CoreCommonR.string.action_retry)).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Song 1").assertIsDisplayed()
    }
}
