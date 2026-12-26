package moe.ouom.neriplayer.ui.bigscreen.search

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.bigscreen.component.BigMore
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.viewmodel.tab.SearchSource
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 模组能拿掉搜到的歌，第一页可能一首都不剩，后面几页却还有 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land")
class BigSearchEmptyTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private var page by mutableIntStateOf(1)
    private var hasMore by mutableStateOf(true)
    private var loading by mutableStateOf(false)
    private var error by mutableStateOf<UiText?>(null)
    private var requests = 0
    private var searches = 0

    private val nothing get() = rule.onNodeWithText(rule.activity.getString(AppR.string.local_library_search_empty))
    private val loadMore get() = rule.onNodeWithText(rule.activity.getString(CoreCommonR.string.artist_load_more))
    private val retry get() = rule.onNodeWithText(rule.activity.getString(AppR.string.home_feed_retry))

    @Before
    fun showResults() {
        rule.setContent {
            val more = BigMore(hasMore, loading, load = {
                requests++
                error = null
                loading = true
            }, error = error, page = page)
            BigSearchEmpty(BigSearchState(more = more), SearchSource.BILIBILI, onRetry = { searches++ }, onLogin = {})
        }
        rule.waitForIdle()
    }

    private fun finish(change: () -> Unit) {
        rule.runOnIdle {
            change()
            loading = false
        }
        rule.waitForIdle()
    }

    @Test
    fun theNextPageIsLoadedBeforeSayingThereIsNothing() {
        assertEquals(1, requests)
        nothing.assertDoesNotExist()
        finish { page++ }
        assertEquals(2, requests)
        nothing.assertDoesNotExist()
        finish {
            page++
            hasMore = false
        }
        assertEquals(2, requests)
        nothing.assertExists()
        loadMore.assertDoesNotExist()
    }

    @Test
    fun afterSeveralEmptyPagesTheUserDecides() {
        repeat(5) { finish { page++ } }
        assertEquals(5, requests)
        nothing.assertExists()
        loadMore.performClick()
        rule.waitForIdle()
        assertEquals(6, requests)
        nothing.assertDoesNotExist()
    }

    @Test
    fun aFailedPageCanBeRetriedWithoutSearchingAgain() {
        finish { error = UiText.Literal("No connection") }
        rule.onNodeWithText("No connection").assertExists()
        assertEquals(1, requests)
        retry.performClick()
        rule.waitForIdle()
        assertEquals(2, requests)
        assertEquals(0, searches)
    }
}
