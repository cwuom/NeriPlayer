package moe.ouom.neriplayer.core.download

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.download.storage.ManagedDownloadStorageJsonCodec
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import moe.ouom.neriplayer.core.download.storage.operation.content.canReclaimEmptyPublicationTarget
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import moe.ouom.neriplayer.core.download.storage.operation.content.canCreateTreePromotionTargetWithoutReplacing
import moe.ouom.neriplayer.core.download.storage.operation.content.demotePublishedFileAudio
import moe.ouom.neriplayer.core.download.storage.operation.content.parseDownloadedAudioMetadataJson
import moe.ouom.neriplayer.core.download.storage.operation.content.promotePendingFileAudio
import moe.ouom.neriplayer.core.download.storage.operation.content.resolvePendingAudioPromotionFinalName
import moe.ouom.neriplayer.core.download.storage.operation.content.resolvePendingTreeAudioPromotionExpectedSize
import moe.ouom.neriplayer.core.download.storage.operation.content.resolveStagedPendingPromotionFinalName
import moe.ouom.neriplayer.core.download.storage.operation.content.rewritePendingMetadataAudioFileName

class ManagedDownloadStoragePendingAudioPromotionTest {
    @Test
    fun `empty publication target is reclaimable only with matching durable identity`() {
        val target = "content://provider/document/song.mp3"
        val formal = JSONObject().put("stableKey", "song:42")
            .put("operationId", "old-operation")
            .put("audioPublicationPending", true)
        val publication = JSONObject(formal.toString()).put("audioPublicationReceipt", JSONObject()
            .put("sourceName", "song.mp3.npdl_pending.old.pending")
            .put("sourceReference", "content://provider/document/pending")
            .put("targetName", "song.mp3")
            .put("targetReference", target)
            .put("sha256", "a".repeat(64)))

        assertTrue(canReclaimEmptyPublicationTarget(formal, publication, "song:42", "song.mp3", target))
        assertFalse(canReclaimEmptyPublicationTarget(formal, publication, "song:other", "song.mp3", target))
        assertFalse(canReclaimEmptyPublicationTarget(formal, publication, "song:42", "song.mp3", "$target-changed"))
        assertFalse(canReclaimEmptyPublicationTarget(
            formal, JSONObject(publication.toString()).put("operationId", "another-operation"),
            "song:42", "song.mp3", target
        ))
        assertFalse(canReclaimEmptyPublicationTarget(
            JSONObject(formal.toString()).apply { remove("operationId") },
            JSONObject(publication.toString()).apply { remove("operationId") },
            "song:42", "song.mp3", target
        ))
        assertFalse(canReclaimEmptyPublicationTarget(formal.put("audioPublicationPending", false), publication, "song:42", "song.mp3", target))
        assertFalse(canReclaimEmptyPublicationTarget(JSONObject(formal.toString()).put("audioPublicationPending", true),
            JSONObject(formal.toString()), "song:42", "song.mp3", target))
    }

    @Test
    fun `tree promotion uses the counted tagged pending size instead of stale provider data`() {
        assertEquals(
            5_060_359L,
            resolvePendingTreeAudioPromotionExpectedSize(
                reportedSizeBytes = 4_955_786L,
                countedSizeBytes = 5_060_359L
            )
        )
    }

    @Test
    fun `tree promotion counts pending audio when the provider omits its size`() {
        assertEquals(
            5_060_359L,
            resolvePendingTreeAudioPromotionExpectedSize(
                reportedSizeBytes = null,
                countedSizeBytes = 5_060_359L
            )
        )
        assertNull(
            resolvePendingTreeAudioPromotionExpectedSize(
                reportedSizeBytes = 0L,
                countedSizeBytes = 0L
            )
        )
    }

    @Test
    fun `tree promotion only creates a final target after a complete vacant directory check`() {
        val targetName = "song.mp3"

        assertFalse(
            canCreateTreePromotionTargetWithoutReplacing(
                enumerationComplete = false,
                existingNames = emptyList(),
                targetName = targetName
            )
        )
        assertFalse(
            canCreateTreePromotionTargetWithoutReplacing(
                enumerationComplete = true,
                existingNames = listOf(targetName),
                targetName = targetName
            )
        )
        assertFalse(
            canCreateTreePromotionTargetWithoutReplacing(
                enumerationComplete = true,
                existingNames = listOf(".$targetName.backup"),
                targetName = targetName
            )
        )
        assertFalse(
            canCreateTreePromotionTargetWithoutReplacing(
                enumerationComplete = true,
                existingNames = listOf(
                    ".${targetName}.123e4567-e89b-12d3-a456-426614174000.backup"
                ),
                targetName = targetName
            )
        )
        assertTrue(
            canCreateTreePromotionTargetWithoutReplacing(
                enumerationComplete = true,
                existingNames = listOf("$targetName.npdl_pending.123.pending"),
                targetName = targetName
            )
        )
    }

