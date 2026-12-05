package moe.ouom.neriplayer.core.download.storage.recovery

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ManagedDownloadLegacyStagingMigrationTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `legacy staging entries are moved into the filesDir staging directory`() {
        val legacyDir = tempFolder.newFolder("cache", "download_staging")
        val targetDir = File(tempFolder.newFolder("files"), "download_staging")
        File(legacyDir, "song.part").writeText("audio")
        val operationDir = File(legacyDir, "operation-1").apply { mkdirs() }
        File(operationDir, "song.part.meta").writeText("meta")

        val result = ManagedDownloadRecoveryFiles.migrateStagingDirectory(legacyDir, targetDir)

        assertEquals(LegacyStagingMigrationResult(movedCount = 2), result)
        assertEquals("audio", File(targetDir, "song.part").readText())
        assertEquals("meta", File(targetDir, "operation-1/song.part.meta").readText())
        assertFalse(legacyDir.exists())
    }

    @Test
    fun `entries fall back to copy when rename fails`() {
        val legacyDir = tempFolder.newFolder("cache", "download_staging")
        val targetDir = File(tempFolder.newFolder("files"), "download_staging")
        File(legacyDir, "song.part").writeText("partial-audio")

        val result = ManagedDownloadRecoveryFiles.migrateStagingDirectory(
            legacyDir = legacyDir,
            targetDir = targetDir,
            renameTo = { _, _ -> false }
        )

        assertEquals(LegacyStagingMigrationResult(movedCount = 1), result)
        assertEquals("partial-audio", File(targetDir, "song.part").readText())
        assertFalse(File(legacyDir, "song.part").exists())
    }

    @Test
    fun `an occupied target is reported as skipped and never deletes the legacy entry`() {
        val legacyDir = tempFolder.newFolder("cache", "download_staging")
        val targetDir = File(tempFolder.newFolder("files"), "download_staging").apply { mkdirs() }
        File(legacyDir, "song.part").writeText("legacy")
        File(targetDir, "song.part").writeText("current")

        val result = ManagedDownloadRecoveryFiles.migrateStagingDirectory(legacyDir, targetDir)

        assertEquals(LegacyStagingMigrationResult(skippedCount = 1), result)
        assertEquals("current", File(targetDir, "song.part").readText())
        assertTrue(File(legacyDir, "song.part").exists())
    }
}
