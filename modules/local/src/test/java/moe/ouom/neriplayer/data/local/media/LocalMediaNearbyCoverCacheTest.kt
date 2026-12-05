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
