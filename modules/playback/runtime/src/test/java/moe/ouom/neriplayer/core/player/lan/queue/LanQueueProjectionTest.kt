package moe.ouom.neriplayer.core.player.lan.queue

import com.google.gson.Gson
import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.core.player.ltw.PlayerListenTogetherSongMapper
import moe.ouom.neriplayer.core.player.persistence.PlaybackQueueLegacyStore
import moe.ouom.neriplayer.core.player.persistence.toPersistedSongItem
import moe.ouom.neriplayer.core.player.persistence.toSongItem
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lan.LanMessage
import moe.ouom.neriplayer.data.model.lan.LanQueueEdit
import moe.ouom.neriplayer.data.model.lan.LanQueueState
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.data.model.playback.PersistedPlaybackState
import moe.ouom.neriplayer.data.model.playback.PersistedState
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.lanltw.core.LanClock
import moe.ouom.neriplayer.lanltw.core.LanRoomEngine
import moe.ouom.neriplayer.lanltw.protocol.LanCodec
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class LanQueueProjectionTest {
    @get:Rule val temporary = TemporaryFolder()
    @After fun clear() = LanPlaybackBinding.clear()

    @Test fun aPersisted891SongPlaylistCanReplaceAMembersPlaylistAndCreateAnotherRoom() {
        val original = (1..891).map { id ->
            if (id == 889) song(id).copy(channelId = "youtube_music", audioId = null,
                mediaUri = "ytmusic://video/video889") else song(id)
        }
        val store = PlaybackQueueLegacyStore(temporary.newFile("queue.json"), temporary.newFile("playback.json"), Gson())
        store.write(PersistedState(original.map { it.toPersistedSongItem() }, 890), PersistedPlaybackState(890))
        val restored = requireNotNull(store.read()).playlist.map { it.toSongItem() }
        assertEquals("youtube_music", restored[888].channelId)
        assertEquals("ytmusic://video/video889", restored[888].mediaUri)

        val messages = mutableListOf<LanMessage>()
        val room = room(messages)
        room.request("host", LanMessage("LAN_QUEUE_EDIT", queueEdit = LanQueueEdit("INITIAL",
            tracks = listOf(track(song(1))))))
        accept(requireNotNull(room.snapshot().queue))
        room.request("member", LanMessage("LAN_QUEUE_EDIT", queueEdit = LanQueueEdit("REPLACE", baseRevision = 1,
            tracks = listOf(track(song(900)), track(song(901))), currentIndex = 1)))
        accept(requireNotNull(room.snapshot().queue))
        LanPlaybackBinding.command = { _, _, _ -> fail("a playlist must use the atomic queue command") }
        LanPlayerQueueBinding.onCommand = { room.request("host", LanMessage("LAN_QUEUE_EDIT", queueEdit = it)) }
        messages.clear()

        assertTrue(LanPlayerQueueBinding.playlist(restored, 890, PlaybackCommandSource.LOCAL, false))

        assertFalse("a persisted alias in a non-current row must not reject the host playlist",
            messages.any { it.type == "LAN_ERROR" })
        val accepted = requireNotNull(room.snapshot().queue)
        assertEquals(891, accepted.entries.size)
        assertEquals("youtubeMusic:video889", accepted.entries[888].track.stableKey)
        assertEquals("netease:891", room.snapshot().playback.track?.stableKey)
        val displayed = LanPlayerQueueBinding.accept(accepted, true) { error("the original host sources must be retained") }
        assertSame(restored[888], displayed[888])
        assertSame(restored[890], displayed[890])

        val rebuiltMessages = mutableListOf<LanMessage>()
        val rebuilt = room(rebuiltMessages)
        rebuilt.request("host", LanMessage("LAN_QUEUE_EDIT", queueEdit = LanQueueEdit("INITIAL",
            tracks = displayed.map(::track), currentIndex = 890)))
        assertFalse(rebuiltMessages.any { it.type == "LAN_ERROR" })
        assertEquals(891, rebuilt.snapshot().queue?.entries?.size)
        assertEquals("youtube_music", original[888].channelId)
    }

    @Test fun isolatingAnUnsupportedNonCurrentRowKeepsTheRestOfALargePlaylistShareable() {
        val original = (1..891).map { id ->
            if (id == 889) song(id).copy(channelId = "future-provider") else song(id)
        }

        val projected = requireNotNull(LanQueueProjection.project(original, 890))
        val messages = mutableListOf<LanMessage>()
        val room = room(messages)
        room.request("host", LanMessage("LAN_QUEUE_EDIT", queueEdit = LanQueueEdit("INITIAL",
            tracks = projected.tracks, currentIndex = projected.selectedIndex)))

        assertEquals(890, projected.tracks.size)
        assertEquals(1, projected.excludedCount)
        assertEquals(889, projected.selectedIndex)
        assertEquals("netease:891", projected.tracks[projected.selectedIndex].stableKey)
        assertFalse(messages.any { it.type == "LAN_ERROR" })
        assertEquals(890, room.snapshot().queue?.entries?.size)
        assertEquals(891, original.size)
        assertEquals("future-provider", original[888].channelId)
        assertSame(original[890], projected.songs[projected.selectedIndex])
    }

    @Test fun filteringBeforeTheSelectedDuplicatePreservesItsOccurrenceAndOriginalSourceObjects() {
        val duplicated = song(1).copy(matchedLyric = "original host lyrics")
        val original = listOf(song(99).copy(channelId = "future-provider"), duplicated, duplicated, song(2))

        val projected = requireNotNull(LanQueueProjection.project(original, 2))

        assertEquals(listOf("netease:1", "netease:1", "netease:2"), projected.tracks.map { it.stableKey })
        assertEquals(1, projected.selectedIndex)
        assertEquals(1, projected.excludedCount)
        assertSame(duplicated, projected.songs[0])
        assertSame(duplicated, projected.songs[1])
        assertSame(original[3], projected.songs[2])
        assertEquals(4, original.size)
    }

    @Test fun anUnsupportedSelectionFailsInsteadOfPlayingAnotherValidRow() {
        val original = listOf(song(1), song(2).copy(channelId = "future-provider"), song(3))

        assertNull(LanQueueProjection.project(original, 1))
        assertNull(LanQueueProjection.project(original, -1))
        assertNull(LanQueueProjection.project(original, original.size))
        assertNull(LanQueueProjection.project(emptyList(), 0))
        assertEquals("future-provider", original[1].channelId)
    }

    @Test fun aKnownYouTubeAliasRecoversBothTheVideoAndItsOptionalPlaylistContext() {
        val original = song(1).copy(channelId = " YTMusic ", audioId = null, playlistContextId = null,
            mediaUri = "ytmusic://video/video42?playlistId=PL42")

        val projected = requireNotNull(LanQueueProjection.project(listOf(original), 0))
        val shared = projected.tracks.single()

        assertEquals("youtubeMusic", shared.channelId)
        assertEquals("video42", shared.audioId)
        assertEquals("PL42", shared.playlistContextId)
        assertEquals("youtubeMusic:video42:PL42", shared.stableKey)
        assertSame(original, projected.songs.single())
        assertEquals(" YTMusic ", original.channelId)
        assertNull(original.audioId)
    }

    @Test fun privateSourceReferencesStayOnlyInTheHostObjects() {
        val original = song(1).copy(channelId = "local", mediaUri = "file:///private/music/song.flac",
            localFilePath = "/private/music/song.flac", customCoverUrl = "/private/cover.png",
            streamUrl = "https://private.example/song.flac?token=secret")

        val projected = requireNotNull(LanQueueProjection.project(listOf(original), 0))
        val shared = projected.tracks.single()
        val encoded = LanCodec.encode(LanMessage("LAN_QUEUE_EDIT", queueEdit = LanQueueEdit("INITIAL",
            tracks = projected.tracks, currentIndex = projected.selectedIndex)))

        assertEquals("local", shared.channelId)
        assertNull(shared.mediaUri)
        assertNull(shared.streamUrl)
        assertTrue(shared.streamUrls.isEmpty())
        assertNull(shared.coverUrl)
        assertFalse(encoded.contains("/private/"))
        assertFalse(encoded.contains("private.example"))
        assertFalse(encoded.contains("secret"))
        assertSame(original, projected.songs.single())
        assertEquals("file:///private/music/song.flac", original.mediaUri)
    }

    private fun accept(queue: LanQueueState) = LanPlayerQueueBinding.accept(queue, true) { track ->
        with(PlayerListenTogetherSongMapper) { track.toSongItem() }
    }

    private fun room(messages: MutableList<LanMessage>) = LanRoomEngine("room", "Room", LanClock { 0.0 }) { _, message ->
        messages += message
    }.also { room ->
        assertTrue(room.join("host", "Host", true))
        assertTrue(room.join("member", "Member", false))
    }

    private fun track(song: SongItem): ListenTogetherTrack = requireNotNull(LanPlaybackBinding.track(song))
    private fun song(id: Int) = SongItem(id.toLong(), "Song $id", "Artist", "Album", 0, 180_000, null,
        channelId = "netease", audioId = "$id")
}
