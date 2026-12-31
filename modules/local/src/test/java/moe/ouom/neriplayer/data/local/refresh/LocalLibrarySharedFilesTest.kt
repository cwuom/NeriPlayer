package moe.ouom.neriplayer.data.local.refresh

import org.junit.Assert.assertEquals
import org.junit.Test

class LocalLibrarySharedFilesTest {
    private val selected = fileSong("$MUSIC/A.flac", mediaStoreUri(1))
    private val current = selected.copy(mediaUri = mediaStoreUri(2))
    private val reused = fileSong(null, mediaStoreUri(1))

    @Test
    fun `a selected file with a new row does not also remove the URI only owner of its old row`() {
        for (songs in listOf(listOf(reused, current), listOf(current, reused))) {
            assertEquals(listOf(current), songsSharingFiles(songs, listOf(selected)))
            assertEquals(songs, songsSharingFiles(songs, listOf(selected, reused)))
        }
    }

    @Test
    fun `URI only selection and deletion still match when no path is available`() {
        assertEquals(listOf(reused), songsSharingFiles(listOf(reused), listOf(selected)))
        assertEquals(listOf(selected), songsSharingFiles(listOf(selected), listOf(reused)))
    }
}
