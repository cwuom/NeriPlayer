package moe.ouom.neriplayer.ui.screen.nowplaying.actions

import androidx.activity.ComponentActivity
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.OverscrollFactory
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.core.download.host.media.AndroidLocalMediaCovers
import moe.ouom.neriplayer.core.download.host.media.AndroidLocalMediaDownloads
import moe.ouom.neriplayer.data.local.media.source.CrashLogCleanup
import moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassOverscrollFactory
import moe.ouom.neriplayer.ui.screen.nowplaying.MoreOptionsSheetOwner
import moe.ouom.neriplayer.ui.screen.nowplaying.MoreOptionsSheetSurface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 更多面板里的每一行点一下就要有反应，刚滑到底也一样 */
@OptIn(ExperimentalMaterial3Api::class)
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w400dp-h800dp-xhdpi")
class MoreOptionsPanelTapTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val clicks = mutableListOf<Int>()

    @Before
    fun setUp() {
        LocalMediaHostAccess.bind(
            downloads = AndroidLocalMediaDownloads,
            covers = AndroidLocalMediaCovers,
            crashLogs = CrashLogCleanup { false }
        )
    }

    @Test
    fun `one tap is enough right after swiping to the end`() = assertTapAfterSwipe(overscroll = null)

    @Test
    fun `one tap is enough with the app overscroll effect`() = assertTapAfterSwipe(AdvancedGlassOverscrollFactory)

    private fun assertTapAfterSwipe(overscroll: OverscrollFactory?) {
        showPanel(overscroll)
        composeRule.mainClock.autoAdvance = false
        composeRule.onNode(verticalList).performTouchInput { swipeUp(durationMillis = 60) }
        advanceToEnd()
        advanceFrames(3)

        composeRule.onNodeWithText("row $LastRow").performTouchInput { click() }
        advanceFrames(3)

        assertEquals("列表已经停在末尾，第一下点击不能只用来停住滚动", listOf(LastRow), clicks)
    }

    private fun showPanel(overscroll: OverscrollFactory?) {
        composeRule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalOverscrollFactory provides overscroll) {
                    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                    val scope = rememberCoroutineScope()
                    val owner = remember { MoreOptionsSheetOwner(scope, sheetState::hide, sheetState::expand) {} }
                    MoreOptionsSheetSurface(owner, sheetState, remember { SnackbarHostState() }) {
                        MoreOptionsPanel(song, offlineMode = true) {
                            MoreOptionsGroup {
                                repeat(LastRow + 1) { row ->
                                    MoreOptionsItem("row $row", Icons.Outlined.MusicNote, onClick = { clicks += row })
                                }
                            }
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun advanceToEnd() {
        repeat(MaxSwipeFrames) {
            val range = composeRule.onNode(verticalList).fetchSemanticsNode()
                .config[SemanticsProperties.VerticalScrollAxisRange]
            assertTrue("内容必须比面板高", range.maxValue() > 0f)
            if (range.value() == range.maxValue()) return
            composeRule.mainClock.advanceTimeByFrame()
        }
        throw AssertionError("列表没有滑到末尾")
    }

    private fun advanceFrames(count: Int) = repeat(count) { composeRule.mainClock.advanceTimeByFrame() }

    private companion object {
        const val LastRow = 19
        const val MaxSwipeFrames = 120

        val verticalList = SemanticsMatcher("scrolls vertically") {
            it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null
        }

        val song = SongItem(
            id = 1L, name = "song", artist = "artist", album = "", albumId = 0L, durationMs = 0L, coverUrl = null
        )
    }
}
