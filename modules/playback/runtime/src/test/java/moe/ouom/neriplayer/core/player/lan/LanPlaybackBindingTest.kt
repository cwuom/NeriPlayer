package moe.ouom.neriplayer.core.player.lan
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lan.LanMessage
import moe.ouom.neriplayer.data.model.lan.LanQueueEdit
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.lanltw.core.LanClock
import moe.ouom.neriplayer.lanltw.core.LanRoomEngine
import moe.ouom.neriplayer.lanltw.core.LanRoomPolicy
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class LanPlaybackBindingTest {
    @After fun cleanup() { LanPlaybackBinding.clear() }
    @Test fun theServiceCanObserveRoomActivityEvenWhenPlaybackRemainsPaused() {
        assertFalse(LanPlaybackBinding.activeFlow.value)
        LanPlaybackBinding.command = { _, _, _ -> }
        assertTrue(LanPlaybackBinding.activeFlow.value)
        assertTrue(PlayerManager.shouldRunPlaybackServiceInForeground())
        LanPlaybackBinding.clear()
        assertFalse(LanPlaybackBinding.activeFlow.value)
    }
    @Test fun safetyPauseInterruptsExternalAudioWithoutRoutingMemberCommands() {
        val interruptions = mutableListOf<String>()
        LanPlaybackBinding.interruptAudio = { interruptions += it }
        assertFalse(LanPlaybackBinding.interrupt())
        LanPlaybackBinding.externalAudio = true
        assertFalse(LanPlaybackBinding.safetyPause(PlaybackCommandSource.LOCAL))
        assertTrue(LanPlaybackBinding.safetyPause(PlaybackCommandSource.LOCAL_SAFETY))
        assertTrue(LanPlaybackBinding.interrupt("OUTPUT"))
        assertEquals(listOf("AUDIO_SUSPENDED", "OUTPUT"), interruptions)
    }
    @Test fun remoteScheduledCommandsNeverLoopBackIntoRoomRequests() {
        val requests = mutableListOf<String>()
        LanPlaybackBinding.command = { intent, _, _ -> requests += intent }
        assertFalse(LanPlaybackBinding.route("PLAY_PAUSE", PlaybackCommandSource.REMOTE_SYNC, null, 0.0))
        assertTrue(LanPlaybackBinding.route("PAUSE", PlaybackCommandSource.LOCAL, null, 0.0))
        assertEquals(listOf("PAUSE"), requests)
        LanPlaybackBinding.clear()
        assertFalse(LanPlaybackBinding.route("PAUSE", PlaybackCommandSource.LOCAL, null, 0.0))
    }

    @Test fun clearingTheHostQueuePausesTheRoom() {
        val requests = mutableListOf<String>()
        LanPlaybackBinding.isHost = { true }
        LanPlaybackBinding.command = { intent, _, _ -> requests += intent }

        LanPlaybackBinding.onQueueCleared()

        assertEquals(listOf("PAUSE"), requests)
    }

    @Test fun clearingAGuestQueueInterruptsOnlyTheLocalAudio() {
        val requests = mutableListOf<String>()
        var interrupted = 0
        LanPlaybackBinding.externalAudio = true
        LanPlaybackBinding.command = { intent, _, _ -> requests += intent }
        LanPlaybackBinding.interruptAudio = { interrupted++ }

        LanPlaybackBinding.onQueueCleared()

        assertEquals(1, interrupted)
        assertTrue(requests.isEmpty())
    }

    @Test fun longMetadataInAnotherQueueEntryCannotBlockTheCurrentSong() {
        val normal = SongItem(1, "Song", "Artist", "Album", 0, 180_000, null,
            channelId = "netease", audioId = "1")
        val longText = "x".repeat(513)
        val imported = normal.copy(id = 2, audioId = "2", customName = longText,
            customArtist = longText, album = longText, durationMs = -1)
        val tracks = listOf(normal, imported).map { requireNotNull(LanPlaybackBinding.track(it)) }
        val sent = mutableListOf<LanMessage>()
        val room = LanRoomEngine("room", "Room", LanClock { 0.0 }) { _, message -> sent += message }
        assertTrue(room.join("host", "Host", true))

        room.request("host", LanMessage("LAN_QUEUE_EDIT", queueEdit = LanQueueEdit("INITIAL",
            tracks = tracks, currentIndex = 0)))

        val accepted = requireNotNull(room.snapshot().queue)
        assertEquals(2, accepted.entries.size)
        assertEquals("netease:1", accepted.entries.first { it.id == accepted.currentId }.track.stableKey)
        assertTrue(tracks.all { LanRoomPolicy.validIdentity(it) && LanRoomPolicy.validMetadata(it) })
        assertFalse(sent.any { it.type == "LAN_ERROR" })
        val projected = accepted.entries[1].track
        assertEquals("netease:2", projected.stableKey)
        assertEquals("2", projected.audioId)
        assertEquals("x".repeat(512), projected.name)
        assertEquals("x".repeat(512), projected.artist)
        assertEquals("x".repeat(512), projected.album)
        assertEquals(0L, projected.durationMs)
        assertEquals(longText, imported.customName)
        assertEquals(longText, imported.customArtist)
        assertEquals(longText, imported.album)
        assertEquals(-1L, imported.durationMs)
    }

    @Test fun sharedMetadataTruncationPreservesUnicodeCharactersAtTheBoundary() {
        val text = "x".repeat(511) + "\uD83D\uDE00" + "tail"
        val song = SongItem(1, text, text, text, 0, 180_000, null,
            channelId = "netease", audioId = "1")

        val track = requireNotNull(LanPlaybackBinding.track(song))

        assertEquals("x".repeat(511), track.name)
        assertEquals("x".repeat(511), track.artist)
        assertEquals("x".repeat(511), track.album)
        assertEquals("netease:1", track.stableKey)
        assertEquals(text, song.name)
    }
}
