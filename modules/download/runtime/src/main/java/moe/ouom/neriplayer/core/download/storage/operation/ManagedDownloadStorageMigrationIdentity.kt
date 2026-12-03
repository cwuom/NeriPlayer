package moe.ouom.neriplayer.core.download.storage.operation

import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.storage.COVER_SUBDIRECTORY
import moe.ouom.neriplayer.core.download.storage.LYRIC_SUBDIRECTORY
import moe.ouom.neriplayer.core.download.storage.commit.sameManagedMigrationStoredEntryIdentity
import moe.ouom.neriplayer.core.download.storage.facade.*
import moe.ouom.neriplayer.core.download.storage.operation.content.*
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.*
import moe.ouom.neriplayer.core.download.storage.recovery.*
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeDirectories

internal fun List<String>.migrationDocumentIdFromSafPath(): String? {
    return when {
        size >= 4 && this[0] == "tree" && this[2] == "document" -> this[3]
        size >= 2 && this[0] == "document" -> this[1]
        else -> null
    }
}

internal fun ManagedDownloadTreeDirectories.ManagedMigrationEntriesRefresh.entryFor(
    subdirectory: String?,
    expected: StoredEntry
): StoredEntry? {
    val candidates = when (subdirectory) {
        null -> rootEntries
        COVER_SUBDIRECTORY -> coverEntries
        LYRIC_SUBDIRECTORY -> lyricEntries
        else -> emptyList()
    }
    return candidates.firstOrNull { candidate ->
        sameManagedMigrationStoredEntryIdentity(expected, candidate) ||
            expected.reference == candidate.reference ||
            expected.mediaUri == candidate.mediaUri
    }
}