    @Test
    fun `tree promotion allocates a unique audio name for audio metadata and pending conflicts`() {
        assertEquals(
            "song (1).mp3",
            resolvePendingAudioPromotionFinalName(
                enumerationComplete = true,
                existingNames = listOf("song.mp3.npmeta.json"),
                requestedName = "song.mp3"
            )
        )

        val resolved = resolvePendingAudioPromotionFinalName(
            enumerationComplete = true,
            existingNames = listOf(
                "song.mp3",
                "song (1).mp3.npmeta.json",
                "song (2).mp3.npmeta.pending.json",
                "song (3).mp3.npdl_pending.recovery.pending"
            ),
            requestedName = "song.mp3"
        )

        assertEquals("song (4).mp3", resolved)
    }

    @Test
    fun `tree promotion name allocation handles canonical names and blocks active backups`() {
        assertEquals(
            "Caf\u00e9 (1).mp3",
            resolvePendingAudioPromotionFinalName(
                enumerationComplete = true,
                existingNames = listOf("Cafe\u0301.mp3"),
                requestedName = "Caf\u00e9.mp3"
            )
        )
        assertNull(
            resolvePendingAudioPromotionFinalName(
                enumerationComplete = true,
                existingNames = listOf(".song.mp3.backup"),
                requestedName = "song.mp3"
            )
        )
        assertNull(
            resolvePendingAudioPromotionFinalName(
                enumerationComplete = true,
                existingNames = listOf(".Cafe\u0301.mp3.backup"),
                requestedName = "Caf\u00e9.mp3"
            )
        )
    }

    @Test
    fun `tree promotion keeps requested name only when the complete directory has no conflict`() {
        assertEquals(
            "song.mp3",
            resolvePendingAudioPromotionFinalName(
                enumerationComplete = true,
                existingNames = emptyList(),
                requestedName = "song.mp3"
            )
        )
        assertNull(
            resolvePendingAudioPromotionFinalName(
                enumerationComplete = false,
                existingNames = emptyList(),
                requestedName = "song.mp3"
            )
        )
        assertNull(
            resolvePendingAudioPromotionFinalName(
                enumerationComplete = true,
                existingNames = emptyList(),
                requestedName = "../song.mp3"
            )
        )
    }

    @Test
    fun `staged metadata reuses its final audio name for the same pending artifact`() {
        val stagedMetadata = DownloadedAudioMetadata(
            stableKey = "42|netease|album",
            operationId = "operation-42",
            audioFileName = "song (1).mp3"
        )

        assertEquals(
            "song (1).mp3",
            resolveStagedPendingPromotionFinalName(
                requestedName = "song.mp3",
                stagedMetadata = stagedMetadata,
                expectedStableKey = "42|netease|album",
                expectedOperationId = "operation-42"
            )
        )
    }

    @Test
    fun `staged metadata cannot redirect a pending promotion to another artifact`() {
        val stagedMetadata = DownloadedAudioMetadata(
            stableKey = "42|netease|album",
            operationId = "operation-42",
            audioFileName = "song (1).mp3"
        )

        assertNull(
            resolveStagedPendingPromotionFinalName(
                requestedName = "song.mp3",
                stagedMetadata = stagedMetadata,
                expectedStableKey = "different-stable-key",
                expectedOperationId = "operation-42"
            )
        )
        assertNull(
            resolveStagedPendingPromotionFinalName(
                requestedName = "song.mp3",
                stagedMetadata = stagedMetadata,
                expectedStableKey = "42|netease|album",
                expectedOperationId = "another-operation"
            )
        )
        assertNull(
            resolveStagedPendingPromotionFinalName(
                requestedName = "song.mp3",
                stagedMetadata = stagedMetadata.copy(audioFileName = "another.mp3"),
                expectedStableKey = "42|netease|album",
                expectedOperationId = "operation-42"
            )
        )
        assertNull(
            resolveStagedPendingPromotionFinalName(
                requestedName = "song.mp3",
                stagedMetadata = stagedMetadata.copy(audioFileName = " song (1).mp3 "),
                expectedStableKey = "42|netease|album",
                expectedOperationId = "operation-42"
            )
        )
    }

