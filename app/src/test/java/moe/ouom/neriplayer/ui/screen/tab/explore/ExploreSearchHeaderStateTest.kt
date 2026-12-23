package moe.ouom.neriplayer.ui.screen.tab.explore

import androidx.compose.foundation.background
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import moe.ouom.neriplayer.ui.i18n.UiText

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertTopPositionInRootIsEqualTo
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.ui.viewmodel.tab.SearchSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ExploreSearchHeaderStateTest {
    @get:Rule
    val composeRule = createComposeRule()

    private data class SearchContent(
        val query: String = "demo",
        val searching: Boolean = false,
        val error: String? = null,
        val resultCount: Int = 20,
        val source: SearchSource = SearchSource.NETEASE
    )

    private val content = mutableStateOf(SearchContent())
    private lateinit var header: ExploreCollapsingHeaderState

    @Test
    fun loadingSearchExpandsCollapsedHeader() {
        assertHeaderExpands(SearchContent(searching = true))
    }

    @Test
    fun emptySearchExpandsCollapsedHeader() {
        assertHeaderExpands(SearchContent(resultCount = 0))
    }

    @Test
    fun failedSearchExpandsCollapsedHeader() {
        assertHeaderExpands(SearchContent(error = "request failed"))
    }

    @Test
    fun clearingSearchExpandsCollapsedHeader() {
        assertHeaderExpands(SearchContent(query = "", resultCount = 0))
    }

    @Test
    fun updatingSuccessfulResultsKeepsTheHeaderCollapsed() {
        showCollapsedHeader()

        composeRule.runOnIdle { content.value = SearchContent(resultCount = 40) }

        composeRule.onNodeWithTag(HEADER_TAG).assertHeightIsEqualTo(0.dp)
        composeRule.runOnIdle { assertEquals(-header.heightPx.toFloat(), header.offsetPx, 0f) }
    }

    @Test
    fun switchingToBilibiliDefaultContentExpandsCollapsedHeader() {
        assertHeaderExpands(
            initial = SearchContent(query = "", resultCount = 0),
            next = SearchContent(query = "", resultCount = 0, source = SearchSource.BILIBILI)
        )
    }

    @Test
    fun switchingToLinkDefaultContentExpandsCollapsedHeader() {
        assertHeaderExpands(
            initial = SearchContent(query = "", resultCount = 0),
            next = SearchContent(query = "", resultCount = 0, source = SearchSource.LINK_RECOGNITION)
        )
    }

    @Test
    fun switchingScrollableDefaultSourcesKeepsTheHeaderCollapsed() {
        showCollapsedHeader(SearchContent(query = "", resultCount = 0))

        composeRule.runOnIdle {
            content.value = SearchContent(query = "", resultCount = 0, source = SearchSource.YOUTUBE_MUSIC)
        }

        composeRule.onNodeWithTag(HEADER_TAG).assertHeightIsEqualTo(0.dp)
    }

    @Test
    fun switchingSuccessfulSearchSourceKeepsTheHeaderCollapsed() {
        showCollapsedHeader()

        composeRule.runOnIdle { content.value = SearchContent(source = SearchSource.BILIBILI) }

        composeRule.onNodeWithTag(HEADER_TAG).assertHeightIsEqualTo(0.dp)
    }

    @Test
    fun headerTallerThanTheWindowStaysBelowTheSearchFieldAndLeavesRoomToScroll() {
        composeRule.setContent {
            header = rememberExploreCollapsingHeaderState()
            Column(Modifier.size(300.dp, 200.dp)) {
                Box(Modifier.size(300.dp, 60.dp))
                Box(Modifier.testTag(HEADER_TAG).exploreCollapsingHeader(header)) {
                    Box(Modifier.size(300.dp, 180.dp))
                }
                Box(Modifier.testTag(LIST_TAG).fillMaxWidth().weight(1f))
            }
        }

        composeRule.onNodeWithTag(HEADER_TAG).assertTopPositionInRootIsEqualTo(60.dp).assertHeightIsEqualTo(84.dp)
        composeRule.onNodeWithTag(LIST_TAG).assertHeightIsEqualTo(56.dp)

        composeRule.runOnIdle {
            header.connection.onPreScroll(Offset(0f, -header.heightPx.toFloat()), NestedScrollSource.UserInput)
        }
        composeRule.onNodeWithTag(LIST_TAG).assertHeightIsEqualTo(140.dp)
    }

    @Test
    fun aHeaderCutOffByAShallowWindowCanBeDraggedWithoutAnyResults() {
        lateinit var view: View
        composeRule.setContent {
            view = LocalView.current
            ShallowPage(windowHeight = 160.dp)
        }
        composeRule.onNodeWithTag(FILTER_TAG).assertIsNotDisplayed()

        composeRule.onNodeWithTag(HEADER_TAG).performTouchInput { swipe(center, center.copy(y = center.y - 400f), 200) }

        composeRule.onNodeWithTag(FILTER_TAG).assertIsDisplayed()
        composeRule.onNodeWithTag(HEADER_TAG).assertHeightIsEqualTo(48.dp)
        // 刚拖上来的筛选栏要看得见，不能按收起的比例变成透明
        composeRule.runOnIdle {
            val picture = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
            assertEquals(Color.Red.toArgb(), picture.getPixel(view.width / 8, with(composeRule.density) { 90.dp.roundToPx() }))
        }

        composeRule.onNodeWithTag(HEADER_TAG).performTouchInput { swipe(center, center.copy(y = center.y + 400f), 200) }
        composeRule.runOnIdle { assertEquals(0f, header.offsetPx, 0f) }
    }

    @Test
    fun aDraggedHeaderComesBackWhenTheWindowGrowsOrItsContentShrinks() {
        var windowHeight by mutableStateOf(160.dp)
        var tallContent by mutableStateOf(true)
        composeRule.setContent { ShallowPage(windowHeight, if (tallContent) 140.dp else 80.dp) }
        fun dragUp() = composeRule.onNodeWithTag(HEADER_TAG)
            .performTouchInput { swipe(center, center.copy(y = center.y - 400f), 200) }
        dragUp()

        tallContent = false
        composeRule.onNodeWithTag(HEADER_TAG).assertHeightIsEqualTo(48.dp)

        windowHeight = 400.dp
        composeRule.onNodeWithTag(HEADER_TAG).assertHeightIsEqualTo(120.dp)
        composeRule.runOnIdle { assertEquals(0f, header.offsetPx, 0f) }
    }

    @Test
    fun theHeaderLeavesRoomForTheListAboveTheMiniPlayer() {
        var windowHeight by mutableStateOf(300.dp)
        composeRule.setContent { ShallowPage(windowHeight, bottomInset = 64.dp) }

        composeRule.onNodeWithTag(HEADER_TAG).assertHeightIsEqualTo(120.dp)
        composeRule.runOnIdle { assertTrue(header.clipped) }

        // 搜索框下面只剩 104dp，播放器占 64dp，头部和列表平分看得见的 40dp
        windowHeight = 164.dp
        composeRule.onNodeWithTag(HEADER_TAG).assertHeightIsEqualTo(20.dp)
    }

    @Composable
    private fun ShallowPage(windowHeight: Dp, contentHeight: Dp = 140.dp, bottomInset: Dp = 0.dp) {
        header = rememberExploreCollapsingHeaderState()
        Column(Modifier.size(300.dp, windowHeight)) {
            Box(Modifier.size(300.dp, 60.dp))
            Column(Modifier.testTag(HEADER_TAG).exploreCollapsingHeader(header, bottomInset)) {
                Box(Modifier.size(300.dp, contentHeight))
                Box(Modifier.testTag(FILTER_TAG).size(300.dp, 40.dp).background(Color.Red))
            }
        }
    }

    private fun assertHeaderExpands(next: SearchContent, initial: SearchContent = SearchContent()) {
        showCollapsedHeader(initial)

        composeRule.runOnIdle { content.value = next }

        composeRule.onNodeWithTag(HEADER_TAG).assertHeightIsEqualTo(180.dp)
        composeRule.runOnIdle { assertEquals(0f, header.offsetPx, 0f) }
    }

    private fun showCollapsedHeader(initial: SearchContent = SearchContent()) {
        content.value = initial
        composeRule.setContent {
            val current = content.value
            header = rememberExploreSearchCollapsingHeaderState(
                query = current.query,
                source = current.source,
                searching = current.searching,
                searchError = current.error?.let(UiText::Literal),
                hasResults = current.resultCount > 0
            )
            Box(Modifier.width(300.dp).testTag(HEADER_TAG).exploreCollapsingHeader(header)) {
                Box(Modifier.width(300.dp).height(180.dp))
            }
        }
        composeRule.runOnIdle {
            header.connection.onPreScroll(
                Offset(0f, -header.heightPx.toFloat()),
                NestedScrollSource.UserInput
            )
        }
        composeRule.onNodeWithTag(HEADER_TAG).assertHeightIsEqualTo(0.dp)
    }

    private companion object {
        const val HEADER_TAG = "explore-search-header"
        const val LIST_TAG = "explore-search-list"
        const val FILTER_TAG = "explore-search-filter"
    }
}
