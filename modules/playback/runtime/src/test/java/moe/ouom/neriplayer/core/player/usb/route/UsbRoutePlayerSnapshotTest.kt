package moe.ouom.neriplayer.core.player.usb.route

import android.os.Looper
import androidx.media3.common.Player
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.testing.FakeExoPlayer
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

class UsbRoutePlayerSnapshotTest {
    private val live = mirroredUsbRoutePlayerSnapshot("song", 1_000L, true) { Triple(true, true, Player.STATE_READY) }
    private val mirrored = mirroredUsbRoutePlayerSnapshot("song", 2_000L, false) { Triple(true, true, Player.STATE_READY) }

    @Test
    fun `uninitialized player never reads player state`() {
        var touched = false
        val snapshot = selectUsbRoutePlayerSnapshot(
            initialized = false,
            onPlayerThread = { touched = true; true },
            live = { touched = true; live },
            mirrored = { touched = true; mirrored }
        )

        assertSame(UsbRoutePlayerSnapshot.Uninitialized, snapshot)
        assertFalse(touched)
    }

    @Test
    fun `player thread reads the live player`() {
        assertSame(live, selectUsbRoutePlayerSnapshot(true, { true }, { live }, { mirrored }))
    }

    @Test
    fun `audio sink thread uses mirrored state instead of the player`() {
        val snapshot = selectUsbRoutePlayerSnapshot(
            initialized = true,
            onPlayerThread = { false },
            live = { error("ExoPlayer must not be read off its application thread") },
            mirrored = { mirrored }
        )

        assertSame(mirrored, snapshot)
    }

    @Test
    fun `mirrored state describes the single current item`() {
        val withSong = mirroredUsbRoutePlayerSnapshot("song", 42L, true) { Triple(true, false, Player.STATE_BUFFERING) }
        assertEquals(1, withSong.mediaItemCount)
        assertEquals(0, withSong.mediaItemIndex)
        assertEquals(42L, withSong.positionMs)
        assertEquals(true, withSong.playWhenReady)
        assertEquals(Player.STATE_BUFFERING, withSong.playbackState)

        val empty = mirroredUsbRoutePlayerSnapshot(null, 0L, false) { error("transport not requested") }
        assertFalse(empty.hasMediaItem)
        assertEquals(0, empty.mediaItemCount)
        assertFalse(empty.playWhenReady)
        assertEquals(Player.STATE_IDLE, empty.playbackState)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class UsbRoutePlayerSnapshotsTest {
    private val engine = PlayerEngineHandles { error("不应启动缓存迁移") }
    private val nowPlaying = NowPlayingStateOwner()
    private val status = PlaybackStatusOwner()
    private val snapshots = UsbRoutePlayerSnapshots(engine, nowPlaying, status)

    @Test
    fun `live snapshots only include transport when requested`() {
        assertSame(UsbRoutePlayerSnapshot.Uninitialized, snapshots.usbRoutePlayerSnapshot())

        val fake = FakeExoPlayer().apply {
            positionMs = 321L
            playWhenReady = true
            isPlaying = true
            playbackState = Player.STATE_READY
        }
        `when`(fake.player.applicationLooper).thenReturn(requireNotNull(Looper.myLooper()))
        engine.installForTest(player = fake.player)

        assertEquals(UsbRoutePlayerSnapshot(true, true, 1, 0, 321L, true, true, Player.STATE_READY),
            snapshots.usbRoutePlayerSnapshot(includeTransportState = true))
        assertEquals(UsbRoutePlayerSnapshot(true, true, 1, 0, 321L, false, false, Player.STATE_IDLE),
            snapshots.usbRoutePlayerSnapshot())

        fake.mediaItem = null
        assertFalse(snapshots.usbRoutePlayerSnapshot().hasMediaItem)
    }

    @Test
    fun `off-thread transport snapshots read the injected playback owners`() {
        val fake = FakeExoPlayer().apply { positionMs = 999L }
        val playerLooper = mock(Looper::class.java)
        `when`(fake.player.applicationLooper).thenReturn(playerLooper)
        engine.installForTest(player = fake.player)
        nowPlaying.publishCurrentSong(
            SongItem(id = 1L, name = "Song", artist = "Artist", album = "Album", albumId = 1L,
                durationMs = 2_000L, coverUrl = null)
        )
        nowPlaying.publishPlayWhenReady(true)
        nowPlaying.publishPlayerPlaybackState(Player.STATE_READY)
        status.publishPlaying(PlaybackStatusWriter.ENGINE, true)
        status.publishPosition(PlaybackStatusWriter.ENGINE, 456L)

        assertEquals(UsbRoutePlayerSnapshot(true, true, 1, 0, 456L, true, true, Player.STATE_READY),
            snapshots.usbRoutePlayerSnapshot(includeTransportState = true))
    }
}
