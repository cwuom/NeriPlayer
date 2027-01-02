package moe.ouom.neriplayer.data.sync.mapping

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.model.sync.SyncFavoritePlaylist
import moe.ouom.neriplayer.data.model.playlist.FavoritePlaylist
import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncLyricMappingTest {
    private fun song(): SongItem = SongItem(
        id = 1L, name = "song", artist = "artist", album = "netease",
        albumId = 1L, durationMs = 100L, coverUrl = null
    )
    @Test
    fun `ordinary cached lyrics are excluded from song snapshot`() {
        val song = SongItem(
            id = 1L, name = "song", artist = "artist", album = "netease",
            albumId = 1L, durationMs = 100L, coverUrl = null,
            matchedLyric = "cached original", matchedTranslatedLyric = "cached translation",
            originalLyric = "cached original", originalTranslatedLyric = "cached translation", lyricSyncEdited = false
        )

        val snapshot = SyncSong.fromSongItem(song)

        assertNull(snapshot.matchedLyric)
        assertNull(snapshot.matchedTranslatedLyric)
        assertNull(snapshot.originalLyric)
        assertNull(snapshot.originalTranslatedLyric)
    }

    @Test
    fun `edited lyrics include all variants and retain the original baseline`() {
        val snapshot = SyncSong.fromSongItem(song().copy(
            matchedLyric = "edit", matchedTranslatedLyric = "translation", matchedRomanizedLyric = "romanized",
            originalLyric = "cached", lyricSyncEdited = true, lyricSyncRevision = 20L
        ))

        assertEquals("edit", snapshot.matchedLyric)
        assertEquals("translation", snapshot.matchedTranslatedLyric)
        assertEquals("romanized", snapshot.matchedRomanizedLyric)
        assertEquals(20L, snapshot.lyricSyncRevision)
        assertTrue(snapshot.lyricSyncEdited == true)
        assertEquals("cached", snapshot.originalLyric)
    }

    @Test
    fun `explicit ordinary cache is omitted even when original baseline differs`() {
        val snapshot = SyncSong.fromSongItem(song().copy(
            matchedLyric = "refreshed cache", originalLyric = "older cache", lyricSyncEdited = false
        ))
        assertNull(snapshot.matchedLyric)
        assertFalse(snapshot.lyricSyncEdited == true)
    }

    @Test
    fun `confirmed old override receives an edit revision with its original baseline`() {
        val snapshot = SyncSong.fromSongItem(song().copy(matchedLyric = "edit", originalLyric = "base", lyricSyncEdited = true))
        assertEquals("edit", snapshot.matchedLyric)
        assertEquals(1L, snapshot.lyricSyncRevision)
        assertTrue(snapshot.lyricSyncEdited == true)
        assertEquals("base", snapshot.originalLyric)
    }

    @Test
    fun `omitted remote cache preserves local full lyrics`() {
        val existing = song().copy(
            matchedLyric = "cache", matchedTranslatedLyric = "translated", matchedRomanizedLyric = "romanized",
            lyricSyncEdited = false
        )
        val restored = SyncSong.fromSongItem(existing).toSongItem(existing)
        assertEquals("cache", restored.matchedLyric)
        assertEquals("translated", restored.matchedTranslatedLyric)
        assertEquals("romanized", restored.matchedRomanizedLyric)
    }

    @Test
    fun `remote reset clears edited variants while keeping original cache`() {
        val existing = song().copy(
            matchedLyric = "edit", matchedRomanizedLyric = "edited romanized",
            originalLyric = "base", originalRomanizedLyric = "base romanized",
            lyricSyncEdited = true, lyricSyncRevision = 10L
        )
        val reset = SyncSong.fromSongItem(existing.copy(lyricSyncEdited = false, lyricSyncRevision = 20L))
        val restored = reset.toSongItem(existing)
        assertNull(reset.matchedLyric)
        assertEquals("base", restored.matchedLyric)
        assertEquals("base romanized", restored.matchedRomanizedLyric)
        assertEquals(20L, restored.lyricSyncRevision)
        assertFalse(restored.lyricSyncEdited == true)
    }

    @Test
    fun `repeated reset keeps a known ordinary cache without promoting unknown legacy edits`() {
        val reset = SyncSong.fromSongItem(song().copy(lyricSyncEdited = false, lyricSyncRevision = 20L))
        val cached = song().copy(matchedLyric = "ordinary cache", lyricSyncEdited = false)
        assertEquals("ordinary cache", reset.toSongItem(cached).matchedLyric)
        val legacyEdit = song().copy(matchedLyric = "unknown legacy edit")
        assertNull(reset.toSongItem(legacyEdit).matchedLyric)
        assertNull(reset.toSongItem(legacyEdit).originalLyric)
    }

    @Test
    fun `unknown numeric legacy revisions cannot block newer remote edits or resets`() {
        val legacy = song().copy(matchedLyric = "unknown legacy edit", originalLyric = "original",
            lyricSyncEdited = null, lyricSyncRevision = 999L)
        val edit = SyncSong.fromSongItem(song().copy(matchedLyric = "remote edit",
            lyricSyncEdited = true, lyricSyncRevision = 20L))
        val restored = edit.toSongItem(legacy)
        assertEquals("remote edit", restored.matchedLyric)
        assertEquals(20L, restored.lyricSyncRevision)
        assertEquals(true, restored.lyricSyncEdited)
        val reset = SyncSong.fromSongItem(song().copy(lyricSyncEdited = false, lyricSyncRevision = 20L))
        val resetRestored = reset.toSongItem(legacy)
        assertEquals("original", resetRestored.matchedLyric)
        assertEquals(20L, resetRestored.lyricSyncRevision)
        assertFalse(resetRestored.lyricSyncEdited == true)
    }

    @Test
    fun `old remote edits cannot replace a newer local reset`() {
        val existing = song().copy(matchedLyric = "base", originalLyric = "base", lyricSyncEdited = false, lyricSyncRevision = 20L)
        val old = SyncSong.fromSongItem(existing.copy(matchedLyric = "old edit", lyricSyncEdited = true, lyricSyncRevision = 10L))
        val restored = old.toSongItem(existing)
        assertEquals("base", restored.matchedLyric)
        assertEquals(20L, restored.lyricSyncRevision)
        assertFalse(restored.lyricSyncEdited == true)
    }

    @Test
    fun `remote edits retain local cache baselines for every variant and later reset`() {
        val existing = song().copy(
            matchedLyric = "local cache", matchedTranslatedLyric = "local translation", matchedRomanizedLyric = "local romanized",
            lyricSyncEdited = false
        )
        val edit = SyncSong.fromSongItem(song().copy(
            matchedLyric = "edit", matchedTranslatedLyric = "translated edit", matchedRomanizedLyric = "romanized edit",
            lyricSyncEdited = true, lyricSyncRevision = 20L
        ))
        val applied = edit.toSongItem(existing)
        assertEquals("edit", applied.matchedLyric)
        assertEquals("local cache", applied.originalLyric)
        assertEquals("local translation", applied.originalTranslatedLyric)
        assertEquals("local romanized", applied.originalRomanizedLyric)
        val reset = edit.copy(lyricSyncEdited = false, lyricSyncRevision = 21L,
            matchedLyric = null, matchedTranslatedLyric = null, matchedRomanizedLyric = null)
        assertEquals("local cache", reset.toSongItem(applied).matchedLyric)
        assertEquals("local translation", reset.toSongItem(applied).matchedTranslatedLyric)
        assertEquals("local romanized", reset.toSongItem(applied).matchedRomanizedLyric)
    }

    @Test
    fun `remote full baseline replaces older local baseline and survives a later reset`() {
        val existing = song().copy(originalLyric = "older original", originalTranslatedLyric = "older translation",
            originalRomanizedLyric = "older romanized", lyricSyncEdited = true, lyricSyncRevision = 10L)
        val incoming = SyncSong.fromSongItem(song().copy(matchedLyric = "remote edit",
            originalLyric = "remote original", originalTranslatedLyric = "remote translation",
            originalRomanizedLyric = "remote romanized", lyricSyncEdited = true, lyricSyncRevision = 20L))
        val restored = incoming.toSongItem(existing)
        assertEquals("remote original", restored.originalLyric)
        assertEquals("remote translation", restored.originalTranslatedLyric)
        assertEquals("remote romanized", restored.originalRomanizedLyric)
        val reset = SyncSong.fromSongItem(restored.copy(lyricSyncEdited = false, lyricSyncRevision = 21L))
        assertEquals("remote original", reset.toSongItem(restored).matchedLyric)
    }

    @Test
    fun `favorite restore preserves local caches by identity and handles first download`() {
        val cached = song().copy(matchedLyric = "local cache", lyricSyncEdited = false)
        val existing = FavoritePlaylist(1L, "favorite", null, 1, "netease", songs = listOf(cached))
        val remote = SyncFavoritePlaylist(id = 1L, songs = listOf(SyncSong.fromSongItem(cached)))
        assertEquals("local cache", remote.toFavoritePlaylist(existing).songs.single().matchedLyric)
        assertNull(remote.toFavoritePlaylist().songs.single().matchedLyric)
        val edited = remote.copy(songs = listOf(SyncSong.fromSongItem(cached.copy(
            matchedLyric = "user edit", lyricSyncEdited = true, lyricSyncRevision = 20L
        ))))
        val restored = edited.toFavoritePlaylist(existing).songs.single()
        assertEquals("user edit", restored.matchedLyric)
        assertEquals("local cache", restored.originalLyric)
    }

    @Test
    fun `computer files of an old desktop stay in the favorite on this device`() {
        fun online(id: Long) = song().copy(id = id)
        val file = online(9L).copy(album = "Album", channelId = null, audioId = null, mediaUri = "local:D:\\Music\\a.flac")
        val existing = FavoritePlaylist(1L, "favorite", null, 3, "netease", songs = listOf(online(1L), file, online(2L)))
        val sent = SyncFavoritePlaylist.fromFavoritePlaylist(existing)
        assertEquals(listOf(1L, 2L), sent.songs.map { it.id })
        assertEquals(listOf(1L, 9L, 2L), sent.toFavoritePlaylist(existing).songs.map { it.id })
        assertEquals(listOf(2L, 1L, 9L), sent.copy(songs = sent.songs.reversed()).toFavoritePlaylist(existing).songs.map { it.id })
        assertEquals(emptyList<Long>(), sent.copy(songs = emptyList(), isDeleted = true).toFavoritePlaylist(existing).songs.map { it.id })
    }
    /** 旧桌面版给在线歌曲也写过电脑上的缓存文件，收到去掉路径的那一份以后不能变成两首 */
    @Test
    fun `an online song with a computer cache path is replaced by the clean one`() {
        val online = song().copy(channelId = "netease", mediaUri = null)
        val stale = online.copy(mediaUri = "D:\\cache\\1.flac")
        val existing = FavoritePlaylist(1L, "favorite", null, 1, "netease", songs = listOf(stale))
        val incoming = SyncFavoritePlaylist(id = 1L, songs = listOf(SyncSong.fromSongItem(online)))
        assertEquals(listOf<String?>(null), incoming.toFavoritePlaylist(existing).songs.map { it.mediaUri })
        // 它会带着来源上传，云端合并以后没有了就是删过
        assertEquals(listOf(1L), SyncFavoritePlaylist.fromFavoritePlaylist(existing).songs.map { it.id })
        assertEquals(emptyList<Long>(), incoming.copy(songs = emptyList()).toFavoritePlaylist(existing).songs.map { it.id })
    }
}
