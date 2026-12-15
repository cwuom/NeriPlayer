package moe.ouom.neriplayer.core.download.manager.state

import moe.ouom.neriplayer.core.download.catalog.DownloadedSongCatalogIndex
import moe.ouom.neriplayer.core.download.catalog.buildDownloadedSongCatalogIndex
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadedSongCatalogStateTest {
    private val song = DownloadedSong(
        id = 1L,
        name = "Song",
        artist = "Artist",
        album = "Album",
        filePath = "/music/Song.flac",
        fileSize = 10L,
        downloadTime = 1L
    )

    @Test
    fun `starts empty and not ready`() {
        val state = DownloadedSongCatalogState()

        assertTrue(state.songs.value.isEmpty())
        assertTrue(state.legacyPreviewClips.value.isEmpty())
        assertEquals(0, state.presenceVersion.value)
        assertSame(DownloadedSongCatalogIndex.EMPTY, state.index)
        assertFalse(state.ready)
        assertNull(state.rootKey)
        assertEquals(0L, state.persistenceRevision())
        assertEquals(0L, state.metadataRevision())
    }

    @Test
    fun `publishing songs, index and root updates the readable state`() {
        val state = DownloadedSongCatalogState()
        val index = buildDownloadedSongCatalogIndex(listOf(song))

        state.updateIndex(index)
        state.markReady()
        state.publishSongs(listOf(song))
        state.updateRootKey("root")
        state.updateLegacyPreviewClips(mapOf("ref" to 5L))

        assertSame(index, state.index)
        assertTrue(state.ready)
        assertEquals(listOf(song), state.songs.value)
        assertEquals("root", state.rootKey)
        assertEquals(mapOf("ref" to 5L), state.legacyPreviewClips.value)

        state.updateRootKey(null)
        assertNull(state.rootKey)
    }

    @Test
    fun `revisions and presence version only move forward through named methods`() {
        val state = DownloadedSongCatalogState()

        assertEquals(1L, state.advancePersistenceRevision())
        assertEquals(2L, state.advancePersistenceRevision())
        assertEquals(1L, state.advanceMetadataRevision())
        state.bumpPresenceVersion()
        state.bumpPresenceVersion()

        assertEquals(2L, state.persistenceRevision())
        assertEquals(1L, state.metadataRevision())
        assertEquals(2, state.presenceVersion.value)
    }

    @Test
    fun `test hook restores all counters`() {
        val state = DownloadedSongCatalogState()
        state.advancePersistenceRevision()
        state.advanceMetadataRevision()
        state.bumpPresenceVersion()

        state.restoreCountersForTest(persistenceRevision = 7L, metadataRevision = 8L, presenceVersion = 9)

        assertEquals(7L, state.persistenceRevision())
        assertEquals(8L, state.metadataRevision())
        assertEquals(9, state.presenceVersion.value)
    }

    @Test
    fun `test fixture restores the previous index, readiness and root`() {
        val state = DownloadedSongCatalogState()
        val previousIndex = buildDownloadedSongCatalogIndex(listOf(song))
        state.updateIndex(previousIndex)
        state.updateRootKey("previous-root")
        val restore = state.captureIndexStateForTest()

        state.updateIndex(DownloadedSongCatalogIndex.EMPTY)
        state.markReady()
        state.updateRootKey("fixture-root")
        restore()

        assertSame(previousIndex, state.index)
        assertFalse(state.ready)
        assertEquals("previous-root", state.rootKey)
    }

    @Test
    fun `metadata sync mutex is shared and unlocked initially`() {
        val state = DownloadedSongCatalogState()

        assertSame(state.metadataSyncMutex, state.metadataSyncMutex)
        assertFalse(state.metadataSyncMutex.isLocked)
    }
}
