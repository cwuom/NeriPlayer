package moe.ouom.neriplayer.core.download.storage.migration

import moe.ouom.neriplayer.core.download.MigrationCleanupStep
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
    private var createOnlyCalls = 0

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
    fun `a metadata target missing under its name is created only while the name is free`() = runBlocking {
        assertFalse(targetMetadata.file.exists())

        val repaired = finalizer().repairChangedMetadataTargets(
            context = mock(Context::class.java),
            targetRoot = ManagedDownloadRootHandle.FileRoot(directory),
            assetCopies = listOf(assetCopy()),
            candidates = listOf(candidate().copy(targetMissing = true))
        )

        assertEquals(1, writes)
        assertEquals(1, createOnlyCalls)
        // 没有走替换写入
        assertFalse(knownEntryCaptured)
        assertEquals(originalDigest(), repaired.single().verifiedTargetDigest)
        assertEquals(
            originalDigest(),
            sha256MigrationContent(ByteArrayInputStream(targetMetadata.file.readBytes()))
        )
    }

    @Test
    fun `a missing target is not created when the old backups of its name cannot be protected`() = runBlocking {
        try {
            finalizer(protectBackups = false).repairChangedMetadataTargets(
                context = mock(Context::class.java),
                targetRoot = ManagedDownloadRootHandle.FileRoot(directory),
                assetCopies = listOf(assetCopy()),
                candidates = listOf(candidate().copy(targetMissing = true))
            )
            fail("expected a transient failure")
        } catch (error: ManagedDownloadMigrationException) {
            assertTrue(error.retryable)
        }
        assertEquals(0, createOnlyCalls)
        assertFalse(targetMetadata.file.exists())
    }

    @Test
    fun `a target edited between the check and the write is not overwritten`() = runBlocking {
        writeTarget(mediaUri = targetAudio.file.toURI().toString(), sourceModifiedAt = OLD_RESUME_MODIFIED_AT)
        var targetReads = 0
        val racing = finalizer(readHook = { reference ->
            // 第一次读是预检，第二次是写入前的复查：在两次之间用户改了标题
            if (reference == targetMetadata.entry.reference && ++targetReads == 2) {
                writeTarget(
                    mediaUri = targetAudio.file.toURI().toString(),
                    sourceModifiedAt = OLD_RESUME_MODIFIED_AT,
                    title = "edited"
                )
            }
        })
        try {
            racing.repairChangedMetadataTargets(
                context = mock(Context::class.java),
                targetRoot = ManagedDownloadRootHandle.FileRoot(directory),
                assetCopies = listOf(assetCopy()),
                candidates = listOf(candidate())
            )
            fail("expected targetChanged")
        } catch (error: ManagedDownloadMigrationException) {
            assertFalse(error.retryWithinEntry)
        }
        assertEquals(2, targetReads)
        assertEquals(0, writes)
        assertEquals("edited", JSONObject(targetMetadata.file.readText()).getString("title"))
    }

    @Test
    fun `a file that appeared under the missing target name is never overwritten`() = runBlocking {
        targetMetadata.file.writeText("someone else's file")
        try {
            finalizer().repairChangedMetadataTargets(
                context = mock(Context::class.java),
                targetRoot = ManagedDownloadRootHandle.FileRoot(directory),
                assetCopies = listOf(assetCopy()),
                candidates = listOf(candidate().copy(targetMissing = true))
            )
            fail("expected a transient failure")
        } catch (error: ManagedDownloadMigrationException) {
            assertTrue(error.retryable)
        }
        assertEquals("someone else's file", targetMetadata.file.readText())
        assertFalse(knownEntryCaptured)
    }

    @Test
    fun `a missing metadata target whose rendering differs from the first verified one is refused`() = runBlocking {
        assertTargetChanged(candidate(originalTargetDigest = "b".repeat(64)).copy(targetMissing = true))
        assertFalse(targetMetadata.file.exists())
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

    @Test
    fun `many metadata targets are repaired in parallel and each restores its first verified bytes`() = runBlocking {
        val songs = (0 until 20).map { index ->
            val name = "song$index.flac"
            val audioSource = entry("source", name).also { it.file.writeText("audio$index") }
            val audioTarget = entry("target", name).also { it.file.writeText("audio$index") }
            val metaSource = entry("source", "$name.npmeta.json").also {
                it.file.writeText(
                    JSONObject()
                        .put("title", "song $index")
                        .put("mediaUri", audioSource.file.toURI().toString())
                        .put("sourceModifiedAtMs", SOURCE_MODIFIED_AT + index)
                        .toString()
                )
            }
            val metaTarget = entry("target", "$name.npmeta.json").also {
                it.file.writeText(
                    JSONObject()
                        .put("title", "song $index")
                        .put("mediaUri", audioTarget.file.toURI().toString())
                        .put("sourceModifiedAtMs", OLD_RESUME_MODIFIED_AT + index)
                        .toString()
                )
            }
            Triple(audioSource to audioTarget, metaSource to metaTarget, index)
        }
        val assets = songs.map { (audio, _, _) ->
            CopiedMigrationEntry(
                original = ManagedMigrationEntry(null, audio.first.entry),
                copiedEntry = audio.second.entry,
                createdNew = false
            )
        }
        val repairer = finalizer(parallelism = 4)
        val render = repairer.finalMetadataRenderer(assets)
        val candidates = songs.map { (_, meta, index) ->
            val original = ManagedMigrationEntry(
                subdirectory = null,
                entry = meta.first.entry,
                metadata = DownloadedAudioMetadata(sourceModifiedAtMs = SOURCE_MODIFIED_AT + index)
            )
            val rendered = render(original, meta.first.file.readText())
            ManagedMetadataRepairCandidate(
                copied = CopiedMigrationEntry(
                    original = original,
                    copiedEntry = meta.second.entry,
                    createdNew = false
                ),
                originalTargetDigest = sha256MigrationContent(
                    ByteArrayInputStream(rendered.toByteArray(Charsets.UTF_8))
                )
            )
        }
        val progressEvents = mutableListOf<Int>()
        val progress = moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationProgressReporter(
            totalFiles = 40,
            totalBytes = 0L,
            metadataFilesTotal = candidates.size,
            onProgress = {
                if (it.cleanupStep == MigrationCleanupStep.REPAIRING_METADATA) {
                    synchronized(progressEvents) { progressEvents += it.cleanupFilesProcessed }
                }
            }
        )
        progress.startCleanupStep(MigrationCleanupStep.REPAIRING_METADATA, totalEntries = candidates.size)

        val repaired = repairer.repairChangedMetadataTargets(
            context = mock(Context::class.java),
            targetRoot = ManagedDownloadRootHandle.FileRoot(directory),
            assetCopies = assets,
            candidates = candidates,
            onTargetRepaired = progress::advanceCleanupStep
        )

        assertEquals(20, writes)
        assertEquals(candidates.map { it.copied.original.entry.name }, repaired.map { it.original.entry.name })
        songs.zip(repaired).forEach { (song, copied) ->
            val (audio, meta, index) = song
            val written = meta.second.file.readText()
            assertEquals(SOURCE_MODIFIED_AT + index, JSONObject(written).getLong("sourceModifiedAtMs"))
            assertEquals(audio.second.file.toURI().toString(), JSONObject(written).getString("mediaUri"))
            assertEquals(
                sha256MigrationContent(ByteArrayInputStream(written.toByteArray(Charsets.UTF_8))),
                copied.verifiedTargetDigest
            )
        }
        assertEquals(20, synchronized(progressEvents) { progressEvents.maxOrNull() })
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

    private fun finalizer(
        parallelism: Int = 1,
        protectBackups: Boolean = true,
        readHook: (String) -> Unit = {}
    ) = ManagedDownloadMigrationFinalizer(
        tag = "ManagedDownloadMigrationFinalizerRepairTest",
        rewriteParallelism = { parallelism },
        deleteParallelism = { 1 },
        readText = { _, reference ->
            readHook(reference)
            File(reference).readText()
        },
        entryReader = InputStreamManagedMigrationEntryReader { _, entry ->
            File(entry.reference).inputStream()
        },
        writeRootText = { _, _, _, _ -> error("repair must pass the known-entry writer") },
        writeRootTextWithKnownEntry = { _, _, name, content, known ->
            knownEntryPassed = known
            knownEntryCaptured = true
            synchronized(this) { writes++ }
            val file = File(File(directory, "target"), name)
            file.writeText(content)
            entry("target", name).entry
        },
        replaceRootTextIfUnchanged = { _, _, name, content, known, guard ->
            knownEntryPassed = known
            knownEntryCaptured = true
            val file = File(File(directory, "target"), name)
            if (!file.inputStream().use(guard)) throw java.io.IOException("target changed: $name")
            synchronized(this) { writes++ }
            file.writeText(content)
            entry("target", name).entry
        },
        createRootTextIfAbsent = { _, _, name, content ->
            createOnlyCalls++
            val file = File(File(directory, "target"), name)
            if (file.exists()) throw java.io.IOException("name taken: $name")
            synchronized(this) { writes++ }
            file.writeText(content)
            entry("target", name).entry
        },
        protectBackupsBeforeCreate = { _, _, _ -> protectBackups },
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
