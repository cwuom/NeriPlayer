package moe.ouom.neriplayer.ui.screen.tab.explore

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.viewmodel.tab.SearchSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
class ExploreSourceNoticesTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `link recognition keeps no notice in the header`() {
        listOf(true, false).forEach { loggedIn ->
            assertFalse(
                shouldShowExploreHeaderSourceNotice(SearchSource.LINK_RECOGNITION, loggedIn, sourceSettled = true)
            )
        }
    }

    @Test
    fun `only a signed out netease source keeps its warning in the header`() {
        SearchSource.entries.forEach { source ->
            listOf(true, false).forEach { loggedIn ->
                assertEquals(
                    "$source loggedIn=$loggedIn",
                    source == SearchSource.NETEASE && !loggedIn,
                    shouldShowExploreHeaderSourceNotice(source, loggedIn, sourceSettled = true)
                )
            }
        }
    }

    @Test
    fun `a provisional source before settings load never shows the header warning`() {
        SearchSource.entries.forEach { source ->
            listOf(true, false).forEach { loggedIn ->
                assertFalse(
                    "$source loggedIn=$loggedIn",
                    shouldShowExploreHeaderSourceNotice(source, loggedIn, sourceSettled = false)
                )
            }
        }
    }

    @Test
    fun `an international first open never flashes the provisional netease warning`() {
        var source by mutableStateOf<SearchSource>(SearchSource.NETEASE)
        var settled by mutableStateOf(false)
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            Column(Modifier.width(PAGE_WIDTH)) {
                ExploreHeaderSourceNotice(
                    selectedSearchSource = source,
                    isNeteaseLoggedIn = false,
                    sourceSettled = settled
                )
            }
        }
        assertWarningAbsentFor(frames = 3)

        // ViewModel 先切到浏览默认来源再标记落定, 界面看不到"已落定 + 临时网易云"的组合
        composeRule.runOnIdle {
            source = SearchSource.YOUTUBE_MUSIC
            settled = true
            Snapshot.sendApplyNotifications()
        }
        assertWarningAbsentFor(frames = 40)
    }

    @Test
    fun `a signed out netease default shows the warning once the source settles`() {
        var settled by mutableStateOf(false)
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            Column(Modifier.width(PAGE_WIDTH)) {
                ExploreHeaderSourceNotice(
                    selectedSearchSource = SearchSource.NETEASE,
                    isNeteaseLoggedIn = false,
                    sourceSettled = settled
                )
            }
        }
        assertWarningAbsentFor(frames = 3)

        composeRule.runOnIdle {
            settled = true
            Snapshot.sendApplyNotifications()
        }
        composeRule.mainClock.advanceTimeBy(2_000L)
        composeRule.onNodeWithText(warningText()).assertIsDisplayed()
    }

    @Test
    fun `leaving netease while signed out collapses the warning instead of dropping it`() {
        var source by mutableStateOf<SearchSource>(SearchSource.NETEASE)
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            Column(Modifier.width(PAGE_WIDTH).testTag(HEADER_TAG)) {
                ExploreHeaderSourceNotice(
                    selectedSearchSource = source,
                    isNeteaseLoggedIn = false,
                    sourceSettled = true
                )
            }
        }
        composeRule.mainClock.advanceTimeByFrame()
        val expandedHeight = headerHeight()
        assertTrue("the signed out warning must start expanded", expandedHeight > 0.dp)

        composeRule.runOnIdle {
            source = SearchSource.BILIBILI
            Snapshot.sendApplyNotifications()
        }
        composeRule.mainClock.advanceTimeBy(100L)
        val collapsingHeight = headerHeight()
        assertTrue(
            "the warning must shrink over several frames, was $collapsingHeight of $expandedHeight",
            collapsingHeight > 0.dp && collapsingHeight < expandedHeight
        )

        composeRule.mainClock.advanceTimeBy(2_000L)
        composeRule.onNodeWithTag(HEADER_TAG).assertHeightIsEqualTo(0.dp)
    }

    @Test
    fun `link page shows the paste hint under its placeholder above the mini player`() {
        composeRule.setContent {
            Box(Modifier.size(PAGE_WIDTH, PAGE_HEIGHT)) {
                ExploreLinkRecognitionPlaceholder(horizontalPadding = 16.dp, bottomPadding = MINI_PLAYER_HEIGHT)
            }
        }

        val placeholder = composeRule.onNodeWithText(
            context.getString(CoreCommonR.string.explore_link_recognition_placeholder)
        ).getUnclippedBoundsInRoot()
        val hint = composeRule.onNodeWithText(
            context.getString(CoreCommonR.string.explore_link_input_hint)
        ).getUnclippedBoundsInRoot()

        assertTrue("hint must sit below the placeholder", hint.top >= placeholder.bottom)
        assertTrue("hint must stay clear of the mini player", hint.bottom <= PAGE_HEIGHT - MINI_PLAYER_HEIGHT)
        val column = composeRule.onNodeWithTag(EXPLORE_LINK_PLACEHOLDER_TAG).getUnclippedBoundsInRoot()
        assertDpEquals(PAGE_WIDTH, column.width)
        assertTrue("hint must respect the page padding", hint.left >= 16.dp && hint.right <= PAGE_WIDTH - 16.dp)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land")
    fun `tablet link page keeps the hint card at a readable centred width`() {
        composeRule.setContent {
            Box(Modifier.fillMaxSize().testTag(ROOT_TAG)) {
                ExploreLinkRecognitionPlaceholder(horizontalPadding = 28.dp, bottomPadding = MINI_PLAYER_HEIGHT)
            }
        }

        val root = composeRule.onNodeWithTag(ROOT_TAG).getUnclippedBoundsInRoot()
        val column = composeRule.onNodeWithTag(EXPLORE_LINK_PLACEHOLDER_TAG).getUnclippedBoundsInRoot()
        assertDpEquals(ExploreLinkPlaceholderMaxWidth, column.width)
        assertDpEquals((root.width - ExploreLinkPlaceholderMaxWidth) / 2, column.left)
    }

    private fun warningText(): String = context.getString(CoreCommonR.string.netease_login_required_search)

    private fun assertWarningAbsentFor(frames: Int) {
        repeat(frames) {
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.onNodeWithText(warningText()).assertDoesNotExist()
        }
    }

    private fun headerHeight(): Dp =
        composeRule.onNodeWithTag(HEADER_TAG).getUnclippedBoundsInRoot().height

    private fun assertDpEquals(expected: Dp, actual: Dp) {
        assertEquals(expected.value, actual.value, 0.5f)
    }

    private companion object {
        const val HEADER_TAG = "explore-header-notice"
        const val ROOT_TAG = "explore-link-page"
        val PAGE_WIDTH = 300.dp
        val PAGE_HEIGHT = 240.dp
        val MINI_PLAYER_HEIGHT = 80.dp
    }
}
