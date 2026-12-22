package moe.ouom.neriplayer.ui.screen.playlist.completion

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchConfidence
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.ui.screen.playlist.completion.SongCompletionPart.COVER
import moe.ouom.neriplayer.ui.screen.playlist.completion.SongCompletionPart.LYRICS
import moe.ouom.neriplayer.ui.screen.playlist.completion.SongCompletionPart.NAMES
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SongCompletionPolicyTest {
    private val localSong = SongItem(3L, "file", "artist", "album", 0L, 1_000L, null, mediaUri = "file:///music/a.mp3", channelId = ListenTogetherChannels.LOCAL)
    private val serverSong = cloudSong(4L).copy(channelId = ServerSongRef.CHANNEL)

    @Test
    fun `each page offers what its songs can use`() {
        assertEquals(null, PlaylistCurationSongs(listOf(video(1), localSong)).onlyKind)
        assertEquals(PlaylistCurationKind.LOCAL_FILES, PlaylistCurationSongs(listOf(localSong)).onlyKind)
        assertEquals(PlaylistCurationKind.ONLINE_SONGS, PlaylistCurationSongs(listOf(cloudSong(1), serverSong)).onlyKind)
        assertEquals(listOf(1L), PlaylistCurationSongs(listOf(cloudSong(1), serverSong)).online.map { it.id })
        assertTrue(PlaylistCurationSongs(listOf(serverSong)).isEmpty)
    }

    @Test
    fun `a list without videos falls back to every online song`() {
        assertEquals(SongCompletionScope.ALL_ONLINE, SongCompletionOptions().fitting(listOf(cloudSong(1))).scope)
        assertEquals(SongCompletionScope.BILIBILI, SongCompletionOptions().fitting(listOf(cloudSong(1), video(2))).scope)
    }

    @Test
    fun `only what is missing is looked for`() {
        val options = SongCompletionOptions()
        assertEquals(setOf(NAMES, COVER, LYRICS), wantedParts(video(1), options))
        assertEquals(setOf(COVER), wantedParts(video(1).copy(customName = "晴天", matchedLyric = "[00:01.00]a"), options))
        assertEquals(setOf(NAMES, COVER, LYRICS), wantedParts(video(1).copy(customName = "错", customCoverUrl = "c"), options.copy(redo = true)))
        assertEquals("platform titles are already right", setOf(LYRICS), wantedParts(cloudSong(1), options.copy(redo = true)))
        assertEquals(setOf(COVER, LYRICS), wantedParts(cloudSong(1, coverUrl = null), options))
        assertEquals(setOf(COVER), wantedParts(video(1), options.copy(parts = setOf(COVER))))
    }

    @Test
    fun `matching again starts from the title of the video`() {
        val renamed = video(1, "【4K】晴天").copy(originalName = "【4K】晴天", customName = "认错了", customArtist = "别人")
        assertEquals("认错了", completionQuery(renamed, redo = false).title)
        assertEquals("【4K】晴天", completionQuery(renamed, redo = true).title)
        assertEquals("UP1", completionQuery(renamed, redo = true).artist)
    }

    @Test
    fun `lyrics with their own word timing are left alone`() {
        assertNotNull(ownUntimedLyrics(video(1).copy(matchedLyric = "[00:01.00]line")))
        assertNull(ownUntimedLyrics(video(1).copy(matchedLyric = "[1000,500](1000,500,0)word")))
        assertNull(ownUntimedLyrics(video(1).copy(matchedLyric = "")))
        val fromQQ = video(1).copy(matchedLyric = "[00:01.00]line", matchedLyricSource = MusicPlatform.QQ_MUSIC, matchedSongId = "7")
        assertEquals("7", ownUntimedLyrics(fromQQ)?.sourceSongId)
    }

    @Test
    fun `lyrics found by another length are not trusted without listening`() {
        val item = found(lyrics(timelineFits = false))
        assertEquals(setOf(NAMES, COVER), item.confidentParts())
        assertEquals(setOf(NAMES, COVER, LYRICS), item.copy(timing = SongLyricTiming.Timed(0, "x", null, null, 1, 1)).confidentParts())
    }

    @Test
    fun `the least certain part decides the label`() {
        val item = found(lyrics(confidence = EditableLyricMatchConfidence.LOW))
        assertEquals(EditableLyricMatchConfidence.LOW, item.shownConfidence())
        assertEquals(EditableLyricMatchConfidence.HIGH, item.copy(timing = SongLyricTiming.Timed(0, "x", null, null, 1, 1)).shownConfidence())
    }

    @Test
    fun `the cover of the lyrics fills in only when it is the same song`() {
        val withoutCover = found(lyrics(coverUrl = "https://q.test/c.jpg")).copy(tracks = listOf(track(coverUrl = null)))
        assertEquals("https://q.test/c.jpg", withoutCover.newCoverUrl)
        val doubtful = lyrics(coverUrl = "https://q.test/c.jpg", confidence = EditableLyricMatchConfidence.LOW)
        assertNull(withoutCover.copy(lyrics = listOf(doubtful)).newCoverUrl)
    }

    @Test
    fun `a result that changes nothing is not offered`() {
        val same = video(1, "晴天").copy(artist = "周杰伦")
        assertEquals(setOf(COVER), found(null).copy(song = same).offered)
        assertEquals(SongCompletionPhase.NO_MATCH, found(null).copy(song = same, tracks = emptyList()).settled().phase)
    }

    private fun found(lyrics: moe.ouom.neriplayer.platform.completion.CompletedLyrics?) = SongCompletionItem(
        key = "1", song = video(1), phase = SongCompletionPhase.READY, wanted = setOf(NAMES, COVER, LYRICS),
        tracks = listOf(track()), lyrics = listOfNotNull(lyrics)
    )
}
