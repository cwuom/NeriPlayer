package moe.ouom.neriplayer.core.download.storage.facade

import android.content.Context
import java.io.File
import kotlinx.coroutines.sync.Mutex
import moe.ouom.neriplayer.core.download.CancelledPendingDownloadOperation
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.manager.commit.temporaryWriteEntries
import moe.ouom.neriplayer.core.download.storage.backend.FileStorageBackend
import moe.ouom.neriplayer.core.download.storage.delete.ManagedDownloadReferenceDeleteExecutor
import moe.ouom.neriplayer.core.download.storage.entry.ManagedDownloadStoredEntryMapper
import moe.ouom.neriplayer.core.download.storage.metadata.ManagedDownloadMetadataCodec
import moe.ouom.neriplayer.core.download.storage.operation.content.ManagedDownloadStorageDeletion
import moe.ouom.neriplayer.core.download.storage.operation.content.ManagedDownloadStorageMetadata
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSnapshotPublication
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageTemporaryRoot
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageTerminalCleanup
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeDirectories
import org.mockito.Mockito.mock

internal class CancelledDownloadCleanupTestSupport(private val context: Context, private val rootDir: File) {
    private val storage = ManagedDownloadStorage

    fun operations() = listOf(
        CancelledPendingDownloadOperation("key", "op"),
        CancelledPendingDownloadOperation(" key ", " op "),
        CancelledPendingDownloadOperation("key", "other"),
        CancelledPendingDownloadOperation(" ", "op"),
        CancelledPendingDownloadOperation("key", " ")
    )

    fun writePendingPair(directory: File = File(rootDir, ".tmp")): Pair<File, File> {
        directory.mkdirs()
        val audio = File(directory, "Song.mp3.npdl_pending.op.pending").apply { writeText("audio") }
        val metadata = File(directory, "Song.mp3.npmeta.pending.json")
        metadata.writeText(
            """{"stableKey":"key","operationId":"op","audioFileName":"Song.mp3","artifactState":"DOWNLOADING"}"""
        )
        return audio to metadata
    }

    fun pendingMetadataBesideUnrelatedSong(): StoredEntry {
        File(rootDir, "Other.mp3.npmeta.json").writeText("""{"stableKey":"other"}""")
        return ManagedDownloadStoredEntryMapper.fromFile(writePendingPair().second)
    }

    fun journalNames(): Set<String> {
        return temporaryWriteEntries(context).filter { it.root.identity == rootDir.absolutePath }
            .flatMapTo(mutableSetOf()) { it.targetNames }
    }

    fun cancelledCleanup(
        directories: ManagedDownloadTreeDirectories = storage.treeDirectoriesForTest(),
        metadata: ManagedDownloadStorageMetadata = storage.metadataForTest(),
        allowDelete: (File) -> Boolean = { true }
    ): ManagedDownloadStorageCancelledCleanup {
        val registry = storage.treeChildRegistryForTest()
        val access = storage.directoryAccessForTest()
        val publication = mock(ManagedDownloadStorageSnapshotPublication::class.java)
        val executor = ManagedDownloadReferenceDeleteExecutor(
            tag = "CancelledCleanup",
            isReferenceAllowed = { path, _, _, _ -> allowDelete(File(path)) }
        )
        return ManagedDownloadStorageCancelledCleanup(
            directories,
            ManagedDownloadStorageDeletion(Mutex(), executor, registry, directories, access, publication),
            access,
            metadata,
            ManagedDownloadStorageTemporaryRoot(registry, directories),
            ManagedDownloadStorageTerminalCleanup(
                directories, publication, ::FileStorageBackend, { error("unexpected tree") }, ManagedDownloadMetadataCodec
            )
        )
    }
}
