package moe.ouom.neriplayer.ui.screen.playlist.history

import android.app.Application
import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.data.playlist.history.LocalPlaylistHistoryAction
import moe.ouom.neriplayer.data.playlist.history.LocalPlaylistHistorySummary
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class LocalPlaylistHistoryTitleTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val resources = context.resources

    private fun summary(id: Long, action: LocalPlaylistHistoryAction, revertOf: Long? = null) = LocalPlaylistHistorySummary(
        id = id, time = id, action = action, playlistIds = listOf(1L), playlistNames = listOf("P"),
        movedCount = 1, revertOf = listOfNotNull(revertOf)
    )

    @Test
    fun `undo chain alternates between undo and redo of the original operation`() {
        val reorder = summary(1, LocalPlaylistHistoryAction.REORDER)
        val undo = summary(2, LocalPlaylistHistoryAction.UNDO, revertOf = 1)
        val redo = summary(3, LocalPlaylistHistoryAction.UNDO, revertOf = 2)
        val undoAgain = summary(4, LocalPlaylistHistoryAction.UNDO, revertOf = 3)
        val byId = listOf(reorder, undo, redo, undoAgain).associateBy { it.id }
        val original = historyTitle(resources, reorder, byId)

        assertEquals(resources.getString(AppR.string.playlist_history_action_undo_named, original), historyTitle(resources, undo, byId))
        assertEquals(resources.getString(AppR.string.playlist_history_action_redo_named, original), historyTitle(resources, redo, byId))
        assertEquals(resources.getString(AppR.string.playlist_history_action_undo_named, original), historyTitle(resources, undoAgain, byId))
    }

    @Test
    fun `undo whose origin was pruned falls back to the generic title`() {
        val orphan = summary(5, LocalPlaylistHistoryAction.UNDO, revertOf = 99)
        assertEquals(
            resources.getString(AppR.string.playlist_history_action_undo),
            historyTitle(resources, orphan, mapOf(orphan.id to orphan))
        )
    }

    @Test
    fun `category chips expose the selected one and switch on tap`() {
        val all = resources.getString(AppR.string.playlist_history_chip_count, resources.getString(AppR.string.playlist_history_filter_all), 4)
        val order = resources.getString(AppR.string.playlist_history_chip_count, resources.getString(AppR.string.playlist_history_category_order), 1)
        composeRule.setContent {
            var selected by remember { mutableStateOf<LocalPlaylistHistoryCategory?>(null) }
            MaterialTheme {
                HistoryCategoryChips(
                    counts = mapOf(LocalPlaylistHistoryCategory.ORDER to 1, LocalPlaylistHistoryCategory.UNDO to 3),
                    total = 4,
                    selected = selected,
                    onSelect = { selected = it }
                )
            }
        }
        composeRule.onNodeWithText(all, useUnmergedTree = true).assertExists()
        composeRule.onNode(androidx.compose.ui.test.hasText(all) and androidx.compose.ui.test.isSelectable()).assertIsSelected()
        composeRule.onNode(androidx.compose.ui.test.hasText(order) and androidx.compose.ui.test.isSelectable()).assertIsNotSelected().performClick()
        composeRule.onNode(androidx.compose.ui.test.hasText(order) and androidx.compose.ui.test.isSelectable()).assertIsSelected()
        composeRule.onNode(androidx.compose.ui.test.hasText(all) and androidx.compose.ui.test.isSelectable()).assertIsNotSelected()
    }
}
