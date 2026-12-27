package moe.ouom.neriplayer.ui.screen.nowplaying.vinyl

import kotlin.math.abs
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingTrackIdentityLayout
import moe.ouom.neriplayer.ui.screen.nowplaying.PlayerManagerNowPlayingPlaybackSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VinylPageTest {
    private val sizes = VinylPageSizes(smallestDisc = 132, smallestGap = 12, largestTitleGap = 44)

    private fun place(viewport: Int, width: Int, block: Int = 210) = placeVinylPage(viewport, width, 56, block, sizes)

    @Test
    fun theDiscTakesTheWidthOfATallPhone() {
        val page = place(viewport = 795, width = 371)
        assertEquals(795, page.height)
        assertEquals(348, page.disc)
        assertEquals("the title stays close to the record", 44, page.blockTop - page.discTop - page.disc)
        val above = page.discTop - 56
        val below = page.height - page.blockTop - 210
        assertTrue("the room left over is shared: $above and $below", above > 0 && below > 0 && abs(above - below) < 8)
    }

    @Test
    fun aShortPageGetsASmallerDiscAndNoScrolling() {
        val page = place(viewport = 520, width = 320)
        assertEquals(520, page.height)
        assertEquals(520 - 56 - 210 - 24, page.disc)
        assertEquals("the gap under the record", 12, page.blockTop - page.discTop - page.disc)
        assertTrue("everything fits", page.discTop >= 56 && page.blockTop + 210 <= page.height)
    }

    @Test
    fun aPageWithoutRoomScrollsInsteadOfHidingTheDisc() {
        val page = place(viewport = 300, width = 320, block = 260)
        assertEquals(56 + 260 + 132 + 24, page.height)
        assertEquals(132, page.disc)
    }

    @Test
    fun aVeryNarrowWindowStillFits() {
        val page = place(viewport = 700, width = 120)
        assertTrue(page.disc in 1..120)
    }

    @Test
    fun theHeartSitsBesideTheTitleInsteadOfTheTopBar() {
        val vinyl = VinylPlayer(vinylDeckStyle(PlayerManagerNowPlayingPlaybackSource, false), null, VinylSpin(), VinylArm())
        assertTrue(favoriteOnTopBar(null))
        assertFalse(favoriteOnTopBar(vinyl))
        assertTrue("a tablet on its side", vinylTitleInWideLayout(vinyl, phoneLandscape = false))
        assertFalse("already in one row on a phone", vinylTitleInWideLayout(vinyl, phoneLandscape = true))
        assertFalse(vinylTitleInWideLayout(null, phoneLandscape = false))
        assertEquals(NowPlayingTrackIdentityLayout.LargeCover, vinylTitleLayout(compact = false))
        assertEquals(NowPlayingTrackIdentityLayout.Compact, vinylTitleLayout(compact = true))
    }
}
