package moe.ouom.neriplayer.data.sync.mapping

import android.content.Context
import moe.ouom.neriplayer.data.history.toPlayedEntry
import moe.ouom.neriplayer.data.identity.isSyncableRemoteSong
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.sync.SyncData
import moe.ouom.neriplayer.data.model.sync.SyncPlaylist
import moe.ouom.neriplayer.data.model.sync.SyncRecentPlay
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.model.sync.SyncSystemPlaylist
import moe.ouom.neriplayer.data.sync.CoverUrlMapper
import moe.ouom.neriplayer.data.sync.sanitize.SyncDataSanitizer
import moe.ouom.neriplayer.data.sync.sanitize.SyncSanitizationHost
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock

/** 旧版手机从旧桌面版同步到、已经存在手机里的歌，地址是电脑上的路径 */
class ComputerPathSongTest {
    private val online = song(1L, channelId = "netease", mediaUri = null)
    private val stale = online.copy(mediaUri = "D:\\cache\\1.flac")
    private val file = song(9L, channelId = null, mediaUri = "local:D:\\Music\\a.flac")
    private val mapper = SyncLocalRestoreMapping(mock(Context::class.java))

    @Before fun installMapper() = CoverUrlMapper.installForTest(CoverUrlMapper.createForTest())
    @After fun removeMapper() = CoverUrlMapper.installForTest(null)

    @Test
    fun `an online song with a computer path keeps the key it was stored under`() {
        assertEquals("1|netease|", stale.stableKey())
        assertFalse(LocalSongSupport.isLocalSong(stale))
        assertTrue(stale.isSyncableRemoteSong())
        assertFalse(file.isSyncableRemoteSong())
    }

    @Test
    fun `a playlist shows it once after the next sync and keeps the computer file`() {
        val current = LocalPlaylist(10L, "Mix", mutableListOf(stale, file))
        val incoming = SyncPlaylist(10L, "Mix", songs = listOf(SyncSong.fromSongItem(online)), modifiedAt = 40L)
        val songs = mapper.playlists(SyncData(playlists = listOf(incoming)), listOf(current)).single().songs
        assertEquals(listOf(1L to null, 9L to file.mediaUri), songs.map { it.id to it.mediaUri })
    }

    @Test
    fun `the history shows it once after the next sync and keeps the computer file`() {
        val current = listOf(stale.toPlayedEntry(20L), file.toPlayedEntry(10L))
        val incoming = SyncRecentPlay(songId = 1L, song = SyncSong.fromSongItem(online), playedAt = 20L)
        val history = mapper.history(SyncData(recentPlays = listOf(incoming)), current)
        assertEquals(listOf(1L to null, 9L to file.mediaUri), history.map { it.id to it.mediaUri })
    }

    @Test
    fun `it is uploaded without the path and the computer file is not uploaded`() {
        val playlist = mapResolvedLocalPlaylist(LocalPlaylist(10L, "Mix", mutableListOf(stale, file)), 40L, null, null)
        val plays = buildRecentPlaySyncSnapshots(listOf(stale.toPlayedEntry(20L), file.toPlayedEntry(10L)), { "phone" }, mock(Context::class.java))
        val sent = SyncDataSanitizer(Host).sanitize(SyncData(playlists = listOf(playlist), recentPlays = plays))
        assertEquals(listOf(1L to null), sent.playlists.single().songs.map { it.id to it.mediaUri })
        assertEquals(listOf(1L to null), sent.recentPlays.map { it.songId to it.song.mediaUri })
        assertNull(SyncSong.fromSongItemOrNull(file))
    }

    private fun song(id: Long, channelId: String?, mediaUri: String?) = SongItem(
        id = id, name = "Song $id", artist = "Artist", album = "Album", albumId = 3L, durationMs = 1_000L, coverUrl = null,
        mediaUri = mediaUri, channelId = channelId
    )

    private object Host : SyncSanitizationHost {
        override val localFilesPlaylistId = -2L
        override fun systemPlaylist(id: Long, name: String): SyncSystemPlaylist? = null
        override fun isLocalSong(album: String?, mediaUri: String?, albumId: Long) = LocalSongSupport.isLocalSong(album, mediaUri, albumId)
        override fun sanitizeMediaUri(mediaUri: String?) = LocalSongSupport.sanitizeMediaUriForSync(mediaUri)
    }
}
