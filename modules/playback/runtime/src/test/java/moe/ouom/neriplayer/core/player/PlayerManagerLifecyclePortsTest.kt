package moe.ouom.neriplayer.core.player

import moe.ouom.neriplayer.core.player.lifecycle.PlayerManagerReleasePort
import moe.ouom.neriplayer.core.player.lifecycle.engine.PlayerManagerPlaybackEngineFactoryPort
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class PlayerManagerLifecyclePortsTest {
    @Test
    fun `engine factory port creates a fresh listener for each engine`() {
        val port = PlayerManagerPlaybackEngineFactoryPort
        assertNotSame(port.createPlaybackPlayerListener(), port.createPlaybackPlayerListener())
    }

    @Test
    fun `release port clears the published song`() {
        val nowPlaying = PlayerManager.nowPlaying
        val previous = nowPlaying.currentSong.value
        nowPlaying.publishCurrentSong(SongItem(
            id = 1L, name = "Song", artist = "Artist", album = "Album", albumId = 1L,
            durationMs = 0L, coverUrl = null
        ))
        try {
            PlayerManagerReleasePort.clearCurrentSong()
            assertNull(PlayerManager.currentSongFlow.value)
        } finally {
            nowPlaying.publishCurrentSong(previous)
        }
    }

    @Test
    fun `lyric release uses the original player monitor`() {
        PlayerManager.externalLyricOutput.withReleaseMonitor {
            assertTrue(Thread.holdsLock(PlayerManager))
        }
    }
}
