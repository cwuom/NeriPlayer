package moe.ouom.neriplayer.core.player.metadata

import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerManagerSearchMetadataTest {

    @Test
    fun `withUpdatedLyricsPreservingOriginal migrates legacy matched lyrics before override`() {
        val updatedSong = SongItem(
            id = 3L,
            name = "标题",
            artist = "歌手",
            album = "专辑",
            albumId = 0L,
            durationMs = 1000L,
            coverUrl = null,
            matchedLyric = "[00:00.00]旧原文",
            matchedTranslatedLyric = "[00:00.00]旧译文"
        ).withUpdatedLyricsPreservingOriginal(
            newLyrics = "[00:00.00]新原文",
            newTranslatedLyric = "[00:00.00]新译文"
        )

        assertEquals("[00:00.00]新原文", updatedSong.matchedLyric)
        assertEquals("[00:00.00]新译文", updatedSong.matchedTranslatedLyric)
        assertEquals("[00:00.00]旧原文", updatedSong.originalLyric)
        assertEquals("[00:00.00]旧译文", updatedSong.originalTranslatedLyric)
        assertTrue(updatedSong.lyricSyncEdited == true)
        assertTrue(updatedSong.lyricSyncRevision > 0L)
    }

    @Test
    fun `automatic lyric cache update does not create an edit revision`() {
        val song = SongItem(id = 1L, name = "song", artist = "artist", album = "netease", albumId = 0L, durationMs = 1L, coverUrl = null)
        val updated = song.withUpdatedLyricsPreservingOriginal(newLyrics = "cached", userEdited = false)
        assertEquals(false, updated.lyricSyncEdited)
        assertEquals(0L, updated.lyricSyncRevision)
    }

    @Test
    fun `manual lyric revision remains monotonic after clock moves backwards`() {
        val song = SongItem(id = 1L, name = "song", artist = "artist", album = "netease", albumId = 0L, durationMs = 1L, coverUrl = null,
            lyricSyncRevision = Long.MAX_VALUE - 1000L)
        val updated = song.withUpdatedLyricsPreservingOriginal(newLyrics = "edit")
        assertEquals(Long.MAX_VALUE - 999L, updated.lyricSyncRevision)
    }

}
