package moe.ouom.neriplayer.core.player.hold

import android.app.Application
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.heartbeat.DislikesFixture
import moe.ouom.neriplayer.core.player.heartbeat.dislikedSong
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.policy.network.PLAYBACK_NETWORK_RESUME_WINDOW_MS
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.state.PlaybackResumeOwner
import moe.ouom.neriplayer.core.player.testing.FakeExoPlayer
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.PlayerEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], manifest = Config.NONE)
class PlaybackStorageHoldTest {
    @Test
    fun `ejecting the card stops the song, frees its file and continues at the same place`() = holdTest {
        play(cardSong(1))

        hold.onVolumeEvent(StorageVolumeEvent.Ejecting(CARD))
        // 弹出、卸载、移除会接连到达
        hold.onVolumeEvent(StorageVolumeEvent.Ejecting(CARD))

        assertEquals(listOf("pause:storage_ejected:LOCAL_SAFETY:flush=true"), transport.commands)
        assertEquals(listOf(CoreCommonR.string.player_playback_waiting_for_storage), transport.notices)
        assertEquals(1L to 42_000L, port.remembered)

        port.mounted += CARD
        hold.onVolumeEvent(StorageVolumeEvent.Mounted(CARD))
        scope.runCurrent()

        assertEquals("play:LOCAL:42000", transport.commands.last())
        assertEquals(2, transport.commands.size)
    }

    @Test
    fun `playback waits until the song can really be read again`() = holdTest {
        play(cardSong(1))
        hold.onVolumeEvent(StorageVolumeEvent.Ejecting(CARD))
        port.readable = false

        hold.onVolumeEvent(StorageVolumeEvent.Mounted(CARD))
        scope.advanceTimeBy(5_000)
        assertEquals(1, transport.commands.size)

        port.readable = true
        scope.advanceTimeBy(1_000)
        assertEquals("play:LOCAL:42000", transport.commands.last())
    }

    @Test
    fun `a large card that needs minutes for its scan still continues`() = holdTest {
        play(cardSong(1))
        hold.onVolumeEvent(StorageVolumeEvent.Ejecting(CARD))
        port.readable = false
        hold.onVolumeEvent(StorageVolumeEvent.Mounted(CARD))
        scope.advanceTimeBy(5 * 60_000)
        assertEquals(1, transport.commands.size)

        port.readable = true
        scope.advanceTimeBy(6_000)
        assertEquals("play:LOCAL:42000", transport.commands.last())
    }

    @Test
    fun `a card that gives the song back too late does not start anything`() = holdTest {
        play(cardSong(1))
        hold.onVolumeEvent(StorageVolumeEvent.Ejecting(CARD))
        port.readable = false
        hold.onVolumeEvent(StorageVolumeEvent.Mounted(CARD))
        scope.advanceTimeBy(60_000)
        ShadowSystemClock.advanceBy(Duration.ofMillis(PLAYBACK_NETWORK_RESUME_WINDOW_MS + 1))
        port.readable = true
        scope.advanceTimeBy(60_000)

        assertEquals(1, transport.commands.size)
    }

    @Test
    fun `a media library song without a path is recognised by the volume it plays from`() = holdTest {
        val song = song(5, null).copy(mediaUri = "content://media/external/audio/media/5")
        play(song, url = song.mediaUri)
        hold.onVolumeEvent(StorageVolumeEvent.Ejecting(CARD))
        assertTrue("nothing of this song is open on the card", transport.commands.isEmpty())

        port.openOn = CARD
        hold.onVolumeEvent(StorageVolumeEvent.Ejecting(CARD))
        assertEquals(5L to 42_000L, port.remembered)
        port.mounted += CARD
        hold.onVolumeEvent(StorageVolumeEvent.Mounted(CARD))
        scope.runCurrent()
        assertEquals("play:LOCAL:42000", transport.commands.last())
    }

    @Test
    fun `a room that took over the audio is not paused, only the local file is released`() = holdTest {
        play(cardSong(1))
        resume.updateResumeRequested(false)
        transport.roomAudio = true

        hold.onVolumeEvent(StorageVolumeEvent.Ejecting(CARD))

        assertTrue(transport.commands.isEmpty())
        assertTrue(transport.notices.isEmpty())
        assertEquals(1, fake.commands.count { it == "stop" })
        assertEquals(1L to 42_000L, port.remembered)
    }

    @Test
    fun `the message names the time the player really waits`() {
        val text = ApplicationProvider.getApplicationContext<Application>()
            .getString(CoreCommonR.string.player_playback_waiting_for_storage)
        assertTrue(text, "${PLAYBACK_NETWORK_RESUME_WINDOW_MS / 60_000}" in text)
    }

