package moe.ouom.neriplayer.core.player.persistence

import moe.ouom.neriplayer.core.player.persistence.metadata.LocalSongAssetWriter
import moe.ouom.neriplayer.core.player.testing.locatePlayerProjectFile
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerManagerPersistenceReferenceTest {
    @Test
    fun `metadata and sidecar writes route local references through the managed completion gate`() {
        val source = locatePlayerProjectFile(
            "app/src/main/java/moe/ouom/neriplayer/core/player/persistence/metadata/" +
                "LocalSongAssetWriter.kt"
        ).readText()
        val embeddedWrite = source.substringAfter("internal suspend fun writeLocalEditableMetadata")
            .substringBefore("private suspend fun resolveLocalMetadataWriteReference")
        val referenceResolver = source.substringAfter(
            "private suspend fun resolveLocalMetadataWriteReference"
        ).substringBefore("internal suspend fun resolveLocalSidecarWriteSong")
        val sidecarResolver = source.substringAfter(
            "internal suspend fun resolveLocalSidecarWriteSong"
        ).substringBefore("internal fun showLocalEditableMetadataWriteFeedback")

        assertTrue(
            embeddedWrite.contains("?: return LocalMediaMetadataWriteOutcome.NOT_WRITABLE")
        )
        assertFalse(referenceResolver.contains("return directReference"))
        assertTrue(referenceResolver.contains("resolvePermittedLocalPlaybackUri("))
        assertTrue(sidecarResolver.contains("?: return null"))
        assertFalse(sidecarResolver.contains("?: return song"))
    }

}
