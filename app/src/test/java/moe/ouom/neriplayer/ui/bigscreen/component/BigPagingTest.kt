package moe.ouom.neriplayer.ui.bigscreen.component

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isFocusable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.i18n.UiText
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [28, 35], qualifiers = "w960dp-h540dp-land")
class BigPagingTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private var count by mutableIntStateOf(6)
    private var available by mutableStateOf(true)
    private var loading by mutableStateOf(false)
    private var error by mutableStateOf<UiText?>(null)
    private var page by mutableStateOf<Int?>(null)
    private var requests = 0
    private lateinit var input: InputModeManager

    @Before
    fun showList() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        rule.setContent {
            input = LocalInputModeManager.current
            val state = rememberLazyListState()
            val more = BigMore(
                available, loading,
                load = {
                    requests++
                    error = null
                    loading = true
                },
                error = error, page = page
            )
            val paging = rememberBigPaging("list", count, more, state::nearEnd)
            LazyColumn(state = state) {
                items(count, key = { it }) { index ->
                    BigOptionRow("Song $index", {}, modifier = with(paging) { Modifier.testTag("song$index").landing(index) })
                }
                if (paging.stalled && available) item(key = "retry") {
                    BigRetryMore(paging, count, more, Modifier.fillMaxWidth().testTag("retry"))
                }
            }
        }
        rule.runOnIdle { input.requestInputMode(InputMode.Keyboard) }
    }

    private fun pressRetry() {
        rule.onNode(isFocusable() and hasAnyAncestor(hasTestTag("retry"))).requestFocus()
        rule.onRoot().performKeyInput { pressKey(Key.DirectionCenter) }
        rule.waitForIdle()
    }

    private fun finish(added: Int) {
        rule.runOnIdle {
            count += added
            page = page?.plus(1)
            loading = false
        }
        rule.waitForIdle()
    }

    @Test
    fun aFailedPageIsNotRequestedAgainByItself() {
        rule.waitForIdle()
        assertEquals(1, requests)
        finish(added = 0)
        rule.mainClock.advanceTimeBy(3_000)
        rule.waitForIdle()
        assertEquals(1, requests)
        rule.onNodeWithTag("retry").assertExists()
    }

    @Test
    fun retryingContinuesAtTheFirstNewSong() {
        finish(added = 0)
        pressRetry()
        assertEquals(2, requests)
        finish(added = 30)
        rule.onNodeWithTag("song6").assertIsFocused()
        rule.onNodeWithTag("retry").assertDoesNotExist()
    }

    /** 有的平台一次给好几页，中间断了就直接说失败，不是列表自己去要的 */
    @Test
    fun aReportedFailureOffersTheRetryWithItsReason() {
        rule.runOnIdle { error = UiText.Literal("No connection") }
        finish(added = 1)
        rule.mainClock.advanceTimeBy(3_000)
        rule.waitForIdle()
        assertEquals(1, requests)
        rule.onNodeWithText("No connection").assertExists()

        pressRetry()
        assertEquals(2, requests)
        rule.onNodeWithText("No connection").assertDoesNotExist()
    }

    @Test
    fun pagesKeepComingWhileTheListIsShort() {
        rule.waitForIdle()
        finish(added = 1)
        assertEquals(2, requests)
        rule.runOnIdle { available = false }
        finish(added = 1)
        assertEquals(2, requests)
    }

    /** 第一页已经在列表里，正在取第二页 */
    private fun startCountingPages() {
        rule.runOnIdle {
            page = 1
            loading = false
            requests = 0
        }
        rule.waitForIdle()
        assertEquals(1, requests)
    }

    /** 模组把一整页都拿掉了，那一页还是取到了的 */
    @Test
    fun aPageWithNothingToShowIsNotAFailure() {
        startCountingPages()
        finish(added = 0)
        assertEquals(2, requests)
        rule.onNodeWithTag("retry").assertDoesNotExist()
        rule.runOnIdle { error = UiText.Literal("No connection") }
        rule.runOnIdle { loading = false }
        rule.waitForIdle()
        assertEquals("a real failure still waits", 2, requests)
        rule.onNodeWithText("No connection").assertExists()
    }

    @Test
    fun aRunOfEmptyPagesStopsAndGoesOnWhenAsked() {
        startCountingPages()
        repeat(5) { finish(added = 0) }
        rule.mainClock.advanceTimeBy(3_000)
        rule.waitForIdle()
        assertEquals(5, requests)
        rule.onNodeWithText(rule.activity.getString(CoreCommonR.string.artist_load_more)).assertExists()

        pressRetry()
        assertEquals(6, requests)
        finish(added = 0)
        assertEquals("it goes on by itself again", 7, requests)
        rule.onNode(isFocusable() and hasAnyAncestor(hasTestTag("retry"))).assertIsFocused()
        finish(added = 30)
        rule.onNodeWithTag("song6").assertIsFocused()
        rule.onNodeWithTag("retry").assertDoesNotExist()
    }
}
