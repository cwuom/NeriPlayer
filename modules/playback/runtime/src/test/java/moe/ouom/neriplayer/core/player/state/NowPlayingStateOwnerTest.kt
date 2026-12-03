package moe.ouom.neriplayer.core.player.state

import androidx.media3.common.Player
import moe.ouom.neriplayer.core.player.LocalPlaylistPlaybackSource
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.AudioDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class NowPlayingStateOwnerTest {
    private val owner = NowPlayingStateOwner()
    private val song = SongItem(
        id = 1L, name = "Song", artist = "Artist", album = "Album", albumId = 0L,
        durationMs = 1_000L, coverUrl = null
    )

    @Test
    fun `starts idle with repeat off and nothing playing`() {
        assertNull(owner.currentSong.value)
        assertFalse(owner.playWhenReady.value)
        assertEquals(Player.STATE_IDLE, owner.playerPlaybackState.value)
        assertFalse(owner.playbackControlPlaying.value)
        assertEquals(Player.REPEAT_MODE_OFF, owner.repeatMode.value)
        assertEquals(Player.REPEAT_MODE_OFF, owner.repeatModeSetting)
        assertNull(owner.currentAudioDevice.value)
        assertFalse(owner.usbExclusivePlaybackPreparing.value)
        assertEquals(0L, owner.queueDisplayRevision.value)
        assertNull(owner.localPlaylistSource)
    }

    @Test
    fun `publish methods write only their own flow`() {
        val device = AudioDevice(name = "Speaker", type = 2)

        owner.publishCurrentSong(song)
        owner.publishPlayWhenReady(true)
        owner.publishPlayerPlaybackState(Player.STATE_READY)
        owner.publishPlaybackControlPlaying(true)
        owner.publishRepeatMode(Player.REPEAT_MODE_ALL)
        owner.publishAudioDevice(device)

        assertSame(song, owner.currentSong.value)
        assertTrue(owner.playWhenReady.value)
        assertEquals(Player.STATE_READY, owner.playerPlaybackState.value)
        assertTrue(owner.playbackControlPlaying.value)
        assertEquals(Player.REPEAT_MODE_ALL, owner.repeatMode.value)
        assertEquals("the effective mode does not change the user setting", Player.REPEAT_MODE_OFF, owner.repeatModeSetting)
        assertSame(device, owner.currentAudioDevice.value)
    }

    @Test
    fun `repeat setting is independent of the published effective mode`() {
        owner.updateRepeatModeSetting(Player.REPEAT_MODE_ONE)

        assertEquals(Player.REPEAT_MODE_ONE, owner.repeatModeSetting)
        assertEquals(Player.REPEAT_MODE_OFF, owner.repeatMode.value)
    }

    @Test
    fun `usb preparing reports only real changes`() {
        assertTrue(owner.markUsbExclusivePlaybackPreparing(true))
        assertFalse(owner.markUsbExclusivePlaybackPreparing(true))
        assertTrue(owner.usbExclusivePlaybackPreparing.value)
        assertTrue(owner.markUsbExclusivePlaybackPreparing(false))
        assertFalse(owner.usbExclusivePlaybackPreparing.value)
    }

    @Test
    fun `queue display revision only grows by one per bump`() {
        owner.bumpQueueDisplayRevision()
        owner.bumpQueueDisplayRevision()
        assertEquals(2L, owner.queueDisplayRevision.value)

        owner.restoreQueueDisplayRevisionForTest(7L)
        owner.bumpQueueDisplayRevision()
        assertEquals(8L, owner.queueDisplayRevision.value)
    }

    @Test
    fun `local playlist source can be bound and cleared`() {
        val source = LocalPlaylistPlaybackSource(playlistId = 3L, songKeys = setOf("a"))

        owner.bindLocalPlaylistSource(source)
        assertSame(source, owner.localPlaylistSource)

        owner.bindLocalPlaylistSource(null)
        assertNull(owner.localPlaylistSource)
    }
}
