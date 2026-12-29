package moe.ouom.neriplayer.ui.screen.recognition

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.ui.AppNowPlayingState
import moe.ouom.neriplayer.ui.ProvideUnderlayPlayingBarsVisibility
import moe.ouom.neriplayer.ui.animation.LocalUnderFullPlayer
import moe.ouom.neriplayer.ui.animation.SharedCoverFlightState
import moe.ouom.neriplayer.ui.component.common.PredictiveDismissState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 展开的播放页盖在识曲页上面时，页面自己的生命周期不变，要靠遮挡状态知道该停了 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35])
class UnderFullPlayerTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `the page hears about the full player opening and closing`() {
        val covered = mutableStateOf(false)
        val heard = mutableListOf<String>()
        rule.setContent {
            CompositionLocalProvider(LocalUnderFullPlayer provides covered) {
                UnderFullPlayer(onCovered = { heard += "covered" }, onUncovered = { heard += "back" })
            }
        }
        rule.runOnIdle { assertEquals(emptyList<String>(), heard) }
        covered.value = true
        rule.runOnIdle { assertEquals(listOf("covered"), heard) }
        covered.value = false
        rule.runOnIdle { assertEquals(listOf("covered", "back"), heard) }
    }

    /** 平板的播放页是整页滑上来的，没有手机上那种展开进度 */
    @Test
    fun `the full player of a tablet covers the page as well`() {
        val open = mutableStateOf(false)
        val player = AppNowPlayingState(
            show = open, overlayMounted = mutableStateOf(true), dismissState = PredictiveDismissState(),
            backRevealing = mutableStateOf(false), showLyrics = mutableStateOf(false), sourceRoute = mutableStateOf(null),
            restoreLyricsAfterAlbumBack = mutableStateOf(false), lyricsAlbumRouteObserved = mutableStateOf(false)
        )
        val flight = SharedCoverFlightState()
        var covered = 0
        rule.setContent {
            ProvideUnderlayPlayingBarsVisibility(player, flight) {
                UnderFullPlayer(onCovered = { covered++ }, onUncovered = {})
            }
        }
        rule.runOnIdle { assertEquals(0, covered) }
        open.value = true
        rule.runOnIdle { assertEquals(1, covered) }
    }
}
