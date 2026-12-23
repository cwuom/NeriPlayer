package moe.ouom.neriplayer.platform.completion

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchSource
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SongCompletionTest {
    private val video = SongItem(
        id = 7L, name = "【4K】晴天MV", artist = "搬运工", album = "Bilibili|BV1", albumId = 0L, durationMs = 269_000L,
        coverUrl = "https://video/7.jpg", channelId = "bilibili", audioId = "7", userLyricOffsetMs = 300L
    )

    private fun lyrics(source: EditableLyricMatchSource, translation: String? = null) =
        SongCompletionLyrics("[00:01.00]故事", translation, source, "42")

    @Test
    fun `a video turns into a song and can still be restored`() {
        val song = video.completedBy(
            SongCompletion(" 晴天 ", "周杰伦", "https://album/cover.jpg", lyrics(EditableLyricMatchSource.QQ_MUSIC, "[00:01.00]Story")),
            lyricRevision = 9L
        )

        assertEquals(listOf("晴天", "周杰伦", "https://album/cover.jpg"), listOf(song.customName, song.customArtist, song.customCoverUrl))
        assertEquals(listOf(video.name, video.artist, video.coverUrl), listOf(song.originalName, song.originalArtist, song.originalCoverUrl))
        assertEquals(video.name, song.name)
        assertEquals("[00:01.00]Story", song.matchedTranslatedLyric)
        assertEquals(MusicPlatform.QQ_MUSIC to "42", song.matchedLyricSource to song.matchedSongId)
        assertEquals(true to 9L, song.lyricSyncEdited to song.lyricSyncRevision)
        assertEquals(0L, song.userLyricOffsetMs)
    }

    @Test
    fun `parts that were not chosen stay as they are`() {
        val edited = video.copy(customName = "我改的名字", matchedLyric = "[00:02.00]旧的")

        val song = edited.completedBy(SongCompletion(coverUrl = "https://album/cover.jpg"), lyricRevision = 9L)

        assertEquals("我改的名字", song.customName)
        assertEquals("[00:02.00]旧的", song.matchedLyric)
        assertEquals(300L to 0L, song.userLyricOffsetMs to song.lyricSyncRevision)
    }

    @Test
    fun `a name equal to the original is not a custom name`() {
        assertNull(video.copy(name = "晴天").completedBy(SongCompletion(title = "晴天"), 1L).customName)
    }

    @Test
    fun `lyrics from elsewhere carry no platform id and a netease song keeps its romanization`() {
        val song = video.completedBy(SongCompletion(lyrics = lyrics(EditableLyricMatchSource.KUGOU)), 1L)
        assertNull(song.matchedLyricSource)
        assertNull(song.matchedSongId)
        assertEquals("" to "", song.matchedTranslatedLyric to song.matchedRomanizedLyric)

        val netease = video.copy(channelId = "netease").completedBy(SongCompletion(lyrics = lyrics(EditableLyricMatchSource.LRCLIB)), 1L)
        assertNull(netease.matchedRomanizedLyric)
    }
}
