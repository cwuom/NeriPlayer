package moe.ouom.neriplayer.ui.screen.tab.explore

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.ui.animation.LocalPageOnScreen
import moe.ouom.neriplayer.ui.viewmodel.tab.SearchSource
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class ExploreBrowseEffectTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private var onScreen by mutableStateOf(false)
    private var account by mutableStateOf("first")
    private val browsed = mutableListOf<String>()

    @Test
    fun `a page built ahead goes online only once it is seen`() {
        composeRule.setContent {
            CompositionLocalProvider(LocalPageOnScreen provides onScreen) {
                ExploreBrowseEffect(true, SEARCH_SOURCE, "catalog", account) { browsed += account }
            }
        }
        composeRule.waitForIdle()
        assertEquals(emptyList<String>(), browsed)

        change { onScreen = true }
        change { onScreen = false }
        change { onScreen = true }
        assertEquals("coming back does not load again", listOf("first"), browsed)

        change { onScreen = false }
        change { account = "second" }
        assertEquals(listOf("first"), browsed)
        change { onScreen = true }
        assertEquals(listOf("first", "second"), browsed)
    }

    /** 选中的来源是正在重新启动的模组，这时点别的来源不能没有反应 */
    @Test
    fun `another source can be chosen while the chosen one is away`() {
        val mod = SearchSource.Mod("a.b")
        var sources by mutableStateOf(listOf(SearchSource.NETEASE, SearchSource.BILIBILI))
        var selected by mutableStateOf<SearchSource>(mod)
        lateinit var pager: PagerState
        lateinit var scope: CoroutineScope
        composeRule.setContent {
            scope = rememberCoroutineScope()
            pager = rememberPagerState { sources.size }
            ExploreSearchPagerEffect(pager, sources, selected) { selected = it }
            HorizontalPager(pager) { Text(sources[it].storageKey) }
        }
        composeRule.waitForIdle()
        assertEquals("nothing was chosen yet", mod, selected)

        change { scope.launch { pager.animateScrollToPage(1) } }
        assertEquals(SearchSource.BILIBILI, selected)
        change { sources = sources + mod }
        assertEquals(SearchSource.BILIBILI, selected)
        assertEquals(1, pager.currentPage)
    }

    private fun change(block: () -> Unit) {
        composeRule.runOnIdle(block)
        composeRule.waitForIdle()
    }

    private companion object {
        val SEARCH_SOURCE = SearchSource.YOUTUBE_MUSIC
    }
}
