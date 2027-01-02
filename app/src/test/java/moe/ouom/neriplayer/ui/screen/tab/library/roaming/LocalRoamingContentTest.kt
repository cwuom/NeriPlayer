package moe.ouom.neriplayer.ui.screen.tab.library.roaming

import android.app.Application
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.crash.ExceptionHandler
import moe.ouom.neriplayer.core.download.host.media.AndroidLocalMediaCovers
import moe.ouom.neriplayer.core.download.host.media.AndroidLocalMediaDownloads
import moe.ouom.neriplayer.core.roaming.RoamingSourceCoverage
import moe.ouom.neriplayer.core.roaming.RoamingState
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.media.source.CrashLogCleanup
import moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.insight.MoodShare
import moe.ouom.neriplayer.data.model.insight.MusicMood
import moe.ouom.neriplayer.data.model.insight.TrackMood
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.roaming.RoamingCatalog
import moe.ouom.neriplayer.data.roaming.RoamingChoice
import moe.ouom.neriplayer.data.roaming.RoamingFeeling
import moe.ouom.neriplayer.data.roaming.RoamingKind
import moe.ouom.neriplayer.data.roaming.RoamingScene
import moe.ouom.neriplayer.data.roaming.of
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [35], qualifiers = "w411dp-h891dp")
class LocalRoamingContentTest {
    @get:Rule
    val rule = createComposeRule()

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val events = mutableListOf<String>()
    private var choice by mutableStateOf(RoamingChoice())
    private var catalog by mutableStateOf<RoamingCatalog<SongItem>?>(null)
    private var state by mutableStateOf(RoamingState<RoamingChoice>())
    private val actions = LocalRoamingActions(
        onChoose = { choice = it },
        onStart = { events += "start ${it.feeling} ${it.kinds.map { kind -> kind.key }}" },
        onStop = { events += "stop" },
        onPickSources = { events += "sources" },
        onPrepare = { events += "prepare" }
    )

    /** 选中的歌会在托盘上露出封面 */
    @Before
    fun bindCovers() = LocalMediaHostAccess.bind(
        downloads = AndroidLocalMediaDownloads, covers = AndroidLocalMediaCovers, crashLogs = CrashLogCleanup(ExceptionHandler::clearCrashLogs)
    )

    private fun text(id: Int, vararg args: Any) = application.getString(id, *args)

    private fun catalog(analyzed: Int, missing: Int = 0): RoamingCatalog<SongItem> {
        val songs = List(analyzed + missing) { SongItem(it.toLong(), "song $it", "artist", "album", 1L, 200_000L, null) }
        val calm = TrackMood(listOf(MoodShare(MusicMood.Calm, 1f)), listOf("纯音乐", "民谣"), source = InsightSource.Local)
        return RoamingCatalog.of(songs, songs.take(analyzed).associate { it.stableKey() to calm })
    }

    private fun show() = rule.setContent {
        MaterialTheme {
            LocalRoamingContent(choice, catalog, state, actions, rememberLazyListState(), playing = false) { events += "open ${it.feeling} ${it.kinds.map { kind -> kind.key }}" }
        }
    }

    private val startButton get() = rule.onNodeWithText(text(CoreCommonR.string.roaming_start))
    private val stopButton get() = rule.onNodeWithText(text(CoreCommonR.string.roaming_stop))

    /** 转盘上离得远的词在屏幕外面，点不到，读屏仍然能选 */
    private fun chooseMood(id: Int) = rule.onAllNodesWithText(text(id)).onFirst().performSemanticsAction(SemanticsActions.OnClick)

    @Test
    fun `too few analyzed songs offer preprocessing instead of playing`() {
        catalog = catalog(analyzed = 12, missing = 100)
        show()
        startButton.assertDoesNotExist()
        rule.onNodeWithText(text(CoreCommonR.string.local_roaming_locked)).assertIsDisplayed()
        rule.onNodeWithText(text(CoreCommonR.string.local_roaming_analyzed, 12, 30)).assertIsDisplayed()
        rule.onNodeWithText(text(CoreCommonR.string.local_roaming_mood)).assertDoesNotExist()
        rule.onNodeWithText(text(CoreCommonR.string.local_roaming_mixes)).assertDoesNotExist()
        rule.onNodeWithText(text(CoreCommonR.string.local_roaming_prepare)).performClick()
        rule.onNodeWithText(text(CoreCommonR.string.local_roaming_scope)).performClick()
        rule.runOnIdle { assertEquals(listOf("prepare", "sources"), events) }

        // 算到够了，卡片自己就能用
        catalog = catalog(analyzed = 30, missing = 82)
        rule.onNodeWithText(text(CoreCommonR.string.local_roaming_locked)).assertDoesNotExist()
        startButton.assertIsEnabled()
    }

