package moe.ouom.neriplayer.data.local.media

import moe.ouom.neriplayer.data.local.media.cover.nearbyCoverLookupKey
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileFilter
import java.io.FilenameFilter

class LocalMediaNearbyCoverCacheTest {
    private val media = LocalMediaTestGraph()

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Before
    fun clearBefore() {
        media.cacheInvalidation.clearCoverLookupCache()
    }

    @After
    fun clearAfter() {
        media.cacheInvalidation.clearCoverLookupCache()
    }

    @Test
    fun `files without a folder have no nearby cover`() {
        assertNull(media.fileCoverLookup.findNearbyCover(null))
        assertNull(media.fileCoverLookup.findNearbyCover(File("song.flac")))
    }

    @Test
    fun `cover indexing skips music metadata and only rechecks matching images`() {
        val root = tempFolder.newFolder("album")
        val audio = object : File(root, "song.flac") {
            override fun isDirectory(): Boolean = error("unnecessary directory query for $name")
            override fun isFile(): Boolean = error("unnecessary file query for $name")
        }
        var otherChecks = 0
        val other = object : File(root, "other.png") {
            override fun isFile(): Boolean {
                otherChecks++
                return true
            }
        }
        val cover = File(root, "song-Ff09 (2).JpG").apply { writeText("specific") }
        val entries = listOf(audio, other, cover)
        val directory = object : File(root.path) {
            override fun listFiles(filter: FileFilter?) =
                entries.filter { filter == null || filter.accept(it) }.toTypedArray()
            override fun listFiles(filter: FilenameFilter?) =
                entries.filter { filter == null || filter.accept(this, it.name) }.toTypedArray()
        }

        assertEquals(cover, media.fileCoverLookup.findCoverSidecarInDirectory(directory, "song"))
        assertNull(media.fileCoverLookup.findCoverSidecarInDirectory(directory, "missing"))
        assertEquals(1, otherChecks)
    }

    @Test
    fun `mixed case cover folders keep numbered artwork and skip directories named like images`() {
        val root = tempFolder.newFolder("album")
        File(root, "song.jpg").mkdir()
        File(root, "cover.jpg").writeText("fallback")
        val covers = File(root, "cOvErS").apply { mkdir() }
        val numbered = File(covers, "SONG (3).WeBp").apply { writeText("numbered") }
        val audio = File(root, "song.flac")

        assertEquals(numbered.canonicalFile, media.fileCoverLookup.findNearbyCover(audio)?.canonicalFile)
        assertEquals(listOf(covers), media.directoryIndex.directoryFileIndex(root).directories)
        assertEquals(listOf(File(root, "cover.jpg")), media.directoryIndex.directoryFileIndex(root).files)
    }

    @Test
    fun `song named covers are remembered for the current folder state`() {
        val album = tempFolder.newFolder("album")
        val audio = File(album, "song.flac").apply { writeBytes(ByteArray(4)) }
        val cover = File(album, "song.jpg").apply { writeBytes(byteArrayOf(1)) }

        assertEquals(cover, media.fileCoverLookup.findNearbyCover(audio))
        assertEquals(cover.absolutePath, cachedNearbyCover(audio, album))
        assertEquals(cover, media.fileCoverLookup.findNearbyCover(audio))
    }

    @Test
    fun `remembered covers that disappeared are not returned`() {
        val album = tempFolder.newFolder("album")
        val audio = File(album, "song.flac").apply { writeBytes(ByteArray(4)) }
        val cover = File(album, "song.jpg").apply { writeBytes(byteArrayOf(1)) }
        assertEquals(cover, media.fileCoverLookup.findNearbyCover(audio))
        val folderModifiedAt = album.lastModified()

        cover.delete()
        album.setLastModified(folderModifiedAt)

        assertEquals(cover.absolutePath, cachedNearbyCover(audio, album))
        assertNull(media.fileCoverLookup.findNearbyCover(audio))
    }

    private fun cachedNearbyCover(audio: File, album: File): String? =
        media.coverCache.cachedNearbyCover(nearbyCoverLookupKey(audio, album, "song"))?.path
}
