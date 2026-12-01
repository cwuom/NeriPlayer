package moe.ouom.neriplayer.core.player.lan.queue

import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lan.LanQueueEdit
import moe.ouom.neriplayer.data.model.lan.LanQueueEntry
import moe.ouom.neriplayer.data.model.lan.LanQueueState
import moe.ouom.neriplayer.data.model.lan.LanMessage
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.lanltw.core.LanClock
import moe.ouom.neriplayer.lanltw.core.LanRoomEngine
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class LanQueueSourceHandoffTest {
    @After fun clear() = LanPlaybackBinding.clear()

    @Test fun theHostsNewPlaylistReplacesAMemberMirrorEvenWhenTheRoomRetainsTheEntryId() {
        val binding = LanPlayerQueueBinding
        val mirror = song(1).copy(matchedLyric = "member mirror")
        val local = song(1).copy(matchedLyric = "host source metadata", streamUrl = "https://m7.music.126.net/host-audio.flac")
        val another = song(2)
        val track = requireNotNull(LanPlaybackBinding.track(mirror))
        val memberQueue = LanQueueState(5, listOf(LanQueueEntry("a", track)), "a")
        binding.accept(memberQueue, true) { mirror }
        LanPlaybackBinding.command = { _, _, _ -> fail("valid queue edits use the queue channel") }
        var request: LanQueueEdit? = null
        binding.onCommand = { request = it }
        assertTrue(binding.playlist(listOf(another, local), 1, PlaybackCommandSource.LOCAL, false))
        val accepted = memberQueue.copy(revision = 6, entries = listOf(
            LanQueueEntry("b", requireNotNull(LanPlaybackBinding.track(another))),
            LanQueueEntry("a", track)))
        assertEquals("REPLACE", request?.type)
        val displayed = binding.accept(accepted, true) { error("the host supplied both original sources") }
        assertSame("an accepted host playlist must replace its previous member mirror", local, displayed[1])
        assertSame(local, binding.source(track))

        val fresh = local.copy(customCoverUrl = "/cache/new-cover.png", userLyricOffsetMs = 37)
        binding.refreshVisibleSongs(listOf(another, fresh))
        val moved = binding.accept(accepted.copy(revision = 7, entries = accepted.entries.reversed()), true) {
            error("sorting must retain the latest source metadata")
        }
        assertSame("a consumed offer must not overwrite later cover and lyric updates", fresh, moved[0])
        assertSame(fresh, binding.source(track))
    }

    @Test fun aNewPlaylistCanRecoverWhenTheInitialQueueWasRejected() {
        val sent = mutableListOf<LanMessage>()
        val room = LanRoomEngine("room", "Room", LanClock { 0.0 }) { _, message -> sent += message }
        assertTrue(room.join("host", "Host", true))
        val invalid = requireNotNull(LanPlaybackBinding.track(song(1))).copy(name = "x".repeat(513))
        room.request("host", LanMessage("LAN_QUEUE_EDIT", queueEdit = LanQueueEdit("INITIAL", tracks = listOf(invalid))))
        assertNull(room.snapshot().queue)
        assertTrue(sent.any { it.type == "LAN_ERROR" })
        sent.clear()
        val replacement = listOf(song(2), song(3))
        LanPlaybackBinding.command = { _, _, _ -> fail("replacement must use an atomic queue edit") }
        LanPlayerQueueBinding.onCommand = { edit ->
            room.request("host", LanMessage("LAN_QUEUE_EDIT", queueEdit = edit))
        }

        assertTrue(LanPlayerQueueBinding.playlist(replacement, 1, PlaybackCommandSource.LOCAL, false))

        val accepted = requireNotNull(room.snapshot().queue)
        assertEquals(listOf("netease:2", "netease:3"), accepted.entries.map { it.track.stableKey })
        assertEquals("netease:3", room.snapshot().playback.track?.stableKey)
        assertTrue(sent.any { it.type == "LAN_HOST_PLAY" })
        val displayed = LanPlayerQueueBinding.accept(accepted, true) { error("the host supplied its original sources") }
        assertSame(replacement[1], displayed[1])
        assertSame(replacement[1], LanPlayerQueueBinding.source(accepted.entries[1].track))
    }

    @Test fun normalizedSharedMetadataRetainsTheFullHostSourceWhenAccepted() {
        val source = song(1).copy(customName = "title".repeat(150), customArtist = "artist".repeat(100),
            album = "album".repeat(150), durationMs = -1, streamUrl = "https://m7.music.126.net/audio.flac")
        val track = requireNotNull(LanPlaybackBinding.track(source))
        val shared = track.copy(name = "title".repeat(102) + "ti", artist = "artist".repeat(85) + "ar",
            album = "album".repeat(102) + "al", durationMs = 0)
        LanPlayerQueueBinding.remember(listOf(source))

        val displayed = LanPlayerQueueBinding.accept(LanQueueState(1, listOf(LanQueueEntry("a", shared)), "a"), true) {
            error("normalizing room metadata must not lose the original host source")
        }

        assertSame(source, displayed.single())
        assertSame(source, LanPlayerQueueBinding.source(shared))
        val fresh = source.copy(matchedLyric = "lyrics loaded after acceptance")
        LanPlayerQueueBinding.refreshVisibleSongs(listOf(fresh))
        val updated = LanPlayerQueueBinding.accept(LanQueueState(2, listOf(LanQueueEntry("a", shared)), "a"), true) {
            error("the consumed initial offer must not replace newer metadata")
        }
        assertSame(fresh, updated.single())
    }

    private fun song(id: Long) = SongItem(id, "Song $id", "Artist", "Album", 0, 180_000, null,
        channelId = "netease", audioId = "$id")
}