    @Test
    fun `a range that can never be enough does not suggest preprocessing`() {
        catalog = catalog(analyzed = 2, missing = 3)
        show()
        rule.onNodeWithText(text(CoreCommonR.string.local_roaming_too_small, 10)).assertIsDisplayed()
        rule.onNodeWithText(text(CoreCommonR.string.local_roaming_prepare)).assertDoesNotExist()
    }

    @Test
    fun `a mood a scene and several kinds are chosen before it starts`() {
        catalog = catalog(analyzed = 40)
        show()
        rule.onNodeWithText(text(CoreCommonR.string.local_roaming_matches, 40)).assertIsDisplayed()
        chooseMood(CoreCommonR.string.music_mood_calm)
        rule.onAllNodesWithText(text(CoreCommonR.string.local_roaming_study)).onFirst().performClick()
        rule.onAllNodesWithText(text(CoreCommonR.string.local_roaming_instrumental)).onFirst().performClick()
        startButton.performClick()
        rule.runOnIdle {
            assertEquals(RoamingChoice(RoamingFeeling.CALM, RoamingScene.STUDY, setOf(RoamingKind.Instrumental)), choice)
            assertEquals(listOf("start CALM [instrumental]"), events)
        }
        rule.onAllNodesWithText(text(CoreCommonR.string.local_roaming_study)).onFirst().performClick()
        rule.runOnIdle { assertEquals("only the scene is cleared", RoamingChoice(RoamingFeeling.CALM, kinds = setOf(RoamingKind.Instrumental)), choice) }

        // 类型可以选几个，再点一下只取消那一个
        rule.onAllNodesWithText(text(CoreCommonR.string.roaming_mode_folk)).onFirst().performClick()
        rule.runOnIdle { assertEquals(setOf(RoamingKind.Instrumental, RoamingKind.Genre("民谣")), choice.kinds) }
        rule.onAllNodesWithText(text(CoreCommonR.string.local_roaming_instrumental)).onFirst().performClick()
        rule.runOnIdle { assertEquals(setOf(RoamingKind.Genre("民谣")), choice.kinds) }

        rule.runOnIdle { state = RoamingState(choice) }
        stopButton.performClick()
        rule.runOnIdle { assertEquals("stop", events.last()) }
    }

    @Test
    fun `swiping the big word goes to the next mood and back`() {
        catalog = catalog(analyzed = 40)
        show()
        val wheel = rule.onAllNodesWithText(text(CoreCommonR.string.local_roaming_any)).onFirst()
        wheel.performTouchInput { swipe(centerRight, centerRight - Offset(84.dp.toPx(), 0f), 400) }
        rule.runOnIdle { assertEquals(RoamingFeeling.HAPPY, choice.feeling) }
        rule.onAllNodesWithText(text(CoreCommonR.string.music_mood_happy)).onFirst()
            .performTouchInput { swipe(centerLeft, centerLeft + Offset(84.dp.toPx(), 0f), 400) }
        rule.runOnIdle { assertEquals(null, choice.feeling) }
        // 在上面的音柱上滑也一样
        rule.onNodeWithText(text(CoreCommonR.string.local_roaming_mood))
            .performTouchInput { swipe(Offset(centerX, 90.dp.toPx()), Offset(centerX - 84.dp.toPx(), 90.dp.toPx()), 400) }
        rule.runOnIdle { assertEquals(RoamingFeeling.HAPPY, choice.feeling) }
    }

    @Test
    fun `long button texts are put below each other`() {
        val short = listOf("Start", "Save")
        val long = listOf("Radio starten", "Als lokale Playlist speichern")
        rule.setContent {
            MaterialTheme {
                Column(Modifier.width(360.dp)) {
                    for (texts in listOf(short, long)) RoamingButtonPair(texts, first = { Text(texts[0], it) }, second = { Text(texts[1], it) })
                }
            }
        }
        fun top(text: String) = rule.onNodeWithText(text).fetchSemanticsNode().positionInRoot.y
        assertEquals(top(short[0]), top(short[1]), 0f)
        assertTrue(top(long[1]) > top(long[0]))
    }

