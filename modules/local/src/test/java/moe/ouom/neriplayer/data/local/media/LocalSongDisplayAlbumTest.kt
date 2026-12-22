package moe.ouom.neriplayer.data.local.media

import android.content.Context
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock

class LocalSongDisplayAlbumTest {
    private val context: Context = mock(Context::class.java).also { context ->
        doReturn(LOCALIZED_LOCAL_FILES).`when`(context).getString(CoreCommonR.string.local_files)
    }

    @Test
    fun `blank albums stay blank`() {
        assertEquals("", remote(album = "   ").displayAlbum(context))
    }

    @Test
    fun `remote albums are trimmed and local files aliases are localized`() {
        assertEquals("Night Album", remote(album = "  Night Album ").displayAlbum(context))
        assertEquals(LOCALIZED_LOCAL_FILES, remote(album = "LOCAL FILES").displayAlbum(context))
    }

    @Test
    fun `library titles recognize netease imports and keep unrelated album names`() {
        val imported = remote("Netease十一月的萧邦").copy(channelId = "netease")
        assertEquals("十一月的萧邦", imported.libraryAlbumTitle())
        assertEquals("十一月的萧邦", imported.copy(channelId = null).libraryAlbumTitle())
        assertEquals("Night", remote("Netease - Night").libraryAlbumTitle())
        assertEquals("Night", remote(" netease：Night ").copy(mediaUri = null).libraryAlbumTitle())
        assertEquals("Netease Album", imported.copy(album = "Netease Album").libraryAlbumTitle())
        assertEquals("", imported.copy(album = "Netease").libraryAlbumTitle())
        assertEquals("Night", local("Netease-Night", sourceStableKey = "123|netease|").libraryAlbumTitle())
        assertEquals("Netease-Night", local("Netease-Night").libraryAlbumTitle())
        assertEquals("NeteaseRecords", remote("NeteaseRecords").copy(channelId = "youtubeMusic").libraryAlbumTitle())
    }

    @Test
    fun `library titles require a separator after a source label`() {
        assertEquals("Night", local(" 网易云音乐 - Night ").libraryAlbumTitle())
        assertEquals("Night", local("qq音乐：Night").libraryAlbumTitle())
        assertEquals("QQ音乐会", local("QQ音乐会").libraryAlbumTitle())
        assertEquals("网易云之声", local("网易云之声").libraryAlbumTitle())
        assertEquals("Live-QQ-Night", local("Live-QQ-Night").libraryAlbumTitle())
        assertEquals("", local("QQ-本地文件").libraryAlbumTitle())
    }

    @Test
    fun `local songs show the local album identity with the localized local files name`() {
        assertEquals(LOCALIZED_LOCAL_FILES, local(album = LocalSongSupport.LOCAL_ALBUM_IDENTITY).displayAlbum(context))
        assertEquals("Night Album", local(album = " Night Album").displayAlbum(context))
    }

    @Test
    fun `queue display uses the supplied aliases and keeps local and remote album rules`() {
        val aliases = setOf("Offline", "本地文件")
        val legacy = local("OFFLINE").copy(localFilePath = null)
        assertEquals(LOCALIZED_LOCAL_FILES, legacy.displayAlbum(context, aliases))
        assertEquals(LOCALIZED_LOCAL_FILES, remote("  offline ").displayAlbum(context, aliases))
        assertEquals("Record", local("Netease-Record", "123|netease|").displayAlbum(context, aliases))
        assertEquals("Netease-Record", remote("Netease-Record").displayAlbum(context, aliases))
        assertEquals("", local("   ").displayAlbum(context, aliases))
    }

    @Test
    fun `only managed netease downloads drop the legacy source prefix`() {
        assertEquals("Night Album", local(album = "Netease-Night Album", sourceStableKey = "123|netease|").displayAlbum(context))
        assertEquals("Netease-Night Album", local(album = "Netease-Night Album").displayAlbum(context))
    }

    private fun remote(album: String) = SongItem(
        id = 1,
        name = "Song",
        artist = "Artist",
        album = album,
        albumId = 5,
        durationMs = 0,
        coverUrl = null,
        mediaUri = "https://cdn.example/song.mp3"
    )

    private fun local(album: String, sourceStableKey: String? = null) = SongItem(
        id = 2,
        name = "Song",
        artist = "Artist",
        album = album,
        albumId = 0,
        durationMs = 0,
        coverUrl = null,
        localFilePath = "/music/song.flac",
        sourceStableKey = sourceStableKey
    )

    private companion object {
        const val LOCALIZED_LOCAL_FILES = "本地文件"
    }
}
