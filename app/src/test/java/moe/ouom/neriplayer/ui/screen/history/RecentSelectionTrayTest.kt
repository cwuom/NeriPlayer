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
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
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
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.component.playlist.selection.SELECTION_TRAY_TAG
import moe.ouom.neriplayer.ui.feedback.AppFeedbackHostEffect
import moe.ouom.neriplayer.ui.feedback.AppFeedbackRule
import moe.ouom.neriplayer.ui.feedback.latestToast
import moe.ouom.neriplayer.ui.screen.tab.settings.SettingsAppRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 整页走一遍：在最近播放里选歌，再用托盘上的按钮处理
 *
 * JVM 上没有 AndroidKeyStore，真实仓库会拒绝写入，这里正好走完失败的提示。写成功的情况在 SelectionFavoritesTest
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h1200dp")
class RecentSelectionTrayTest {
    private val rule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(SettingsAppRule()).around(AppFeedbackRule()).around(rule)

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val songs = List(4) { SongItem(7_310_001L + it, "Tray song $it", "Artist $it", "Album", 1L, 200_000L, null) }

    @Before
    fun playSomeSongs() {
        runBlocking { assertTrue(LocalPlaylistRepository.getInstance(context).awaitInitialized() && AppContainer.playHistoryRepo.awaitInitialized()) }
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
    fun `a write the storage refuses is told and the songs stay chosen`() {
        choose(1, 2)
        tapIcon(CoreCommonR.string.favorite_add)

        failsWith(CoreCommonR.string.server_action_failed)
    }

    @Test
    fun `chosen songs are offered to a playlist and stay chosen when it cannot be written`() {
        choose(3, 0)
        tapIcon(CoreCommonR.string.playlist_add_to)
        rule.onNode(hasSetTextAction()).performTextInput("Evening")
        rule.onNodeWithText(text(CoreCommonR.string.playlist_create_and_add)).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag(SELECTION_TRAY_TAG).assertIsDisplayed()
        rule.onNodeWithText(text(CoreCommonR.string.playlist_batch_export_confirm_button)).performClick()

        failsWith(CoreCommonR.string.playlist_export_failed)
    }

    @Test
    fun `picking my favorites in the playlist sheet does the same as the heart`() {
        choose(1, 2)
        tapIcon(CoreCommonR.string.playlist_add_to)
        rule.onNodeWithText(text(CoreCommonR.string.favorite_my_music)).performClick()
        rule.waitForIdle()
        rule.onNodeWithText(text(CoreCommonR.string.playlist_batch_export_confirm_button)).performClick()

        failsWith(CoreCommonR.string.server_action_failed)
    }

    @Test
    fun `chosen plays are deleted only after a question`() {
        choose(0, 3)
        tapIcon(CoreCommonR.string.common_delete_selected)
        rule.onNodeWithText(quantity(AppR.plurals.download_delete_selected_confirm, 2)).assertIsDisplayed()
        rule.onNodeWithText(text(CoreCommonR.string.action_cancel)).performClick()
        rule.onNodeWithTag(SELECTION_TRAY_TAG).assertIsDisplayed()
        assertEquals("nothing was deleted yet", songs.map { it.id }, played())

        tapIcon(CoreCommonR.string.common_delete_selected)
        rule.onNodeWithText(text(CoreCommonR.string.action_delete)).performClick()
        rule.waitForIdle()
        trayIsGone()
        rule.waitUntil(WAIT_MS) { played().size < songs.size }
        assertEquals("only the chosen plays are gone", listOf(songs[1].id, songs[2].id), played())
        rule.onNodeWithText(quantity(AppR.plurals.download_delete_selected_confirm, 2)).assertDoesNotExist()
    }

    private fun trayIsGone() = rule.waitUntil(WAIT_MS) { rule.onAllNodesWithTag(SELECTION_TRAY_TAG).fetchSemanticsNodes().isEmpty() }

    private fun choose(vararg picked: Int) {
        rule.onNodeWithText(songs[picked.first()].name).performTouchInput { longClick() }
        picked.drop(1).forEach { rule.onNodeWithText(songs[it].name).performClick() }
        rule.waitForIdle()
    }

    private fun tapIcon(label: Int) {
        rule.onNodeWithContentDescription(text(label)).performClick()
        rule.waitForIdle()
    }

    /** 说明没有写成，选中的歌还在托盘上 */
    private fun failsWith(notice: Int) {
        rule.waitUntil(WAIT_MS) { latestToast() == text(notice) }
        rule.waitForIdle()
        rule.onNodeWithTag(SELECTION_TRAY_TAG).assertIsDisplayed()
        rule.onNodeWithText(quantity(AppR.plurals.common_selected_count, 2)).assertExists()
    }

    private fun played() = AppContainer.playHistoryRepo.historyFlow.value.map { it.id }

    private fun text(resource: Int) = context.getString(resource)

    private fun quantity(resource: Int, count: Int) = context.resources.getQuantityString(resource, count, count)

    private companion object {
        const val WAIT_MS = 10_000L
    }
}