    @Test
    fun `tapping a small word makes it the big one`() {
        catalog = catalog(analyzed = 40)
        show()
        rule.onAllNodesWithText(text(CoreCommonR.string.music_mood_energetic)).onFirst().performClick()
        rule.runOnIdle { assertEquals(RoamingFeeling.ENERGETIC, choice.feeling) }
        rule.onAllNodesWithText(text(CoreCommonR.string.music_mood_energetic)).onFirst().assertIsSelected()
    }

    @Test
    fun `the last choice is in view when the tab opens`() {
        catalog = catalog(analyzed = 40)
        choice = RoamingChoice(feeling = RoamingFeeling.TENSE)
        show()
        rule.onNodeWithText(text(CoreCommonR.string.music_mood_tense)).assertIsDisplayed()
    }

    @Test
    fun `a playlist made from a mood can be played roamed or saved`() {
        val songs = catalog(analyzed = 12).tracks.map { it.song }
        var saving by mutableStateOf(false)
        rule.setContent {
            MaterialTheme {
                LocalRoamingMixContent(
                    RoamingChoice(RoamingFeeling.CALM), RoamingMixPage(songs, cover = null), saving, offlineMode = false, snackbar = remember { SnackbarHostState() },
                    actions = RoamingMixActions(
                        onBack = { events += "back" }, onSongClick = { events += "play $it" },
                        onRoam = { events += "roam" }, onStop = { events += "stop" }, onSave = { events += "save"; saving = true }
                    )
                )
            }
        }
        rule.onNodeWithText("song 1").performClick()
        rule.onNodeWithText(text(CoreCommonR.string.roaming_start)).performClick()
        rule.onNodeWithText(text(CoreCommonR.string.local_roaming_save)).performClick().assertIsNotEnabled()
        rule.onNodeWithContentDescription(text(CoreCommonR.string.action_back)).performClick()
        rule.runOnIdle { assertEquals(listOf("play 1", "roam", "save", "back"), events) }
    }

    @Test
    fun `nothing matching cannot be started but a running one can still be stopped`() {
        catalog = catalog(analyzed = 40)
        choice = RoamingChoice(kinds = setOf(RoamingKind.Genre("古典")))
        show()
        rule.onNodeWithText(text(CoreCommonR.string.local_roaming_matches, 0)).assertIsDisplayed()
        rule.onNodeWithText(text(CoreCommonR.string.roaming_mode_gudian)).assertIsDisplayed()
        startButton.assertIsNotEnabled()
        rule.runOnIdle { state = RoamingState(RoamingChoice()) }
        stopButton.assertIsEnabled()
    }

    @Test
    fun `the playlists made from moods and kinds open from the list`() {
        catalog = catalog(analyzed = 40)
        show()
        val list = rule.onAllNodes(hasScrollToNodeAction()).onFirst()
        list.performScrollToNode(hasText(text(CoreCommonR.string.local_roaming_mixes)))
        rule.onAllNodesWithText(text(CoreCommonR.string.music_mood_calm)).onLast().performClick()
        rule.runOnIdle { assertEquals(listOf("open CALM []"), events) }
    }

    private fun card(id: Int) = rule.onAllNodesWithText(text(id)).onLast()

    private fun selected(count: Int) = rule.onNodeWithText(application.resources.getQuantityString(AppR.plurals.common_selected_count, count, count))

