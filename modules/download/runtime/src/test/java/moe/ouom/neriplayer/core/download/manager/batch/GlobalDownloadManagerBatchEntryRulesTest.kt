package moe.ouom.neriplayer.core.download.manager.batch

import moe.ouom.neriplayer.core.download.manager.batch.recovery.isUsableFinalizationAudioEntry
import moe.ouom.neriplayer.core.download.manager.batch.recovery.matchesFinalizationCandidateName
import moe.ouom.neriplayer.core.download.manager.batch.recovery.matchesFinalizationStoredName
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import moe.ouom.neriplayer.core.download.StoredEntry

@RunWith(AndroidJUnit4::class)
class GlobalDownloadManagerBatchEntryRulesTest {
    @Test
    fun `initial downloaded audio must be a formal local file with content`() {
        assertTrue(isUsableInitialDownloadedAudio(entry("Song.mp3")))
        assertTrue(isUsableInitialDownloadedAudio(entry("Song.mp3", size = 0L, sizeKnown = false)))
        assertFalse(isUsableInitialDownloadedAudio(entry("Song.mp3", size = 0L)))
        assertFalse(isUsableInitialDownloadedAudio(entry(PENDING_NAME)))
        assertFalse(isUsableInitialDownloadedAudio(entry("Song.mp3", reference = "https://cdn/Song.mp3")))
    }

    @Test
    fun `finalization audio may be pending but must be a local non directory file`() {
        assertTrue(isUsableFinalizationAudioEntry(entry(PENDING_NAME)))
        assertTrue(isUsableFinalizationAudioEntry(entry("Song.mp3", size = 0L, sizeKnown = false)))
        assertFalse(isUsableFinalizationAudioEntry(entry("Song.mp3", size = 0L)))
        assertFalse(isUsableFinalizationAudioEntry(entry("Song.mp3").copy(isDirectory = true)))
        assertFalse(isUsableFinalizationAudioEntry(entry("Song.mp3", reference = "https://cdn/Song.mp3")))
    }

    @Test
    fun `finalization names accept exact and provider numbered copies only`() {
        assertTrue(matchesFinalizationStoredName("Song.mp3", "Song.mp3"))
        assertTrue(matchesFinalizationStoredName("Song (1).mp3", "Song.mp3"))
        assertFalse(matchesFinalizationStoredName("Other.mp3", "Song.mp3"))

        assertTrue(matchesFinalizationCandidateName(entry("Song (2).mp3"), listOf("Other", "Song")))
        assertFalse(matchesFinalizationCandidateName(entry("Song (2).mp3"), listOf("Other")))
    }

    private fun entry(
        name: String,
        size: Long = 5L,
        sizeKnown: Boolean = true,
        reference: String = "/music/$name"
    ): StoredEntry {
        return StoredEntry(name, reference, reference, null, size, 1L, sizeKnown = sizeKnown)
    }

    private companion object {
        const val PENDING_NAME = "Song.mp3.npdl_pending.op-1.pending"
    }
}
