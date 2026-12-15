package moe.ouom.neriplayer.data.local.media

import moe.ouom.neriplayer.data.local.media.cover.directoryCoverLookupKey
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LocalMediaSongCacheInvalidationTest {
    private val media = LocalMediaTestGraph()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var album: File
    private lateinit var other: File

    @Before
    fun cacheTwoFolders() {
        media.cacheInvalidation.clearCoverLookupCache()
        album = tempFolder.newFolder("album").also { File(it, "cover.jpg").writeBytes(byteArrayOf(1)) }
        other = tempFolder.newFolder("other").also { File(it, "folder.png").writeBytes(byteArrayOf(2)) }
        assertEquals(File(album, "cover.jpg"), media.fileCoverLookup.findDirectoryCover(album))
        assertEquals(File(other, "folder.png"), media.fileCoverLookup.findDirectoryCover(other))
        assertEquals(listOf(File(album, "cover.jpg")), media.directoryIndex.directoryFileIndex(album).files)
        assertEquals(listOf(File(other, "folder.png")), media.directoryIndex.directoryFileIndex(other).files)
    }

    @After
    fun clearCaches() {
        media.cacheInvalidation.clearCoverLookupCache()
    }

    @Test
    fun `local songs drop the cached cover and file index of their own folder`() {
        media.cacheInvalidation.invalidateSongAssetCaches(song(localFilePath = File(album, "song.flac").absolutePath))

        assertEquals(setOf(directoryCoverLookupKey(other)), directoryCoverKeys())
        assertEquals(setOf(other.absolutePath), directoryIndexKeys())
    }

    @Test
    fun `songs without a local folder keep every folder cache`() {
        media.cacheInvalidation.invalidateSongAssetCaches(song(mediaUri = "content://media/external/audio/media/9"))

        assertEquals(
            setOf(directoryCoverLookupKey(album), directoryCoverLookupKey(other)),
            directoryCoverKeys()
        )
        assertEquals(setOf(album.absolutePath, other.absolutePath), directoryIndexKeys())
    }

    @Test
    fun `blank or parentless local paths keep every folder cache`() {
        media.cacheInvalidation.invalidateSongAssetCaches(song(localFilePath = " "))
        media.cacheInvalidation.invalidateSongAssetCaches(song(localFilePath = "song.flac"))

        assertEquals(
            setOf(directoryCoverLookupKey(album), directoryCoverLookupKey(other)),
            directoryCoverKeys()
        )
        assertEquals(setOf(album.absolutePath, other.absolutePath), directoryIndexKeys())
    }

    private fun directoryCoverKeys(): Set<String> =
        media.coverCache.directoryKeys()

    private fun directoryIndexKeys(): Set<String> =
        media.directoryIndex.keys()

    private fun song(localFilePath: String? = null, mediaUri: String? = null) = SongItem(
        id = 9L,
        name = "Song",
        artist = "Artist",
        album = "Album",
        albumId = 0L,
        durationMs = 1_000L,
        coverUrl = null,
        mediaUri = mediaUri,
        localFilePath = localFilePath
    )
}
