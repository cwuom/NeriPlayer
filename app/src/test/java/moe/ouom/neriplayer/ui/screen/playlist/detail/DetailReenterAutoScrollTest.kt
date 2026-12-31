package moe.ouom.neriplayer.ui.screen.playlist.detail

import android.app.Application
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.netease.collection.NeteaseCollectionDetailUiState
import moe.ouom.neriplayer.data.model.netease.collection.NeteaseCollectionHeader
import moe.ouom.neriplayer.testing.emptyPlayHistory
import moe.ouom.neriplayer.testing.startTestContainer
import moe.ouom.neriplayer.ui.screen.playlist.DetailScreen
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class DetailReenterAutoScrollTest {
    @get:Rule val composeRule = createComposeRule()
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        startTestContainer(app)
        emptyPlayHistory()
    }

    private fun songs(): List<SongItem> = (1..60).map { i ->
        SongItem(
            id = 1000L + i,
            name = "Track $i",
            artist = "Artist $i",
            album = "Album",
            albumId = 0L,
            durationMs = 180_000L,
            coverUrl = null,
            mediaUri = "https://music.126.net/song/$i.mp3"
        )
    }

    @Test
    fun scrollsAgainAfterReturnAndReenterConditional() {
        val list = songs()
        AppContainer.playHistoryRepo.record(list[39], now = 2_000L)
        composeRule.waitUntil(5_000) { AppContainer.playHistoryRepo.historyFlow.value.isNotEmpty() }
        val state = NeteaseCollectionDetailUiState(
            loading = false,
            error = null,
            header = NeteaseCollectionHeader(11L, false, "Probe playlist", "", 0L, list.size),
            tracks = list
        )
        var visible by mutableStateOf(true)
        composeRule.setContent {
            MaterialTheme {
                if (visible) {
                    DetailScreen(
                        loaded = state,
                        playlistId = 11L,
                        playlistSource = "netease",
                        onRetry = {},
                        onBack = {}
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Track 40").assertExists()
        composeRule.onNodeWithText("Track 40").assertIsDisplayed()

        composeRule.runOnIdle { visible = false }
        composeRule.waitForIdle()
        composeRule.runOnIdle { visible = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Track 40").assertIsDisplayed()
    }

    /** 歌单先显示存下的旧列表。最近放的那首是后来在别处加进去的，旧列表里没有 */
    @Test
    fun aSongOnlyInTheFreshListIsFoundOnceItArrives() {
        val saved = songs()
        val added = saved[0].copy(id = 9_001L, name = "Added later")
        AppContainer.playHistoryRepo.record(saved[39], now = 2_000L)
        AppContainer.playHistoryRepo.record(added, now = 3_000L)
        composeRule.waitUntil(5_000) { AppContainer.playHistoryRepo.historyFlow.value.size == 2 }
        var state by mutableStateOf(
            NeteaseCollectionDetailUiState(
                loading = true,
                error = null,
                header = NeteaseCollectionHeader(13L, false, "Probe playlist", "", 0L, saved.size),
                tracks = saved
            )
        )
        composeRule.setContent {
            MaterialTheme { DetailScreen(loaded = state, playlistId = 13L, playlistSource = "netease", onRetry = {}, onBack = {}) }
        }
        composeRule.waitUntil(5_000) { composeRule.onAllNodesWithText("Track 40").fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithText("Track 40").assertIsDisplayed()

        composeRule.runOnIdle { state = state.copy(loading = false, tracks = saved.take(10) + added + saved.drop(10)) }
        composeRule.waitUntil(5_000) { composeRule.onAllNodesWithText("Added later").fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithText("Added later").assertIsDisplayed()
        composeRule.onNodeWithText("Track 40").assertDoesNotExist()
    }

    @Test
    fun scrollsAgainAfterReturnAndReenterWithEnterAnimation() {
        val list = songs()
        AppContainer.playHistoryRepo.record(list[39], now = 2_000L)
        composeRule.waitUntil(5_000) { AppContainer.playHistoryRepo.historyFlow.value.isNotEmpty() }
        val state = NeteaseCollectionDetailUiState(
            loading = false,
            error = null,
            header = NeteaseCollectionHeader(12L, false, "Probe playlist", "", 0L, list.size),
            tracks = list
        )
        var visible by mutableStateOf(true)
        composeRule.setContent {
            MaterialTheme {
                if (visible) {
                    val visibilityState = MutableTransitionState(false).apply { targetState = true }
                    AnimatedVisibility(
                        visibleState = visibilityState,
                        enter = fadeIn() + slideInVertically { it / 6 }
                    ) {
                        DetailScreen(
                            loaded = state,
                            playlistId = 12L,
                            playlistSource = "netease",
                            onRetry = {},
                            onBack = {}
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Track 40").assertIsDisplayed()

        composeRule.runOnIdle { visible = false }
        composeRule.waitForIdle()
        composeRule.runOnIdle { visible = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Track 40").assertIsDisplayed()
    }
}
