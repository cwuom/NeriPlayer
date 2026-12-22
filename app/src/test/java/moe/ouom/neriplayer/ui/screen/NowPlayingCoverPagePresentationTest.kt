package moe.ouom.neriplayer.ui.screen

import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingImmersiveCoverSize
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingTrackIdentityLayout
import moe.ouom.neriplayer.ui.screen.nowplaying.resolveNowPlayingCoverPagePresentation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NowPlayingCoverPagePresentationTest {
    @Test
    fun `regular mode keeps the existing portrait spacing`() {
        val regular = resolveNowPlayingCoverPagePresentation(immersiveMode = false)

        assertEquals(8.dp, regular.beforeCoverSpacing)
        assertEquals(16.dp, regular.afterCoverSpacing)
        assertNull(regular.preferredCoverSize)
        assertEquals(NowPlayingTrackIdentityLayout.Expanded, regular.trackIdentityLayout)
    }

    @Test
    fun `immersive mode expands artwork`() {
        val immersive = resolveNowPlayingCoverPagePresentation(immersiveMode = true)

        assertEquals(16.dp, immersive.beforeCoverSpacing)
        assertEquals(28.dp, immersive.afterCoverSpacing)
        assertEquals(NowPlayingImmersiveCoverSize, immersive.preferredCoverSize)
        assertEquals(NowPlayingTrackIdentityLayout.LargeCover, immersive.trackIdentityLayout)
    }
}
