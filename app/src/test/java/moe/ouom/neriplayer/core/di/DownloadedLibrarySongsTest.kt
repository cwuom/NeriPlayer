package moe.ouom.neriplayer.core.di

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.local.playlist.NeteaseLibraryCopies
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class DownloadedLibrarySongsTest {
    @Test
    fun `downloads and imported netease files are listed together and stay current`() = runTest {
        val downloads = MutableStateFlow(listOf(download("first")))
        val copies = MutableStateFlow(NeteaseLibraryCopies.EMPTY)
        val songs = observeDownloadedLibrarySongs(
            downloads, copies, backgroundScope, StandardTestDispatcher(testScheduler)
        )
        // 页面还没订阅时就有内容，打开不会先闪一下空列表
        assertEquals(listOf("first"), songs.value.map { it.name })

        backgroundScope.launch { songs.collect {} }
        copies.value = NeteaseLibraryCopies.of(listOf(localFiles(importedFile("imported", neteaseId = 9))))
        runCurrent()
        assertEquals(listOf("first", "imported"), songs.value.map { it.name })

        downloads.value = emptyList()
        runCurrent()
        assertEquals(listOf("imported"), songs.value.map { it.name })
    }

    @Test
    fun `the count is unknown until the download directory is read and listed`() {
        val downloads = listOf(download("first"), download("second"))
        val listed = downloads.map { importedFile(it.name, neteaseId = 1) }

        assertNull(downloadedLibraryTrackCount(emptyList(), catalogReady = false, downloads = emptyList()))
        // 目录刚读完，合并后的列表还没更新
        assertNull(downloadedLibraryTrackCount(emptyList(), catalogReady = true, downloads = downloads))
        assertEquals(2, downloadedLibraryTrackCount(listed, catalogReady = true, downloads = downloads))
        assertEquals(0, downloadedLibraryTrackCount(emptyList(), catalogReady = true, downloads = emptyList()))
    }

    private fun download(name: String) = DownloadedSong(
        id = 1L, name = name, artist = "artist", album = "album",
        filePath = "/downloads/$name.mp3", fileSize = 1L, downloadTime = 1L
    )

    private fun localFiles(vararg songs: SongItem) =
        LocalPlaylist(id = LocalFilesPlaylist.SYSTEM_ID, name = "Local Files", songs = songs.toMutableList())

    private fun importedFile(name: String, neteaseId: Long) = SongItem(
        id = neteaseId, name = name, artist = "artist", album = "__local_files__", albumId = 0L, durationMs = 1_000L,
        coverUrl = null, mediaUri = "/music/$name.mp3", localFilePath = "/music/$name.mp3", channelId = "local",
        audioId = "$neteaseId", sourceStableKey = "$neteaseId|netease|"
    )
}