    @Test
    fun `holding a playlist selects several and saves each of them`() {
        catalog = catalog(analyzed = 40)
        val created = mutableListOf<Pair<String, Int>>()
        val repository = mock(LocalPlaylistRepository::class.java) { call ->
            if (call.method.name != "createPlaylistWithSongs") return@mock null
            val name = call.getArgument<String>(0)
            created += name to call.getArgument<List<SongItem>>(1).size
            LocalPlaylist(id = created.size.toLong(), name = name, songs = mutableListOf())
        }
        rule.setContent {
            MaterialTheme {
                val scope = rememberCoroutineScope()
                val saver = remember { RoamingMixSaver(application, scope, SnackbarHostState()) { repository } }
                LocalRoamingContent(choice, catalog, state, actions, rememberLazyListState(), saver = saver) { events += "open ${it.feeling}" }
            }
        }
        val calm = text(CoreCommonR.string.music_mood_calm)
        val folk = text(CoreCommonR.string.roaming_mode_folk)
        rule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText(text(CoreCommonR.string.local_roaming_mixes)))
        card(CoreCommonR.string.music_mood_calm).performTouchInput { longClick() }
        selected(1).assertIsDisplayed()
        card(CoreCommonR.string.roaming_mode_folk).performScrollTo().performClick()
        selected(2).assertIsDisplayed()
        card(CoreCommonR.string.music_mood_calm).performScrollTo().assertIsOn()
        rule.onNodeWithText(text(CoreCommonR.string.local_roaming_save)).performClick()
        rule.waitUntil(10_000) { created.size == 2 }
        rule.runOnIdle {
            assertEquals("each keeps its own name and songs", mapOf(calm to 40, folk to 40), created.toMap())
            assertEquals("a tap while selecting does not open the playlist", emptyList<String>(), events)
        }
        rule.onNodeWithText(text(CoreCommonR.string.local_roaming_save)).assertDoesNotExist()
        card(CoreCommonR.string.music_mood_calm).performClick()
        rule.runOnIdle { assertEquals(listOf("open CALM"), events) }
    }

    @Test
    fun `all playlists are selected at once and back leaves`() {
        catalog = catalog(analyzed = 40)
        val count = catalog!!.mixes.size
        var back: OnBackPressedDispatcher? = null
        rule.setContent {
            back = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            MaterialTheme { LocalRoamingContent(choice, catalog, state, actions, rememberLazyListState()) {} }
        }
        rule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText(text(CoreCommonR.string.local_roaming_mixes)))
        card(CoreCommonR.string.music_mood_calm).performTouchInput { longClick() }
        rule.onNodeWithText(text(CoreCommonR.string.action_select_all)).performClick()
        selected(count).assertIsDisplayed()
        rule.onNodeWithText(text(CoreCommonR.string.action_deselect_all)).performClick()
        selected(0).assertIsDisplayed()
        rule.onNodeWithText(text(CoreCommonR.string.local_roaming_save)).assertIsNotEnabled()
        rule.runOnUiThread { back!!.onBackPressed() }
        rule.waitUntil(10_000) { rule.onAllNodesWithText(text(CoreCommonR.string.local_roaming_save)).fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun `songs of a playlist are selected by holding one`() {
        val songs = catalog(analyzed = 3).tracks.map { it.song }
        rule.setContent {
            MaterialTheme {
                LocalRoamingMixContent(
                    RoamingChoice(RoamingFeeling.CALM), RoamingMixPage(songs, cover = null), saving = false, offlineMode = false,
                    snackbar = remember { SnackbarHostState() }, actions = RoamingMixActions({}, { events += "play $it" }, {}, {}, {})
                )
            }
        }
        rule.onNodeWithText("song 1").performTouchInput { longClick() }
        selected(1).assertIsDisplayed()
        rule.onNodeWithText("song 2").performClick()
        selected(2).assertIsDisplayed()
        rule.onNodeWithContentDescription(text(CoreCommonR.string.cd_exit_select)).performClick()
        rule.onNodeWithText("song 2").performClick()
        rule.runOnIdle { assertEquals(listOf("play 2"), events) }
    }

    @Test
    fun `playlists are picked one by one and all songs clears them`() {
        val picked = mutableListOf<Set<String>>()
        val own = RoamingSourceCoverage("local:1", "Own", 3, 8, emptyList())
        val saved = RoamingSourceCoverage("saved:2", "Saved", 5, 5, emptyList())
        rule.setContent {
            MaterialTheme { RoamingSourcePicker("Title", "Done", listOf(own, saved), setOf("local:1", "deleted"), true) { picked += it } }
        }
        rule.onNodeWithText(text(CoreCommonR.string.local_roaming_analyzed, 3, 8)).assertIsDisplayed()
        rule.onNodeWithText("Own").assertIsOn()
        rule.onNodeWithText("Saved").assertIsOff().performClick()
        rule.onNodeWithText("Done").performClick()
        rule.onNodeWithText(text(CoreCommonR.string.local_roaming_scope_all)).assertIsOff().performClick()
        rule.onNodeWithText("Own").assertIsOff()
        rule.onNodeWithText("Done").performClick()
        rule.runOnIdle { assertEquals(listOf(setOf("local:1", "saved:2"), emptySet()), picked) }
    }

    @Test
    fun `preprocessing needs at least one playlist`() {
        val own = RoamingSourceCoverage("local:1", "Own", 3, 8, emptyList())
        rule.setContent { MaterialTheme { RoamingSourcePicker("Title", "Go", listOf(own), setOf("deleted"), false) {} } }
        rule.onNodeWithText(text(CoreCommonR.string.local_roaming_scope_all)).assertDoesNotExist()
        rule.onNodeWithText("Go").assertIsNotEnabled()
        rule.onNodeWithText("Own").performClick()
        rule.onNodeWithText("Go").assertIsEnabled()
    }
}
