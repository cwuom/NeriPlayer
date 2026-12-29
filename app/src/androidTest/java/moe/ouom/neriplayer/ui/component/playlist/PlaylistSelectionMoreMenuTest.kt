package moe.ouom.neriplayer.ui.component.playlist

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.testutil.assumeComposeHostAvailable
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import moe.ouom.neriplayer.R as AppR

@RunWith(AndroidJUnit4::class)
class PlaylistSelectionMoreMenuTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun assumeDeviceUnlocked() = assumeComposeHostAvailable()

    @Test
    fun secondaryActionsStayCollapsedAndDispatchOnce() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        var curateCount = 0
        composeRule.setContent {
            MaterialTheme {
                PlaylistSelectionActions(
                    allSelected = false,
                    onToggleSelectAll = {},
                    canCurate = true,
                    onCurate = { curateCount += 1 }
                )
            }
        }
        val curateText = context.getString(AppR.string.song_completion_choose_title)
        composeRule.onNodeWithText(curateText).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(context.getString(CoreCommonR.string.action_select_all))
            .assertIsDisplayed()
        composeRule.onNodeWithContentDescription(context.getString(CoreCommonR.string.cd_export_playlist))
            .assertDoesNotExist()
        composeRule.onNodeWithContentDescription(context.getString(CoreCommonR.string.cd_more_actions))
            .performClick()
        composeRule.onNodeWithText(context.getString(CoreCommonR.string.action_select_all))
            .assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(CoreCommonR.string.cd_export_playlist))
            .assertDoesNotExist()
        // 插入和同步在底部的托盘上
        composeRule.onNodeWithText(context.getString(AppR.string.playlist_insert_action)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(CoreCommonR.string.local_playlist_sync_netease_playlist)).assertDoesNotExist()
        composeRule.onNodeWithText(curateText).performClick()
        composeRule.runOnIdle { assertEquals(1, curateCount) }
        composeRule.onNodeWithText(curateText).assertDoesNotExist()
    }

    @Test
    fun emptySelectionKeepsSelectAllAvailableAndDisablesBatchActions() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        var selectAllCount = 0
        composeRule.setContent {
            MaterialTheme {
                PlaylistSelectionActions(
                    allSelected = false,
                    onToggleSelectAll = { selectAllCount += 1 },
                    canCurate = false,
                    onCurate = {}
                )
            }
        }
        composeRule.onNodeWithContentDescription(context.getString(CoreCommonR.string.action_select_all))
            .performClick()
        composeRule.runOnIdle { assertEquals(1, selectAllCount) }
        composeRule.onNodeWithContentDescription(context.getString(CoreCommonR.string.cd_export_playlist))
            .assertDoesNotExist()
        composeRule.onNodeWithContentDescription(context.getString(CoreCommonR.string.cd_more_actions))
            .performClick()
        composeRule.onNodeWithText(context.getString(AppR.string.song_completion_choose_title))
            .assertIsNotEnabled()
    }

    @Test
    fun primaryActionsDispatchWithoutOpeningAnEmptyOverflowMenu() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        var allSelected by mutableStateOf(false)
        composeRule.setContent {
            MaterialTheme {
                PlaylistSelectionActions(
                    allSelected = allSelected,
                    onToggleSelectAll = { allSelected = !allSelected }
                )
            }
        }

        composeRule.onNodeWithContentDescription(context.getString(CoreCommonR.string.cd_more_actions))
            .assertDoesNotExist()
        composeRule.onNodeWithContentDescription(context.getString(CoreCommonR.string.action_select_all))
            .performClick()
        composeRule.runOnIdle { assertEquals(true, allSelected) }
        // 加入歌单在底部的托盘上
        composeRule.onNodeWithContentDescription(context.getString(CoreCommonR.string.cd_export_playlist))
            .assertDoesNotExist()
        composeRule.onNodeWithContentDescription(context.getString(CoreCommonR.string.action_deselect_all))
            .performClick()
        composeRule.runOnIdle { assertEquals(false, allSelected) }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun narrowLocalPlaylistToolbarKeepsPrimaryActionsVisibleAndSeparate() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        composeRule.setContent {
            MaterialTheme {
                Box(Modifier.width(320.dp)) {
                    TopAppBar(
                        title = {
                            Text(
                                text = "12 selected",
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        navigationIcon = {
                            HapticIconButton(onClick = {}) {
                                Icon(Icons.Filled.Close, contentDescription = "close")
                            }
                        },
                        actions = {
                            PlaylistSelectionActions(
                                allSelected = false,
                                onToggleSelectAll = {},
                                canCurate = true,
                                onCurate = {}
                            )
                        }
                    )
                }
            }
        }

        val descriptions = listOf(
            "close",
            context.getString(CoreCommonR.string.action_select_all),
            context.getString(CoreCommonR.string.cd_more_actions)
        )
        val bounds = descriptions.map { description ->
            composeRule.onNodeWithContentDescription(description)
                .assertIsDisplayed()
                .fetchSemanticsNode().boundsInRoot
        }
        bounds.zipWithNext().forEach { (left, right) ->
            assertTrue("toolbar actions overlap: $left, $right", left.right <= right.left)
        }
    }
}
