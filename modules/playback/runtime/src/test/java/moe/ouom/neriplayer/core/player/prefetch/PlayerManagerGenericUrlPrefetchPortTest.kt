package moe.ouom.neriplayer.core.player.prefetch

import androidx.media3.common.Player
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.core.player.lan.PlayerManagerLanHostPort
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class PlayerManagerGenericUrlPrefetchPortTest {
    private val previousState = PlayerManager.playerPlaybackStateFlow.value
    private val previousExternalAudio = LanPlaybackBinding.externalAudio
    private val previousAttempt = PlayerManager.playbackAttempt.snapshotForTest()

    @After
    fun tearDown() {
        LanPlaybackBinding.externalAudio = previousExternalAudio
        PlayerManager.nowPlaying.publishPlayerPlaybackState(previousState)
        PlayerManager.playbackAttempt.restoreForTest(previousAttempt)
    }

    @Test
    fun `room audio of LAN listen together does not retarget the generic prefetch`() = runTest {
        PlayerManager.playbackAttempt.overrideForTest { copy(pendingMediaLoadActive = false) }
        // 一起听时房间音频由 LAN 引擎播放，LanAudioPresentation 经这个端口把 READY 写进本机状态流
        PlayerManagerLanHostPort.publishPlayerPlaybackState(Player.STATE_READY)
        val fake = FakeGenericUrlPrefetchPort(this).apply { playlist = QUEUE }
        val port = object : GenericUrlPrefetchPort by fake {
            override fun isCurrentTrackReady(): Boolean = PlayerManagerGenericUrlPrefetchPort.isCurrentTrackReady()
        }
        val cachePort = FakePrefetchCachePort()
        val demand = PlaybackDemandTracker()
        val owner = GenericUrlPrefetchOwner(
            port = port,
            cachePort = cachePort,
            media = PlayerCacheMediaPrefetcher(cachePort, demand),
            serverPrefetch = ServerMediaPrefetcher(FakeServerMediaPrefetchPort(), cachePort, demand),
            demand = demand,
            clock = { NOW_MS }
        )

        LanPlaybackBinding.externalAudio = true
        owner.retargetNextTrack()
        assertNull("a room queue edit leaves the prefetch slot empty", owner.inFlightKey)
        runCurrent()
        assertTrue("the room's next track is not resolved locally", fake.resolvedSongs.isEmpty())

        LanPlaybackBinding.externalAudio = false
        owner.retargetNextTrack()
        assertEquals("the local player is ready again", "key-2", owner.inFlightKey)
        runCurrent()
        assertEquals(listOf(QUEUE[1]), fake.resolvedSongs)
    }

    private companion object {
        const val NOW_MS = 1_000_000L
        val QUEUE = (1..3).map { id ->
            SongItem(
                id = id.toLong(),
                name = "Song $id",
                artist = "Artist",
                album = "Album",
                albumId = 0L,
                durationMs = 180_000L,
                coverUrl = null
            )
        }
    }
}
