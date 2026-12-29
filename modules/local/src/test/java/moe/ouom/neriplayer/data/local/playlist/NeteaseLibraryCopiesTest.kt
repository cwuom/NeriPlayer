package moe.ouom.neriplayer.data.local.playlist

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.media.source.CrashLogCleanup
import moe.ouom.neriplayer.data.local.media.source.LocalMediaCoverAccess
import moe.ouom.neriplayer.data.local.media.source.LocalMediaDownloadAccess
import moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class NeteaseLibraryCopiesTest {
    @get:Rule val tempFolder = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun `an imported netease file marks both itself and the online song`() {
        val file = localFile("/music/a.flac", neteaseId = 5)
        val copies = NeteaseLibraryCopies.of(listOf(localFiles(file, localFile("/music/plain.mp3"))))

        assertTrue(file in copies)
        assertTrue(netease(5) in copies)
        assertFalse(netease(6) in copies)
        assertFalse(localFile("/music/plain.mp3") in copies)
        assertEquals(listOf(file), copies.imported)
    }

    @Test
    fun `a file kept only in a normal playlist counts as downloaded but was not imported`() {
        val file = localFile("/music/a.flac", neteaseId = 5)
        val copies = NeteaseLibraryCopies.of(
            listOf(LocalPlaylist(id = 12L, name = "Mix", songs = mutableListOf(file)), localFiles())
        )

        assertTrue(netease(5) in copies)
        assertTrue(copies.imported.isEmpty())
    }

    @Test
    fun `a playlist entry whose file is gone does not count as downloaded`() {
        val gone = localFile("/downloads/a.flac", neteaseId = 5)
        val other = localFile("/music/a.mp3", neteaseId = 5)
        val mix = LocalPlaylist(id = 12L, name = "Mix", songs = mutableListOf(gone))

        assertFalse(netease(5) in NeteaseLibraryCopies.of(listOf(mix, localFiles())) { it !== gone })
        // 同一首歌在别处还有文件时仍然算数
        mix.songs += other
        assertTrue(netease(5) in NeteaseLibraryCopies.of(listOf(mix, localFiles())) { it !== gone })
    }

    @Test
    fun `playlist entries are checked against the download directory and the disk`() = runTest {
        val onDisk = File(tempFolder.root, "kept.mp3").apply { writeText("x") }
        val deleted = localFile("${context.filesDir}/deleted.mp3", neteaseId = 1)
        val kept = localFile(onDisk.absolutePath, neteaseId = 2)
        val download = localFile(File(tempFolder.root, "download.mp3").apply { writeText("x") }.absolutePath, neteaseId = 3)
        val downloads = mock(LocalMediaDownloadAccess::class.java)
        doReturn(true).`when`(downloads).isLikelyManagedDownloadSong(context, download)
        val previous = LocalMediaHostAccess.replaceForTest(
            LocalMediaHostAccess.Binding(downloads, mock(LocalMediaCoverAccess::class.java), CrashLogCleanup { false })
        )
        try {
            val mix = LocalPlaylist(id = 12L, name = "Mix", songs = mutableListOf(deleted, kept, download))
            val copies = NeteaseLibraryCopies.observe(context, flowOf(listOf(mix, localFiles())), backgroundScope)
                .first { it !== NeteaseLibraryCopies.EMPTY }

            assertFalse(netease(1) in copies)
            assertTrue(netease(2) in copies)
            assertFalse(netease(3) in copies)
        } finally {
            LocalMediaHostAccess.replaceForTest(previous)
        }
    }

    @Test
    fun `only files that can be read right now save a download`() = runTest {
        val readable = localFile(File(tempFolder.root, "kept.mp3").apply { writeText("x") }.absolutePath, neteaseId = 1)
        val deleted = localFile("${context.filesDir}/deleted.mp3", neteaseId = 2)
        // 存储卡拔掉后查不出文件还在不在
        val unknown = localFile("/storage/0000-0000/Music/card.mp3", neteaseId = 3)
        val inMix = localFile(File(tempFolder.root, "mix.mp3").apply { writeText("x") }.absolutePath, neteaseId = 4)
        val download = localFile(File(tempFolder.root, "download.mp3").apply { writeText("x") }.absolutePath, neteaseId = 5)
        // 播放时用「本地文件」里的那一份，它删掉以后歌单里另一份能读也派不上用场
        val replaced = localFile("${context.filesDir}/replaced.mp3", neteaseId = 7)
        val spare = localFile(File(tempFolder.root, "spare.mp3").apply { writeText("x") }.absolutePath, neteaseId = 7)
        val downloads = mock(LocalMediaDownloadAccess::class.java)
        doReturn(true).`when`(downloads).isLikelyManagedDownloadSong(context, download)
        val previous = LocalMediaHostAccess.replaceForTest(
            LocalMediaHostAccess.Binding(downloads, mock(LocalMediaCoverAccess::class.java), CrashLogCleanup { false })
        )
        try {
            val mix = LocalPlaylist(id = 12L, name = "Mix", songs = mutableListOf(inMix, download, spare))
            val playlists = listOf(localFiles(readable, deleted, unknown, replaced), mix)
            val other = netease(1).copy(channelId = "bilibili", album = "Bilibili")

            assertEquals(
                listOf(netease(2), netease(3), netease(5), netease(6), netease(7), other),
                ((1L..7L).map(::netease) + other).withoutLocalCopies(context, playlists)
            )
        } finally {
            LocalMediaHostAccess.replaceForTest(previous)
        }
    }

    @Test
    fun `several files of one song are listed once and nothing else allocates`() {
        val first = localFile("/music/a.flac", neteaseId = 5)
        val second = localFile("/music/a.mp3", neteaseId = 5)

        assertEquals(listOf(first), NeteaseLibraryCopies.of(listOf(localFiles(first, second))).imported)
        assertSame(NeteaseLibraryCopies.EMPTY, NeteaseLibraryCopies.of(listOf(localFiles(localFile("/music/plain.mp3")))))
    }

    @Test
    fun `adding a song to a playlist does not make the pages rebuild their downloaded songs`() = runTest {
        val file = localFile("/music/a.flac", neteaseId = 5)
        val mix = LocalPlaylist(id = 12L, name = "Mix", songs = mutableListOf())
        val copies = MutableStateFlow(NeteaseLibraryCopies.of(listOf(localFiles(file), mix)))
        val seen = mutableListOf<NeteaseLibraryCopies>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { copies.collect { seen += it } }

        copies.value = NeteaseLibraryCopies.of(listOf(localFiles(file.copy()), mix.copy(songs = mutableListOf(netease(8)))))
        assertEquals(1, seen.size)

        val newFile = localFile("/music/b.flac", neteaseId = 6)
        copies.value = NeteaseLibraryCopies.of(listOf(localFiles(file, newFile), mix))
        assertEquals("a newly imported file has to show up", listOf(file, newFile), seen.last().imported)

        // 同一首歌换了一份文件，播放要用新的
        copies.value = NeteaseLibraryCopies.of(listOf(localFiles(localFile("/music/a.mp3", neteaseId = 5), newFile), mix))
        assertEquals("/music/a.mp3", seen.last().imported.first().localFilePath)
    }

    @Test
    fun `downloaded songs come first and imported ones fill in what is missing`() {
        val downloaded = localFile("/downloads/five.flac", neteaseId = 5)
        val sameSong = localFile("/music/five.mp3", neteaseId = 5)
        val other = localFile("/music/six.mp3", neteaseId = 6)

        assertEquals(listOf(downloaded, other), mergeDownloadedSongs(listOf(downloaded), listOf(sameSong, other)))
        assertEquals(listOf(other), mergeDownloadedSongs(emptyList(), listOf(other)))
    }

    @Test
    fun `a scanned download directory does not list its files twice`() {
        // 旧的下载记录里可能没有网易云标识，只能靠文件认出是同一首
        val downloaded = localFile("/downloads/five.flac")
        val scanned = localFile("/downloads/five.flac", neteaseId = 5)

        assertEquals(listOf(downloaded), mergeDownloadedSongs(listOf(downloaded), listOf(scanned)))
    }

    private fun localFiles(vararg songs: SongItem) =
        LocalPlaylist(id = LocalFilesPlaylist.SYSTEM_ID, name = "Local Files", songs = songs.toMutableList())

    private fun localFile(path: String, neteaseId: Long? = null) = SongItem(
        id = path.hashCode().toLong(), name = path.substringAfterLast('/'), artist = "artist",
        album = LocalSongSupport.LOCAL_ALBUM_IDENTITY, albumId = 0L, durationMs = 200_000L, coverUrl = null,
        mediaUri = path, localFilePath = path, channelId = "local", audioId = path.hashCode().toString(),
        sourceStableKey = neteaseId?.let { "$it|netease|" }
    )

    private fun netease(id: Long) = SongItem(
        id = id, name = "n$id", artist = "a", album = "Netease", albumId = 0L,
        durationMs = 240_000L, coverUrl = null, channelId = "netease"
    )
}