    @Test
    fun `renamed pending metadata follows the resolved audio file name without losing identity`() {
        val metadata = DownloadedAudioMetadata(
            stableKey = "42|netease|album",
            operationId = "operation-42",
            name = "Song",
            artist = "Artist",
            audioFileName = "song.mp3",
            downloadFinalized = false
        )
        val rawMetadata = ManagedDownloadStorageJsonCodec
            .downloadedAudioMetadataToJson(metadata)
            .apply {
                put("futureField", "preserve")
                put("futureObject", JSONObject().put("revision", 7))
            }
            .toString()
        val parsedBeforeRename = requireNotNull(
            parseDownloadedAudioMetadataJson(rawMetadata)
        )

        val rewritten = requireNotNull(
            rewritePendingMetadataAudioFileName(
                rawMetadata = rawMetadata,
                finalAudioName = "song (1).mp3"
            )
        )
        val parsed = parseDownloadedAudioMetadataJson(rewritten)
        val rewrittenJson = JSONObject(rewritten)

        assertEquals(parsedBeforeRename.copy(audioFileName = "song (1).mp3"), parsed)
        assertEquals("preserve", rewrittenJson.getString("futureField"))
        assertEquals(
            7,
            rewrittenJson.getJSONObject("futureObject").getInt("revision")
        )
    }

    @Test
    fun `invalid pending metadata cannot be rewritten for a renamed audio target`() {
        assertNull(
            rewritePendingMetadataAudioFileName(
                rawMetadata = "{not-json",
                finalAudioName = "song (1).mp3"
            )
        )
    }

    @Test
    fun `concurrent FileRoot pending promotions preserve the first committed target`() = runBlocking {
        val root = Files.createTempDirectory("neriplayer-pending-promote").toFile()
        try {
            val finalName = "song.mp3"
            val firstPending = File(root, "$finalName.npdl_pending.first.pending")
                .apply { writeText("first") }
            val secondPending = File(root, "$finalName.npdl_pending.second.pending")
                .apply { writeText("second-payload") }
            val gate = CompletableDeferred<Unit>()
            val firstReady = CompletableDeferred<Unit>()
            val secondReady = CompletableDeferred<Unit>()

            val results = listOf(
                async(Dispatchers.Default) {
                    firstReady.complete(Unit)
                    gate.await()
                    runCatching {
                        promotePendingFileAudio(
                            root = root,
                            pendingName = firstPending.name,
                            finalName = finalName
                        )
                    }
                },
                async(Dispatchers.Default) {
                    secondReady.complete(Unit)
                    gate.await()
                    runCatching {
                        promotePendingFileAudio(
                            root = root,
                            pendingName = secondPending.name,
                            finalName = finalName
                        )
                    }
                }
            ).also {
                firstReady.await()
                secondReady.await()
                gate.complete(Unit)
            }.awaitAll()

            val failures = results.mapNotNull { result -> result.exceptionOrNull() }
            assertEquals(1, failures.count { it is java.io.IOException })
            assertEquals(1, results.count { it.isSuccess })
            assertTrue(File(root, finalName).isFile)
            assertTrue(
                File(root, finalName).readText() in setOf("first", "second-payload")
            )
            assertEquals(1, listOf(firstPending, secondPending).count(File::isFile))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `demoting a published file moves it to pending without replacing an existing pending target`() = runBlocking {
        val root = Files.createTempDirectory("neriplayer-published-demote").toFile()
        try {
            val published = File(root, "song.mp3").apply { writeText("published") }
            val pendingName = "song.mp3.npdl_pending.recovery.pending"

            val demoted = demotePublishedFileAudio(
                root = root,
                publishedName = published.name,
                pendingName = pendingName
            )

            assertFalse(published.exists())
            assertEquals("published", requireNotNull(demoted).readText())

            val replacement = File(root, "song.mp3").apply { writeText("new-published") }
            val existingPending = File(root, pendingName).apply { writeText("protected-pending") }

            val rejected = demotePublishedFileAudio(
                root = root,
                publishedName = replacement.name,
                pendingName = existingPending.name
            )

            assertNull(rejected)
            assertEquals("new-published", replacement.readText())
            assertEquals("protected-pending", existingPending.readText())
        } finally {
            root.deleteRecursively()
        }
    }

}
