package moe.ouom.neriplayer.core.download.catalog

import moe.ouom.neriplayer.data.model.download.DownloadedSong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadedSongCatalogDeltaTest {
    @Test
    fun `delta index matches a full rebuild after replacement and removal`() {
        val first = song(
            stableKey = "source|1|",
            filePath = "/music/first.mp3",
            name = "first"
        )
        val second = song(
            stableKey = "source|2|",
            filePath = "/music/second.mp3",
            name = "second"
        )
        val replacement = first.copy(
            filePath = "/music/first-renamed.mp3",
            name = "first renamed",
            downloadTime = 3L
        )
        val previous = listOf(second, first)
        val current = listOf(replacement)
        val delta = buildDownloadedSongCatalogDelta(previous, current)

        assertEquals(listOf(replacement), delta.upserts)
        assertEquals(setOf(second.stableKey), delta.removedStableKeys)
        assertTrue(!delta.requiresFullPersistence)

        val incrementallyBuilt = applyDownloadedSongCatalogDelta(
            previousIndex = buildDownloadedSongCatalogIndex(previous),
            previousSongs = previous,
            currentSongs = current
        )
        assertEquals(buildDownloadedSongCatalogIndex(current), incrementallyBuilt)
    }

    @Test
    fun `unkeyed entries request full persistence because Room preview has no identity`() {
        val unkeyed = song(
            stableKey = null,
            filePath = "/music/unkeyed.mp3",
            name = "unkeyed"
        )

        val delta = buildDownloadedSongCatalogDelta(emptyList(), listOf(unkeyed))

        assertTrue(delta.requiresFullPersistence)
    }

    @Test
    fun `several files of the same song request full persistence`() {
        val flac = song(stableKey = "source|1|", filePath = "/music/a.flac", name = "a")
        val copy = song(stableKey = "source|1|", filePath = "/music/a (1).mp3", name = "a")
        val added = song(stableKey = "source|2|", filePath = "/music/b.mp3", name = "b")

        assertTrue(buildDownloadedSongCatalogDelta(listOf(flac, copy), listOf(flac, copy, added)).requiresFullPersistence)
        assertTrue(buildDownloadedSongCatalogDelta(listOf(flac, copy), listOf(copy, added)).requiresFullPersistence)
        assertFalse(buildDownloadedSongCatalogDelta(listOf(flac), listOf(flac, added)).requiresFullPersistence)
    }

    private fun song(
        stableKey: String?,
        filePath: String,
        name: String,
        downloadTime: Long = 1L
    ): DownloadedSong {
        return DownloadedSong(
            id = 1L,
            name = name,
            artist = "artist",
            album = "album",
            filePath = filePath,
            fileSize = 100L,
            downloadTime = downloadTime,
            stableKey = stableKey
        )
    }
}
