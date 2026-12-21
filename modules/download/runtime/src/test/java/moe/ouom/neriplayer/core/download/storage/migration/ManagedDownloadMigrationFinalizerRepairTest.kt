package moe.ouom.neriplayer.core.download.storage.migration

import android.content.Context
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.storage.migration.copy.InputStreamManagedMigrationEntryReader
import moe.ouom.neriplayer.core.download.storage.migration.copy.sha256MigrationContent
import moe.ouom.neriplayer.core.download.storage.migration.plan.CopiedMigrationEntry
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedDownloadMigrationException
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationEntry
import moe.ouom.neriplayer.core.download.storage.migration.recovery.ManagedDownloadMigrationFinalizer
import moe.ouom.neriplayer.core.download.storage.migration.recovery.ManagedMetadataRepairCandidate
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import moe.ouom.neriplayer.data.model.download.storage.StorageMutationResult
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock

/**
 * 旧版本恢复失败后改写过的目标元数据：按源文件算出的内容必须等于首次校验通过的摘要，
 * 当前目标只能在 sourceModifiedAtMs 上不同；其余情况一律拒绝且不写目标
 */
class ManagedDownloadMigrationFinalizerRepairTest {
    private lateinit var directory: File
    private lateinit var sourceAudio: TestEntry
    private lateinit var targetAudio: TestEntry
    private lateinit var sourceMetadata: TestEntry
    private lateinit var targetMetadata: TestEntry
    private var writes = 0
    private var knownEntryPassed: StoredEntry? = null
    private var knownEntryCaptured = false
    private var restoredTimestamp: Long? = null

    @Before
    fun setUp() {
        directory = Files.createTempDirectory("migration-metadata-repair").toFile()
        sourceAudio = entry("source", "track.flac").also { it.file.writeText("audio") }
        targetAudio = entry("target", "track.flac").also { it.file.writeText("audio") }
        sourceMetadata = entry("source", "track.flac.npmeta.json")
        targetMetadata = entry("target", "track.flac.npmeta.json")
        sourceMetadata.file.writeText(
            JSONObject()
                .put("title", "song")
                .put("mediaUri", sourceAudio.file.toURI().toString())
                .put("sourceModifiedAtMs", SOURCE_MODIFIED_AT)
                .toString()
        )
    }

    @After
    fun tearDown() {
        directory.deleteRecursively()
    }

    @Test
    fun `metadata target differing only in source modified time is rewritten from source`() = runBlocking {
        writeTarget(mediaUri = targetAudio.file.toURI().toString(), sourceModifiedAt = OLD_RESUME_MODIFIED_AT)

        val repaired = finalizer().repairChangedMetadataTargets(
            context = mock(Context::class.java),
            targetRoot = ManagedDownloadRootHandle.FileRoot(directory),
            assetCopies = listOf(assetCopy()),
            candidates = listOf(candidate())
        )

        assertEquals(1, writes)
        // 只写入刚核对过身份的那份文档，不按名称另找
        assertTrue(knownEntryCaptured)
        assertEquals(targetMetadata.entry, knownEntryPassed)
        val written = targetMetadata.file.readText()
        val json = JSONObject(written)
        assertEquals(SOURCE_MODIFIED_AT, json.getLong("sourceModifiedAtMs"))
        assertEquals(targetAudio.file.toURI().toString(), json.getString("mediaUri"))
        assertEquals("song", json.getString("title"))
        assertEquals(
            sha256MigrationContent(ByteArrayInputStream(written.toByteArray(Charsets.UTF_8))),
            repaired.single().verifiedTargetDigest
        )
        assertEquals(sourceMetadata.entry.lastModifiedMs, restoredTimestamp)
        assertEquals(originalDigest(), repaired.single().verifiedTargetDigest)
    }

    @Test
    fun `rendering that differs from the first verified target is refused`() = runBlocking {
        writeTarget(mediaUri = targetAudio.file.toURI().toString(), sourceModifiedAt = OLD_RESUME_MODIFIED_AT)

        assertTargetChanged(candidate(originalTargetDigest = "b".repeat(64)))

        assertEquals(0, writes)
    }

    @Test
    fun `non numeric source modified time on the target is refused`() = runBlocking {
        targetMetadata.file.writeText(
            JSONObject()
                .put("title", "song")
                .put("mediaUri", targetAudio.file.toURI().toString())
                .put("sourceModifiedAtMs", JSONObject().put("extra", "value"))
                .toString()
        )

        assertTargetChanged()

        assertEquals(0, writes)
    }

    @Test
    fun `metadata target with another changed field is refused without writing`() = runBlocking {
        writeTarget(
            mediaUri = targetAudio.file.toURI().toString(),
            sourceModifiedAt = OLD_RESUME_MODIFIED_AT,
            title = "edited"
        )
        val before = targetMetadata.file.readText()

        assertTargetChanged()

        assertEquals(0, writes)
        assertEquals(before, targetMetadata.file.readText())
    }

