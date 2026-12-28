package moe.ouom.neriplayer.ui.screen.history

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.component.playlist.selection.SELECTION_TRAY_TAG
import moe.ouom.neriplayer.ui.feedback.AppFeedbackHostEffect
import moe.ouom.neriplayer.ui.screen.tab.settings.SettingsAppRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 整页走一遍：在最近播放里选歌，再用托盘上的按钮处理，数据写进真的数据库 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h1200dp")
class RecentSelectionTrayTest {
    private val rule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(SettingsAppRule()).around(rule)

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val playlists by lazy { LocalPlaylistRepository.getInstance(context) }
    private val songs = List(4) { SongItem(7_310_001L + it, "Tray song $it", "Artist $it", "Album", 1L, 200_000L, null) }

    @Before
    fun playSomeSongs() {
        runBlocking { assertTrue(playlists.awaitInitialized() && AppContainer.playHistoryRepo.awaitInitialized()) }
        AppContainer.playHistoryRepo.clear()
        songs.reversed().forEachIndexed { index, song -> AppContainer.playHistoryRepo.record(song, now = 1_000L * (index + 1)) }
        rule.waitUntil(WAIT_MS) { played().size == songs.size }
        rule.setContent {
            MaterialTheme {
                val notices = remember { SnackbarHostState() }
                AppFeedbackHostEffect(notices)
                Box(Modifier.fillMaxSize()) {
                    RecentScreen(onSongClick = { _, _ -> })
                    SnackbarHost(notices, Modifier.align(Alignment.TopCenter))
                }
            }
        }
    }

    @Test
    fun `chosen songs become favorites once and the notice takes them back`() {
        choose(1, 2)
        tapIcon(CoreCommonR.string.favorite_add)
        rule.waitUntil(WAIT_MS) { favorites() == setOf(songs[1].id, songs[2].id) }
        shows(quantity(AppR.plurals.selection_favorite_done, 2))
        rule.waitUntil(WAIT_MS) { rule.onAllNodesWithTag(SELECTION_TRAY_TAG).fetchSemanticsNodes().isEmpty() }

        choose(1, 2, 3)
        tapIcon(CoreCommonR.string.favorite_add)
        rule.waitUntil(WAIT_MS) { favorites() == setOf(songs[1].id, songs[2].id, songs[3].id) }
        shows(quantity(AppR.plurals.selection_favorite_done, 1))
        rule.onNodeWithText(text(CoreCommonR.string.playlist_batch_export_undo)).performClick()
        rule.waitUntil(WAIT_MS) { favorites() == setOf(songs[1].id, songs[2].id) }

        choose(1)
        tapIcon(CoreCommonR.string.favorite_add)
        shows(text(AppR.string.selection_favorite_already))
        assertEquals(setOf(songs[1].id, songs[2].id), favorites())
    }

    @Test
    fun `chosen songs go to a new playlist in the order of the page`() {
        choose(3, 0, 2)
        tapIcon(CoreCommonR.string.playlist_add_to)
        rule.onNodeWithText(text(CoreCommonR.string.playlist_create_name), useUnmergedTree = true).performTextInput("Evening")
        rule.onNodeWithText(text(CoreCommonR.string.playlist_create_and_add)).performClick()
        rule.waitForIdle()
        rule.onNodeWithText(text(CoreCommonR.string.action_confirm)).performClick()

        rule.waitUntil(WAIT_MS) { playlists.playlists.value.any { it.name == "Evening" } }
        assertEquals(listOf(0, 2, 3).map { songs[it].id }, playlists.playlists.value.single { it.name == "Evening" }.songs.map { it.id })
        rule.waitUntil(WAIT_MS) { rule.onAllNodesWithTag(SELECTION_TRAY_TAG).fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun `chosen plays are deleted after a question`() {
        choose(0, 3)
        tapIcon(CoreCommonR.string.common_delete_selected)
        rule.onNodeWithText(quantity(AppR.plurals.download_delete_selected_confirm, 2)).assertIsDisplayed()
        rule.onNodeWithText(text(CoreCommonR.string.action_cancel)).performClick()
        assertEquals(4, played().size)
        rule.onNodeWithTag(SELECTION_TRAY_TAG).assertIsDisplayed()

        tapIcon(CoreCommonR.string.common_delete_selected)
        rule.onNodeWithText(text(CoreCommonR.string.action_delete)).performClick()
        rule.waitUntil(WAIT_MS) { played() == listOf(songs[1].id, songs[2].id) }
        rule.waitUntil(WAIT_MS) { rule.onAllNodesWithTag(SELECTION_TRAY_TAG).fetchSemanticsNodes().isEmpty() }
    }

    private fun choose(vararg picked: Int) {
        rule.onNodeWithText(songs[picked.first()].name).performTouchInput { longClick() }
        picked.drop(1).forEach { rule.onNodeWithText(songs[it].name).performClick() }
        rule.waitForIdle()
    }

    private fun tapIcon(label: Int) {
        rule.onNodeWithContentDescription(text(label)).performClick()
        rule.waitForIdle()
    }

    private fun shows(notice: String) =
        rule.waitUntil(WAIT_MS) { rule.onAllNodesWithText(notice).fetchSemanticsNodes().isNotEmpty() }

    private fun played() = AppContainer.playHistoryRepo.historyFlow.value.map { it.id }

    private fun favorites() = FavoritesPlaylist.firstOrNull(playlists.playlists.value, context)?.songs.orEmpty()
        .map { it.id }.filter { id -> songs.any { it.id == id } }.toSet()

    private fun text(resource: Int) = context.getString(resource)

    private fun quantity(resource: Int, count: Int) = context.resources.getQuantityString(resource, count, count)

    private companion object {
        const val WAIT_MS = 10_000L
    }
}
