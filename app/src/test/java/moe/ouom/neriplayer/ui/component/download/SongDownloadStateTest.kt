package moe.ouom.neriplayer.ui.component.download

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import moe.ouom.neriplayer.data.local.playlist.NeteaseLibraryCopies
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SongDownloadStateTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val requested = mutableListOf<List<SongItem>>()
    private var started = 0
    private val copies = NeteaseLibraryCopies.of(
        listOf(LocalPlaylist(LocalFilesPlaylist.SYSTEM_ID, "Local Files", mutableListOf(importedFile(neteaseId = 5))))
    )

    private fun download(vararg songs: SongItem) =
        startMissingSongDownloads(context, songs.toList(), { started++ }, copies) { _, missing, onStarted -> requested += missing; onStarted() }

    @Test
    fun `songs already imported are left out of a batch download`() {
        assertTrue(download(netease(5), netease(6)))

        assertEquals(listOf(listOf(netease(6))), requested)
        assertEquals("the page hears when the download starts", 1, started)
    }

    @Test
    fun `nothing is downloaded when every song is already here`() {
        assertFalse(download(netease(5)))
        assertFalse(download())

        assertTrue(requested.isEmpty())
        assertEquals(0, started)
    }

    private fun netease(id: Long) = SongItem(
        id = id, name = "n$id", artist = "a", album = "Netease", albumId = 0L,
        durationMs = 240_000L, coverUrl = null, channelId = "netease"
    )

    private fun importedFile(neteaseId: Long) = SongItem(
        id = 1L, name = "file", artist = "artist", album = "__local_files__", albumId = 0L, durationMs = 1_000L,
        coverUrl = null, mediaUri = "/music/file.mp3", localFilePath = "/music/file.mp3", channelId = "local",
        audioId = "1", sourceStableKey = "$neteaseId|netease|"
    )
}