    @Test
    fun `metadata target still pointing at the source audio is refused`() = runBlocking {
        writeTarget(mediaUri = sourceAudio.file.toURI().toString(), sourceModifiedAt = OLD_RESUME_MODIFIED_AT)

        assertTargetChanged()

        assertEquals(0, writes)
    }

    @Test
    fun `unreadable metadata target is refused without writing`() = runBlocking {
        targetMetadata.file.writeText("{not json")

        assertTargetChanged()

        assertEquals(0, writes)
        assertEquals("{not json", targetMetadata.file.readText())
    }

    @Test
    fun `one bad metadata target stops every repair before any write`() = runBlocking {
        writeTarget(mediaUri = targetAudio.file.toURI().toString(), sourceModifiedAt = OLD_RESUME_MODIFIED_AT)
        val otherSource = entry("source", "other.flac.npmeta.json").also {
            it.file.writeText(JSONObject().put("title", "other").toString())
        }
        val otherTarget = entry("target", "other.flac.npmeta.json").also {
            it.file.writeText(JSONObject().put("title", "changed").toString())
        }

        try {
            finalizer().repairChangedMetadataTargets(
                context = mock(Context::class.java),
                targetRoot = ManagedDownloadRootHandle.FileRoot(directory),
                assetCopies = listOf(assetCopy()),
                candidates = listOf(
                    candidate(),
                    ManagedMetadataRepairCandidate(
                        copied = CopiedMigrationEntry(
                            original = ManagedMigrationEntry(null, otherSource.entry),
                            copiedEntry = otherTarget.entry,
                            createdNew = false
                        ),
                        originalTargetDigest = "c".repeat(64)
                    )
                )
            )
            fail("expected targetChanged")
        } catch (error: ManagedDownloadMigrationException) {
            assertFalse(error.retryWithinEntry)
        }

        assertEquals(0, writes)
    }

    private suspend fun assertTargetChanged(candidate: ManagedMetadataRepairCandidate = candidate()) {
        try {
            finalizer().repairChangedMetadataTargets(
                context = mock(Context::class.java),
                targetRoot = ManagedDownloadRootHandle.FileRoot(directory),
                assetCopies = listOf(assetCopy()),
                candidates = listOf(candidate)
            )
            fail("expected targetChanged")
        } catch (error: ManagedDownloadMigrationException) {
            assertTrue(error.retryable)
            assertFalse(error.retryWithinEntry)
        }
    }

    private fun writeTarget(mediaUri: String, sourceModifiedAt: Long, title: String = "song") {
        targetMetadata.file.writeText(
            JSONObject()
                .put("title", title)
                .put("mediaUri", mediaUri)
                .put("sourceModifiedAtMs", sourceModifiedAt)
                .toString()
        )
    }

    private fun assetCopy() = CopiedMigrationEntry(
        original = ManagedMigrationEntry(null, sourceAudio.entry),
        copiedEntry = targetAudio.entry,
        createdNew = false
    )

    private fun metadataCopy() = CopiedMigrationEntry(
        original = ManagedMigrationEntry(
            subdirectory = null,
            entry = sourceMetadata.entry,
            metadata = DownloadedAudioMetadata(sourceModifiedAtMs = SOURCE_MODIFIED_AT)
        ),
        copiedEntry = targetMetadata.entry,
        createdNew = false,
        verifiedTargetDigest = "a".repeat(64)
    )

    private fun candidate(
        originalTargetDigest: String = originalDigest()
    ) = ManagedMetadataRepairCandidate(
        copied = metadataCopy(),
        originalTargetDigest = originalTargetDigest
    )

    /** 首次迁移写成的目标：同一套引用表和时间补全算出的内容 */
    private fun originalDigest(): String {
        val rendered = finalizer().finalMetadataRenderer(listOf(assetCopy()))(
            metadataCopy().original,
            sourceMetadata.file.readText()
        )
        return sha256MigrationContent(ByteArrayInputStream(rendered.toByteArray(Charsets.UTF_8)))
    }

    private fun finalizer() = ManagedDownloadMigrationFinalizer(
        tag = "ManagedDownloadMigrationFinalizerRepairTest",
        rewriteParallelism = { 1 },
        deleteParallelism = { 1 },
        readText = { _, reference -> File(reference).readText() },
        entryReader = InputStreamManagedMigrationEntryReader { _, entry ->
            File(entry.reference).inputStream()
        },
        writeRootText = { _, _, _, _ -> error("repair must pass the known-entry writer") },
        writeRootTextWithKnownEntry = { _, _, name, content, known ->
            knownEntryPassed = known
            knownEntryCaptured = true
            writes++
            val file = File(File(directory, "target"), name)
            file.writeText(content)
            entry("target", name).entry
        },
        restoreLastModified = { _, _, timestamp -> restoredTimestamp = timestamp },
        deleteReference = { _, _, _ -> StorageMutationResult.Missing },
        rewriteMetadataReferences = ManagedDownloadStorage::rewriteManagedMetadataReferences
    )

    private fun entry(child: String, name: String): TestEntry {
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

    private companion object {
        const val SOURCE_MODIFIED_AT = 1_797_829_436_928L
        const val OLD_RESUME_MODIFIED_AT = 1_797_830_262_284L
    }
}
