package moe.ouom.neriplayer.core.download.storage.recovery

import java.io.File
import java.nio.file.Files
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

    @Test
    fun `a failed rename never deletes a target another migrator produced`() {
        val legacyDir = tempFolder.newFolder("cache", "download_staging")
        val targetDir = File(tempFolder.newFolder("files"), "download_staging")
        File(legacyDir, "song.part").writeText("legacy")

        val result = ManagedDownloadRecoveryFiles.migrateStagingDirectory(
            legacyDir = legacyDir,
            targetDir = targetDir,
            renameTo = { source, target ->
                // 模拟另一个迁移者抢先落地了同名目标，随后本次 rename 失败
                target.writeText("winner")
                source.delete()
                false
            }
        )

        // 失败清理只能动自己创建的临时副本，不能删掉并发迁移者已经写好的目标
        assertEquals("winner", File(targetDir, "song.part").readText())
        assertEquals(LegacyStagingMigrationResult(failedCount = 1), result)
    }

    @Test
    fun `a source that cannot be deleted is reported as a failure`() {
        val legacyDir = tempFolder.newFolder("cache", "download_staging")
        val targetDir = File(tempFolder.newFolder("files"), "download_staging")
        File(legacyDir, "song.part").writeText("legacy")

        val result = ManagedDownloadRecoveryFiles.migrateStagingDirectory(
            legacyDir = legacyDir,
            targetDir = targetDir,
            renameTo = { _, _ -> false },
            deleteSource = { false }
        )

        // 复制成功但源文件删不掉时必须上报失败，不能谎报迁移完成
        assertEquals(LegacyStagingMigrationResult(failedCount = 1), result)
        assertEquals("legacy", File(targetDir, "song.part").readText())
        assertTrue(File(legacyDir, "song.part").exists())
    }

    @Test
    fun `copy fallback keeps the legacy modification time`() {
        val legacyDir = tempFolder.newFolder("cache", "download_staging")
        val targetDir = File(tempFolder.newFolder("files"), "download_staging")
        val legacyModifiedAt = 1_600_000_000_000L
        File(legacyDir, "song.part").apply {
            writeText("audio")
            setLastModified(legacyModifiedAt)
        }
        val operationDir = File(legacyDir, "operation-1").apply { mkdirs() }
        val nested = File(operationDir, "song.part.meta").apply {
            writeText("meta")
            setLastModified(legacyModifiedAt)
        }
        operationDir.setLastModified(legacyModifiedAt)

        ManagedDownloadRecoveryFiles.migrateStagingDirectory(
            legacyDir = legacyDir,
            targetDir = targetDir,
            renameTo = { _, _ -> false }
        )

        // 复制会重置修改时间；不还原的话，已过期的旧断点会被当成新断点继续恢复
        assertEquals(legacyModifiedAt, File(targetDir, "song.part").lastModified())
        assertEquals(legacyModifiedAt, File(targetDir, "operation-1/song.part.meta").lastModified())
        assertFalse(nested.exists())
    }

    @Test
    fun `a failed legacy listing is reported and keeps the source`() {
        val legacyDir = tempFolder.newFolder("cache", "download_staging")
        val source = File(legacyDir, "song.part").apply { writeText("audio") }
        val unreadable = object : File(legacyDir.absolutePath) {
            override fun listFiles(): Array<File>? = null
        }

        val result = ManagedDownloadRecoveryFiles.migrateStagingDirectory(unreadable, tempFolder.newFolder("target"))

        assertEquals(1, result.failedCount)
        assertEquals("audio", source.readText())
    }

    @Test
    fun `copy fallback never follows directory links or deletes their contents`() {
        val legacy = tempFolder.newFolder("cache", "download_staging")
        val target = tempFolder.newFolder("files", "download_staging")
        val operation = File(legacy, "op").apply { mkdirs() }
        val other = tempFolder.newFolder("other")
        val unrelated = File(other, "keep").apply { writeText("unrelated") }
        Files.createSymbolicLink(File(operation, "link").toPath(), other.toPath())

        val result = ManagedDownloadRecoveryFiles.migrateStagingDirectory(legacy, target, renameTo = { _, _ -> false })

        assertEquals(1, result.failedCount)
        assertEquals("unrelated", unrelated.readText())
        assertTrue(operation.exists())
        assertTrue(target.listFiles()!!.isEmpty())
    }

    @Test
    fun `abandoned migration temporaries are swept by the next pass`() {
        val legacyDir = File(tempFolder.root, "cache/download_staging")
        val targetDir = tempFolder.newFolder("files", "download_staging")
        val abandoned = File(targetDir, "song.part.12345678-1234-4123-8123-123456789abc.migrating").apply {
            writeText("half copied audio")
            setLastModified(System.currentTimeMillis() - 2 * 60 * 60 * 1000L)
        }
        val inFlight = File(targetDir, "other.part.12345678-1234-4123-8123-123456789abc.migrating").apply {
            writeText("copy in progress")
        }
        val unrelated = File(targetDir, "other.migrating").apply {
            writeText("keep")
            setLastModified(abandoned.lastModified())
        }

        ManagedDownloadRecoveryFiles.migrateStagingDirectory(
            legacyDir = legacyDir,
            targetDir = targetDir,
            renameTo = { _, _ -> false }
        )

        // 进程被杀后残留的半成品必须被清掉，正在进行的副本不能误删
        assertFalse(abandoned.exists())
        assertTrue(inFlight.exists())
        assertEquals("keep", unrelated.readText())
    }
}
