package moe.ouom.neriplayer.core.download.manager.catalog

import moe.ouom.neriplayer.core.download.manager.catalog.delete.downloadedSongDeletionKeys
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GlobalDownloadManagerDeletionBarrierTest {
    private val manager = GlobalDownloadManager
    private val begun = mutableListOf<String>()

    @After
    fun tearDown() {
        manager.catalogDeletion.endDownloadedSongDeletion(begun.toList())
        begun.clear()
    }

    @Test
    fun `deletion barrier is reference counted per song`() = runTest {
        assertFalse(manager.catalogDeletion.isDownloadedSongDeletionActive())
        assertTrue(manager.catalogDeletion.awaitAllDownloadedSongDeletions())

        begin("a", "a", "b")
        end("a")
        assertTrue(manager.catalogDeletion.isDownloadedSongDeletionActive())
        assertTrue(manager.catalogDeletion.awaitDownloadedSongDeletion(listOf("c", " ")))
        assertTrue(manager.catalogDeletion.awaitDownloadedSongDeletion(emptyList()))

        end("a", "b")
        assertFalse(manager.catalogDeletion.isDownloadedSongDeletionActive())
        assertTrue(manager.catalogDeletion.awaitDownloadedSongDeletion(listOf("a", "b")))
    }

    @Test
    fun `waiting for a deletion that never ends times out`() = runTest {
        begin("a")

        assertFalse(manager.catalogDeletion.awaitDownloadedSongDeletion(listOf("a")))
        assertFalse(manager.catalogDeletion.awaitAllDownloadedSongDeletions())
    }

    @Test
    fun `waiters resume once the deletion ends`() = runTest {
        begin("a")
        val one = async { manager.catalogDeletion.awaitDownloadedSongDeletion(listOf("a")) }
        val all = async { manager.catalogDeletion.awaitAllDownloadedSongDeletions() }
        runCurrent()
        assertFalse(one.isCompleted)
        assertFalse(all.isCompleted)

        end("a")

        assertTrue(one.await())
        assertTrue(all.await())
    }

    @Test
    fun `deletion keys use trimmed stable keys and skip songs without one`() {
        val keys = downloadedSongDeletionKeys(
            listOf(downloaded(" 1|Album| "), downloaded(" "), downloaded(null), downloaded("1|Album|"))
        )

        assertEquals(setOf("1|Album|"), keys)
    }

    private fun begin(vararg keys: String) {
        begun += keys
        manager.catalogDeletion.beginDownloadedSongDeletion(keys.toList())
    }

    private fun end(vararg keys: String) {
        keys.forEach(begun::remove)
        manager.catalogDeletion.endDownloadedSongDeletion(keys.toList())
    }

    private fun downloaded(stableKey: String?): DownloadedSong {
        return DownloadedSong(
            id = 1L,
            name = "Song",
            artist = "Artist",
            album = "Album",
            filePath = "/music/Song.mp3",
            fileSize = 1L,
            downloadTime = 1L,
            stableKey = stableKey
        )
    }
}
