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
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.ui.navigation.miniplayer.LocalMiniPlayerScrollReveal
import moe.ouom.neriplayer.ui.viewmodel.tab.SearchSource
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class ExploreSearchPagerEffectTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val sources = listOf<SearchSource>(SearchSource.NETEASE, SearchSource.BILIBILI, SearchSource.YOUTUBE_MUSIC)
    private var selected by mutableStateOf<SearchSource>(SearchSource.NETEASE)
    private var miniPlayerReveals = 0
    private lateinit var pager: PagerState

    @Test
    fun `another search source brings back the mini player hidden by scrolling`() {
        composeRule.setContent {
            val pagerState = rememberPagerState { sources.size }
            pager = pagerState
            CompositionLocalProvider(LocalMiniPlayerScrollReveal provides { miniPlayerReveals++ }) {
                ExploreSearchPagerEffect(pagerState, sources, selected) { selected = it }
                HorizontalPager(pagerState) { page -> Text("page $page") }
            }
        }
        composeRule.waitForIdle()
        assertEquals("opening the page is not a switch", 0, miniPlayerReveals)

        composeRule.onRoot().performTouchInput { swipeLeft() }
        composeRule.waitForIdle()
        assertEquals(1, pager.currentPage)
        assertEquals(SearchSource.BILIBILI, selected)
        assertEquals(1, miniPlayerReveals)
    }
}
