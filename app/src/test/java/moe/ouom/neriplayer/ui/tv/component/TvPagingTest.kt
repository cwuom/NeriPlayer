package moe.ouom.neriplayer.ui.tv.component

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
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [28, 35], qualifiers = "w960dp-h540dp-land")
class TvPagingTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private var count by mutableIntStateOf(6)
    private var available by mutableStateOf(true)
    private var loading by mutableStateOf(false)
    private var requests = 0
    private lateinit var input: InputModeManager

    @Before
    fun showList() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        rule.setContent {
            input = LocalInputModeManager.current
            val state = rememberLazyListState()
            val more = TvMore(available, loading) {
                requests++
                loading = true
            }
            val paging = rememberTvPaging("list", count, more, state::nearEnd)
            LazyColumn(state = state) {
                items(count, key = { it }) { index ->
                    TvOptionRow("Song $index", {}, modifier = with(paging) { Modifier.testTag("song$index").landing(index) })
                }
                if (paging.stalled && available) item(key = "retry") {
                    TvButton("Retry", { paging.retry(count, more.load) }, modifier = Modifier.fillMaxWidth().testTag("retry"))
                }
            }
        }
        rule.runOnIdle { input.requestInputMode(InputMode.Keyboard) }
    }

    private fun finish(added: Int) {
        rule.runOnIdle {
            count += added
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
        rule.onNodeWithTag("retry").requestFocus()
        rule.onRoot().performKeyInput { pressKey(Key.DirectionCenter) }
        rule.waitForIdle()
        assertEquals(2, requests)
        finish(added = 30)
        rule.onNodeWithTag("song6").assertIsFocused()
        rule.onNodeWithTag("retry").assertDoesNotExist()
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
}
