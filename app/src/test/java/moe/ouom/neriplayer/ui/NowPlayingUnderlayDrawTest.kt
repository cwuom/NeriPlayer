package moe.ouom.neriplayer.ui

import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import moe.ouom.neriplayer.ui.component.common.PredictiveDismissState
import moe.ouom.neriplayer.ui.animation.SharedCoverFlightState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NowPlayingUnderlayDrawTest {
    @Test
    fun `only a fully settled and visible player covers the underlay`() {
        assertTrue(isNowPlayingUnderlayCovered(true, 0f, null, false, 1f))
        assertFalse(isNowPlayingUnderlayCovered(false, 0f, null, false, 1f))
        assertFalse(isNowPlayingUnderlayCovered(true, 0.2f, null, false, 1f))
        assertFalse(isNowPlayingUnderlayCovered(true, 0f, 0.5f, false, 1f))
        assertFalse(isNowPlayingUnderlayCovered(true, 0f, null, true, 1f))
        assertFalse(isNowPlayingUnderlayCovered(true, 0f, null, false, 0.99f))
        assertFalse(isNowPlayingUnderlayCovered(true, 0f, null, false, null))
    }

    @Test
    fun `theme colours skip their animation only while nothing of the app shows`() {
        val open = mutableStateOf(false)
        val revealing = mutableStateOf(false)
        val morph = mutableFloatStateOf(0f)
        val flight = SharedCoverFlightState()
        val player = AppNowPlayingState(
            show = open,
            overlayMounted = mutableStateOf(true),
            dismissState = PredictiveDismissState(),
            backRevealing = revealing,
            showLyrics = mutableStateOf(false),
            sourceRoute = mutableStateOf(null),
            restoreLyricsAfterAlbumBack = mutableStateOf(false),
            lyricsAlbumRouteObserved = mutableStateOf(false)
        )
        assertFalse(player.coversApp(flight))

        open.value = true
        assertTrue("a layout without the morph covers at once", player.coversApp(flight))
        flight.nowPlayingMorphProgressState = morph
        assertFalse("still growing out of the mini player", player.coversApp(flight))
        morph.floatValue = 1f
        assertTrue(player.coversApp(flight))
        revealing.value = true
        assertFalse(player.coversApp(flight))
    }
}
