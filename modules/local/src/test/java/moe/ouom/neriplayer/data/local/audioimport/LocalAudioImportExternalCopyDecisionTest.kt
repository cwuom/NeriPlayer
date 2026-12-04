package moe.ouom.neriplayer.data.local.audioimport

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LocalAudioImportExternalCopyDecisionTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `missing, directory and empty targets are always copied again`() {
        val missing = File(temporaryFolder.root, "missing.flac")
        val directory = temporaryFolder.newFolder("song.flac")
        val empty = temporaryFolder.newFile("empty.flac")

        assertTrue(shouldCopyExternalAudio(missing, expectedBytes = 4))
        assertTrue(shouldCopyExternalAudio(directory, expectedBytes = 4))
        assertTrue(shouldCopyExternalAudio(empty, expectedBytes = null))
    }

    @Test
    fun `existing targets are copied again only when their size disagrees with the source`() {
        val target = temporaryFolder.newFile("track.flac").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }

        assertFalse(shouldCopyExternalAudio(target, expectedBytes = 4))
        assertFalse(shouldCopyExternalAudio(target, expectedBytes = null))
        assertTrue(shouldCopyExternalAudio(target, expectedBytes = 5))
    }

    @Test
    fun `copies are complete only when bytes arrived and match a known size`() {
        assertFalse(isExternalAudioCopySizeComplete(expectedBytes = null, copiedBytes = 0))
        assertTrue(isExternalAudioCopySizeComplete(expectedBytes = null, copiedBytes = 3))
        assertTrue(isExternalAudioCopySizeComplete(expectedBytes = 3, copiedBytes = 3))
        assertFalse(isExternalAudioCopySizeComplete(expectedBytes = 4, copiedBytes = 3))
    }
}
