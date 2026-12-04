package moe.ouom.neriplayer.core.player.dlna

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.dlna.session.DlnaSessionPlayerHost
import moe.ouom.neriplayer.core.player.dlna.session.PlayerManagerDlnaSessionHostPort
import moe.ouom.neriplayer.core.player.dlna.session.isRequestedLosslessForSong
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DlnaSessionPlayerHostTest {
    @Test
    fun `Bili lossless cast uses only the selected provider quality`() {
        val song = SongItem(
            id = 42, name = "song", artist = "artist", album = "album", albumId = 1,
            durationMs = 60_000, coverUrl = null, channelId = "bilibili", audioId = "42"
        )
        val host = object : DlnaSessionPlayerHost {
            override fun isYouTubeMusicTrack(song: SongItem): Boolean = false
            override fun isBiliTrack(song: SongItem): Boolean = true
            override fun effectiveBiliQuality(): String = "hires"
            override fun effectiveNeteaseQuality(): String = error("unexpected Netease quality read")
            override fun isUsbPlaybackActiveForKeepAlive(): Boolean = error("unexpected keep-alive query")
            override fun isAppInForeground(): Boolean = error("unexpected foreground query")
        }
        assertTrue(isRequestedLosslessForSong(song, host))
    }

    @Test
    fun `DLNA adapter reads the foreground state`() {
        assertEquals(PlayerManager.usbExclusiveAppInForeground, PlayerManagerDlnaSessionHostPort.isAppInForeground())
    }
}
