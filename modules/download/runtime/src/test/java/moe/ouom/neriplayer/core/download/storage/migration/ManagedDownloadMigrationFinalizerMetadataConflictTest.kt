package moe.ouom.neriplayer.core.download.storage.migration

import moe.ouom.neriplayer.core.download.storage.migration.copy.InputStreamManagedMigrationEntryReader
import moe.ouom.neriplayer.core.download.storage.migration.copy.sha256MigrationContent
import moe.ouom.neriplayer.core.download.storage.migration.plan.CopiedMigrationEntry
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationEntry
import moe.ouom.neriplayer.core.download.storage.migration.recovery.ManagedDownloadMigrationFinalizer
import android.content.Context
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.data.model.download.storage.StorageMutationResult
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito.mock
import moe.ouom.neriplayer.core.download.StoredEntry

class ManagedDownloadMigrationFinalizerMetadataConflictTest {

    @Test
    fun `existing metadata target is rewritten from source after receipt reuse`() = runBlocking {
        assertConflictingMetadataIsRewritten(reusedFromReceipt = true)
    }

    @Test
    fun `non authoritative existing metadata target is rewritten from source`() = runBlocking {
        assertConflictingMetadataIsRewritten(reusedFromReceipt = false)
    }

    @Test
    fun `metadata written once is kept while its source is unchanged`() = runBlocking {
        assertEquals(0 to "copied title", rewriteAfterSingleWrite(sourceTitleNow = "copied title"))
    }

    @Test
    fun `a source edited after the single write is rewritten from its current content`() = runBlocking {
        assertEquals(1 to "edited title", rewriteAfterSingleWrite(sourceTitleNow = "edited title"))
    }

    /** 复制时按 "copied title" 一次写成目标，改写前源文件变成 [sourceTitleNow]；返回改写次数和目标标题 */
    private suspend fun rewriteAfterSingleWrite(sourceTitleNow: String): Pair<Int, String> {
        val directory = Files.createTempDirectory("migration-single-write").toFile()
        try {
            val source = entry(directory, "source", "track.mp3.npmeta.json")
            val target = entry(directory, "target", "track.mp3.npmeta.json")
            val copiedText = JSONObject().put("title", "copied title").toString()
            val original = ManagedMigrationEntry(null, source.entry)
            target.file.writeText(copiedText)
            source.file.writeText(JSONObject().put("title", sourceTitleNow).toString())
            var writes = 0
            val finalizer = ManagedDownloadMigrationFinalizer(
                tag = "single-write",
                rewriteParallelism = { 1 },
                deleteParallelism = { 1 },
                readText = { _, reference -> File(reference).readText() },
                entryReader = InputStreamManagedMigrationEntryReader { _, entry -> File(entry.reference).inputStream() },
                writeRootText = { _, _, _, content ->
                    writes++
                    target.file.writeText(content)
                    target.entry
                },
                deleteReference = { _, _, _ -> StorageMutationResult.Missing },
                rewriteMetadataReferences = ManagedDownloadStorage::rewriteManagedMetadataReferences
            )
            val result = finalizer.rewriteMigratedMetadataReferences(
                context = mock(Context::class.java),
                targetRoot = ManagedDownloadRootHandle.FileRoot(directory),
                copiedEntries = listOf(
                    CopiedMigrationEntry(
                        original = original,
                        copiedEntry = target.entry,
                        createdNew = true,
                        verifiedTargetDigest = sha256MigrationContent(copiedText.byteInputStream()),
                        metadataFinalized = true,
                        finalizedFromSourceText = copiedText
                    )
                )
            )
            assertEquals(0, result.failedFiles)
            return writes to JSONObject(target.file.readText()).getString("title")
        } finally {
            directory.deleteRecursively()
        }
    }

    private suspend fun assertConflictingMetadataIsRewritten(
        reusedFromReceipt: Boolean
    ) {
        val directory = Files.createTempDirectory("migration-metadata-conflict").toFile()
        try {
            val sourceAudio = entry(directory, "source", "track.mp3")
            val targetAudio = entry(directory, "target", "track.mp3")
            val sourceMetadata = entry(directory, "source", "track.mp3.npmeta.json")
            val targetMetadata = entry(directory, "target", "track.mp3.npmeta.json")
            sourceMetadata.file.writeText(
                JSONObject()
                    .put("title", "source title")
                    .put("mediaUri", sourceAudio.file.toURI().toString())
                    .toString()
            )
            targetMetadata.file.writeText(JSONObject().put("title", "target title").toString())

            val copiedEntries = listOf(
                CopiedMigrationEntry(
                    original = ManagedMigrationEntry(null, sourceAudio.entry),
                    copiedEntry = targetAudio.entry,
                    createdNew = false
                ),
                CopiedMigrationEntry(
                    original = ManagedMigrationEntry(null, sourceMetadata.entry),
                    copiedEntry = targetMetadata.entry,
                    createdNew = false,
                    sourceAuthoritative = false,
                    verifiedTargetDigest = "a".repeat(64),
                    reusedFromReceipt = reusedFromReceipt
                )
            )
            val finalizer = ManagedDownloadMigrationFinalizer(
                tag = "ManagedDownloadMigrationFinalizerMetadataConflictTest",
                rewriteParallelism = { 1 },
                deleteParallelism = { 1 },
                readText = { _, reference -> File(reference).readText() },
                entryReader = InputStreamManagedMigrationEntryReader { _, entry ->
                    File(entry.reference).inputStream()
                },
                writeRootText = { _, _, _, content ->
                    targetMetadata.file.writeText(content)
                    targetMetadata.entry.copy(
                        sizeBytes = targetMetadata.file.length(),
                        lastModifiedMs = targetMetadata.file.lastModified()
                    )
                },
                deleteReference = { _, _, _ -> StorageMutationResult.Missing },
                rewriteMetadataReferences = ManagedDownloadStorage::rewriteManagedMetadataReferences
            )

            val result = finalizer.rewriteMigratedMetadataReferences(
                context = mock(Context::class.java),
                targetRoot = ManagedDownloadRootHandle.FileRoot(directory),
                copiedEntries = copiedEntries
            )

            assertEquals(0, result.failedFiles)
            assertEquals("source title", JSONObject(targetMetadata.file.readText()).getString("title"))
            assertEquals(
                targetAudio.file.toURI().toString(),
                JSONObject(targetMetadata.file.readText()).getString("mediaUri")
            )
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun entry(
        directory: File,
        child: String,
        name: String
    ): TestEntry {
        val childDirectory = File(directory, child).apply { mkdirs() }
        val file = File(childDirectory, name)
        return TestEntry(
            file = file,
            entry = StoredEntry(
                name = name,
                reference = file.absolutePath,
                mediaUri = file.toURI().toString(),
                localFilePath = file.absolutePath,
                sizeBytes = file.length(),
                lastModifiedMs = file.lastModified()
            )
        )
    }

    private data class TestEntry(
        val file: File,
        val entry: StoredEntry
    )
}
