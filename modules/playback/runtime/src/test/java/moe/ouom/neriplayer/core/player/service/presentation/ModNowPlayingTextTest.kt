package moe.ouom.neriplayer.core.player.service.presentation

import moe.ouom.neriplayer.core.player.metadata.ExternalBluetoothMetadataText
import moe.ouom.neriplayer.core.player.mods.NowPlayingText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ModNowPlayingTextTest {
    private val own = ExternalBluetoothMetadataText(
        title = "Song", artist = "Artist", album = "Album", displayTitle = "Song", displaySubtitle = "Artist", displayDescription = null
    )

    @Test
    fun `text written for another song is not shown`() {
        assertSame(own, own.rewrittenByMods(null, "a", colorOsLyricsEnabled = false))
        assertSame(own, own.rewrittenByMods(NowPlayingText("b", "line", null), "a", colorOsLyricsEnabled = false))
        assertSame(own, own.rewrittenByMods(NowPlayingText("b", "line", null), null, colorOsLyricsEnabled = false))
    }

    @Test
    fun `a line left out stays as it is`() {
        val titled = own.rewrittenByMods(NowPlayingText("a", "line", null), "a", colorOsLyricsEnabled = false)
        assertEquals(own.copy(title = "line", displayTitle = "line"), titled)
        val both = own.rewrittenByMods(NowPlayingText("a", "line", "Song - Artist"), "a", colorOsLyricsEnabled = false)
        assertEquals(own.copy(title = "line", artist = "Song - Artist", displayTitle = "line", displaySubtitle = "Song - Artist"), both)
    }

    @Test
    fun `the names ColorOS matches its lyrics by are kept`() {
        val shown = own.rewrittenByMods(NowPlayingText("a", "line", "more"), "a", colorOsLyricsEnabled = true)
        assertEquals(own.copy(displayTitle = "line", displaySubtitle = "more"), shown)
    }
}
