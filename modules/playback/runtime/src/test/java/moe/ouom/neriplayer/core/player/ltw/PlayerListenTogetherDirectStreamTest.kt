package moe.ouom.neriplayer.core.player.ltw

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.url.resolve.ShareableListenTogetherStreamResolution
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackUrlCandidate
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerListenTogetherDirectStreamTest {
    @Test
    fun `direct stream checks stop when the host has no current song`() {
        val host = object : ListenTogetherStreamPlayerHost {
            override fun currentSong(): SongItem? = null
            override fun currentMediaUrl(): String? = error("unexpected media read")
            override fun currentCandidateIsPreview(): Boolean? = error("unexpected candidate read")
            override suspend fun resolveShareableStream(song: SongItem): ShareableListenTogetherStreamResolution =
                error("unexpected stream resolution")
        }
        val track = ListenTogetherTrack("netease|42", "netease", "42", name = "song", artist = "artist")

        assertFalse(ListenTogetherStreamAccess(host).hasUsableLocalDirectStream(track))
    }

    @Test
    fun `room host preserves player flow identity`() {
        assertSame(PlayerManager.currentSongFlow, PlayerManagerListenTogetherHost.currentSongFlow)
    }

    @Test
    fun `local direct stream bridge rejects missing mismatched and preview playback`() {
        val previousSong = PlayerManager.currentSongFlow.value
        val previousUrl = PlayerManager.currentMedia.mediaUrl.value
        val previousCandidates = PlayerManager.playbackAttempt.candidates
        val previousIndex = PlayerManager.playbackAttempt.activeUrlIndex
        val song = SongItem(
            id = 42, name = "song", artist = "artist", album = "NeteaseAlbum", albumId = 1,
            durationMs = 60_000, coverUrl = null, channelId = "netease", audioId = "42",
            streamUrl = "https://example.com/audio.flac"
        )
        val track = ListenTogetherTrack("netease|42", "netease", "42", name = "song", artist = "artist")
        try {
            PlayerManager.nowPlaying.publishCurrentSong(null)
            PlayerManager.currentMedia.publishMediaUrl(null)
            PlayerManager.playbackAttempt.overrideForTest { copy(candidates = emptyList()) }
            PlayerManager.playbackAttempt.overrideForTest { copy(activeUrlIndex = 0) }
            assertFalse(PlayerManagerListenTogetherHost.hasUsableLocalDirectStream(track))
            PlayerManager.nowPlaying.publishCurrentSong(song)
            assertTrue(PlayerManagerListenTogetherHost.hasUsableLocalDirectStream(track))
            assertFalse(PlayerManagerListenTogetherHost.hasUsableLocalDirectStream(track.copy(audioId = "43")))
            PlayerManager.nowPlaying.publishCurrentSong(song.copy(streamUrl = null))
            assertFalse(PlayerManagerListenTogetherHost.hasUsableLocalDirectStream(track))
            PlayerManager.currentMedia.publishMediaUrl("https://example.com/audio.flac")
            assertTrue(PlayerManagerListenTogetherHost.hasUsableLocalDirectStream(track))
            PlayerManager.playbackAttempt.overrideForTest { copy(candidates = listOf(PlaybackUrlCandidate("https://example.com/preview.flac", isPreviewClip = true))) }
            assertFalse(PlayerManagerListenTogetherHost.hasUsableLocalDirectStream(track))
        } finally {
            PlayerManager.nowPlaying.publishCurrentSong(previousSong)
            PlayerManager.currentMedia.publishMediaUrl(previousUrl)
            PlayerManager.playbackAttempt.overrideForTest { copy(candidates = previousCandidates) }
            PlayerManager.playbackAttempt.overrideForTest { copy(activeUrlIndex = previousIndex) }
        }
    }
}