    @Test
    fun `another volume and songs elsewhere are left alone`() = holdTest {
        play(cardSong(1))
        hold.onVolumeEvent(StorageVolumeEvent.Ejecting("/storage/AAAA-BBBB"))
        play(phoneSong(2))
        hold.onVolumeEvent(StorageVolumeEvent.Ejecting(CARD))
        // 卡里的歌改为在线播放时不占用卡上的文件
        play(cardSong(3), url = "https://example.com/song.mp3")
        hold.onVolumeEvent(StorageVolumeEvent.Ejecting(CARD))

        assertTrue(transport.commands.isEmpty())
    }

    @Test
    fun `a downloaded online song is recognised by the address it plays from`() = holdTest {
        play(onlineSong(1), url = "content://com.android.externalstorage.documents/tree/1234-5678%3ANeri/document/1234-5678%3ANeri%2Fa.mp3")

        hold.onVolumeEvent(StorageVolumeEvent.Ejecting(CARD))

        assertEquals(1, transport.commands.size)
    }

    @Test
    fun `a paused song gives its file back without a message and is not started later`() = holdTest {
        play(cardSong(1))
        resume.updateResumeRequested(false)

        hold.onVolumeEvent(StorageVolumeEvent.Ejecting(CARD))
        hold.onVolumeEvent(StorageVolumeEvent.Ejecting(CARD))
        hold.onVolumeEvent(StorageVolumeEvent.Mounted(CARD))
        scope.advanceTimeBy(60_000)

        assertEquals(listOf("pause:storage_ejected_while_paused:LOCAL_SAFETY:flush=true"), transport.commands)
        assertTrue(transport.notices.isEmpty())
        assertEquals(1L to 42_000L, port.remembered)
    }

    @Test
    fun `an idle player keeps its restored progress when the card goes away`() = holdTest {
        play(cardSong(1))
        resume.updateResumeRequested(false)
        fake.playbackState = Player.STATE_IDLE

        hold.onVolumeEvent(StorageVolumeEvent.Ejecting(CARD))

        assertTrue(transport.commands.isEmpty())
    }

    @Test
    fun `another song, a manual play or a long wait ends the hold`() = holdTest {
        play(cardSong(1))
        hold.onVolumeEvent(StorageVolumeEvent.Ejecting(CARD))
        play(phoneSong(2))
        hold.onVolumeEvent(StorageVolumeEvent.Mounted(CARD))
        scope.runCurrent()
        assertEquals(1, transport.commands.size)

        play(cardSong(3))
        hold.onVolumeEvent(StorageVolumeEvent.Ejecting(CARD))
        ShadowSystemClock.advanceBy(Duration.ofMillis(PLAYBACK_NETWORK_RESUME_WINDOW_MS + 1))
        hold.onVolumeEvent(StorageVolumeEvent.Mounted(CARD))
        scope.runCurrent()
        assertEquals(2, transport.commands.size)
        assertTrue(transport.commands.none { it.startsWith("play") })
    }

    @Test
    fun `a failed start waits only when nothing else in the queue can play`() = holdTest {
        play(cardSong(1))
        port.queue = listOf(cardSong(1), cardSong(2), phoneSong(3))
        assertFalse(hold.holdIfVolumeMissing("start", canSkip = true))
        port.queue = listOf(cardSong(1), onlineSong(2))
        assertFalse(hold.holdIfVolumeMissing("start", canSkip = true))
        assertTrue(transport.commands.isEmpty())

        port.queue = listOf(cardSong(1), cardSong(2))
        assertTrue(hold.holdIfVolumeMissing("start", canSkip = true))
        assertEquals(listOf("pause:storage_missing:start:LOCAL_SAFETY:flush=true"), transport.commands)
    }

    @Test
    fun `a disliked song elsewhere is no reason to give up on the card`() = holdTest {
        play(cardSong(1))
        port.queue = listOf(cardSong(1), phoneSong(2), cardSong(3))
        DislikesFixture(dislikedSong(phoneSong(2))).installedDuring {
            assertTrue(hold.holdIfVolumeMissing("start", canSkip = true))
        }
    }

    @Test
    fun `a song that breaks off waits for its card even in a mixed queue`() = holdTest {
        play(cardSong(1))
        port.queue = listOf(cardSong(1), phoneSong(2))

        assertTrue(hold.holdIfVolumeMissing("player_error", canSkip = false))
    }

    @Test
    fun `other failures keep the old handling`() = holdTest {
        play(cardSong(1))
        port.mounted += CARD
        assertFalse(hold.holdIfVolumeMissing("player_error", canSkip = false))
        port.mounted.clear()
        resume.updateResumeRequested(false)
        assertFalse(hold.holdIfVolumeMissing("player_error", canSkip = false))
        play(phoneSong(2))
        assertFalse(hold.holdIfVolumeMissing("player_error", canSkip = false))
        play(onlineSong(3))
        assertFalse(hold.holdIfVolumeMissing("player_error", canSkip = false))

        assertTrue(transport.commands.isEmpty())
    }

    @Test
    fun `a room listener continues without broadcasting`() = holdTest {
        play(cardSong(1))
        transport.roomRestricted = true
        hold.onVolumeEvent(StorageVolumeEvent.Ejecting(CARD))
        hold.onVolumeEvent(StorageVolumeEvent.Mounted(CARD))
        scope.runCurrent()

        assertEquals("play:LOCAL_SAFETY:42000", transport.commands.last())
    }

    private fun holdTest(block: Harness.() -> Unit) = runTest { Harness(this).block() }

    private class Harness(val scope: TestScope) {
        val fake = FakeExoPlayer()
        val resume = PlaybackResumeOwner {}
        val port = FakeStoragePort()
        private val attempt = PlaybackAttemptOwner(Any()) { 0L }
        private val nowPlaying = NowPlayingStateOwner()
        val transport = FakeTransport { reason ->
            resume.updateResumeRequested(false)
            attempt.advanceRequestToken()
            fake.playbackState = Player.STATE_IDLE
            reason
        }
        private val engine = PlayerEngineHandles { scope }.apply {
            installForTest(application = ApplicationProvider.getApplicationContext<Application>(), player = fake.player)
        }
        val hold = PlaybackStorageHold(
            HeldPlayback(engine, nowPlaying, PlaybackStatusOwner(), resume, attempt, transport), port
        ) { scope }

        fun play(song: SongItem, url: String? = null) {
            attempt.advanceRequestToken()
            nowPlaying.publishCurrentSong(song)
            port.currentSong = song
            port.playingUrl = url
            fake.playbackState = Player.STATE_READY
            fake.positionMs = 42_000L
            resume.updateResumeRequested(true)
        }
    }

    private class FakeTransport(private val onPause: (String) -> String) : HeldPlaybackPort {
        val commands = mutableListOf<String>()
        val notices = mutableListOf<Int>()
        var roomRestricted = false
        var roomAudio = false

        override fun pauseImpl(forcePersist: Boolean, commandSource: PlaybackCommandSource, allowFadeOut: Boolean, debugReason: String, flushPlayerOutput: Boolean) {
            commands += "pause:${onPause(debugReason)}:$commandSource:flush=$flushPlayerOutput"
        }

        override fun playImpl(commandSource: PlaybackCommandSource, resumePositionOverrideMs: Long?) {
            commands += "play:$commandSource:$resumePositionOverrideMs"
        }

        override fun postPlayerEvent(event: PlayerEvent) = assertTrue(event is PlayerEvent.ShowNotice)
        override fun getLocalizedString(resId: Int): String = "text".also { notices += resId }
        override fun isLocalRoomControlRestricted(): Boolean = roomRestricted
        override fun isRoomAudioActive(): Boolean = roomAudio
    }

    private class FakeStoragePort : PlaybackStorageHoldPort {
        override var currentSong: SongItem? = null
        override var playingUrl: String? = null
        override var queue: List<SongItem> = emptyList()
        val mounted = mutableSetOf<String>()
        var readable = true
        var openOn: String? = null
        var remembered: Pair<Long, Long>? = null

        override fun isVolumeMounted(root: String): Boolean = root in mounted
        override fun isPlayingFromVolume(song: SongItem, volumeRoot: String): Boolean = openOn == volumeRoot
        override suspend fun isSourceReadable(song: SongItem): Boolean = readable
        override fun rememberPosition(song: SongItem, positionMs: Long) {
            remembered = song.id to positionMs
        }
    }

    private companion object {
        const val CARD = "/storage/1234-5678"

        fun cardSong(id: Long) = song(id, "$CARD/Music/$id.flac")
        fun phoneSong(id: Long) = song(id, "/storage/emulated/0/Music/$id.flac")
        fun onlineSong(id: Long) = song(id, null)

        fun song(id: Long, path: String?) = SongItem(
            id = id, name = "Song $id", artist = "Artist", album = "Album", albumId = 0L,
            durationMs = 180_000L, coverUrl = null, localFilePath = path
        )
    }
}
