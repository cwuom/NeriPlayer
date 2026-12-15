package moe.ouom.neriplayer.core.download.storage.migration.plan

import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeNaming
import java.io.File
import moe.ouom.neriplayer.core.download.StoredEntry

internal object ManagedDownloadMigrationTargetResolver {
    fun resolveFileTarget(
        parent: File,
        displayName: String,
        sourceEntry: StoredEntry,
        targetNames: Set<String>,
        targetEntry: StoredEntry?,
        readExistingEntry: (File) -> StoredEntry?,
        reserveName: (String) -> String,
        onReuseMetadata: (StoredEntry) -> Unit,
        onReuseFile: (StoredEntry) -> Unit,
        preloadedMetadataCandidates: Collection<StoredEntry>? = null,
        preloadedExistingEntry: StoredEntry? = null
    ): StoredWriteResult {
        val existing = File(parent, displayName)
        val alternateMetadataEntry = if (preloadedMetadataCandidates != null) {
            findAlternateMetadataEntry(
                sourceEntry = sourceEntry,
                displayName = displayName,
                candidateEntries = preloadedMetadataCandidates
            )
        } else {
            // metadata alternates are relevant only for metadata entries. Avoid
            // touching every target file for ordinary audio and sidecar files
            val sourceAudioName = ManagedDownloadTreeNaming.metadataAudioName(sourceEntry.name)
            if (sourceAudioName == null) {
                null
            } else {
                findAlternateMetadataEntry(
                    sourceEntry = sourceEntry,
                    displayName = displayName,
                    candidateEntries = targetNames.asSequence()
                        .filter { name -> !name.equals(displayName, ignoreCase = true) }
                        .filter { name ->
                            ManagedDownloadTreeNaming.metadataAudioName(name)
                                ?.equals(sourceAudioName, ignoreCase = true) == true
                        }
                        .mapNotNull { name -> readExistingEntry(File(parent, name)) }
                        .toList()
                )
            }
        }
        if (displayName in targetNames || existing.exists() || alternateMetadataEntry != null) {
            reusedMetadataTarget(sourceEntry, targetEntry)
                ?.let { existingEntry ->
                    onReuseMetadata(existingEntry)
                    return StoredWriteResult(entry = existingEntry, createdNew = false)
                }
            alternateMetadataEntry?.let { existingEntry ->
                onReuseMetadata(existingEntry)
                return StoredWriteResult(entry = existingEntry, createdNew = false)
            }
            reusedEquivalentTarget(
                sourceEntry,
                targetEntry,
                preloadedExistingEntry ?: readExistingEntry(existing)
            )
                ?.let { existingEntry ->
                    onReuseFile(existingEntry)
                    return StoredWriteResult(entry = existingEntry, createdNew = false)
                }
            return plannedWriteResult(reserveName(displayName))
        }
        return plannedWriteResult(reserveName(displayName))
    }

    fun resolveTreeTarget(
        displayName: String,
        sourceEntry: StoredEntry,
        targetNames: Set<String>,
        targetEntry: StoredEntry?,
        existingChildEntry: StoredEntry?,
        reserveName: (String) -> String,
        onReuseMetadata: (StoredEntry) -> Unit,
        onReuseFile: (StoredEntry) -> Unit
    ): StoredWriteResult {
        val alternateMetadataEntry = findAlternateMetadataEntry(
            sourceEntry = sourceEntry,
            displayName = displayName,
            candidateEntries = listOfNotNull(existingChildEntry)
        )
        if (displayName in targetNames || existingChildEntry != null) {
            reusedMetadataTarget(sourceEntry, targetEntry)
                ?.let { existingEntry ->
                    onReuseMetadata(existingEntry)
                    return StoredWriteResult(entry = existingEntry, createdNew = false)
                }
            alternateMetadataEntry?.let { existingEntry ->
                onReuseMetadata(existingEntry)
                return StoredWriteResult(entry = existingEntry, createdNew = false)
            }
            reusedEquivalentTarget(sourceEntry, targetEntry, existingChildEntry)
                ?.let { existingEntry ->
                    onReuseFile(existingEntry)
                    return StoredWriteResult(entry = existingEntry, createdNew = false)
                }
            return plannedWriteResult(reserveName(displayName))
        }
        return plannedWriteResult(reserveName(displayName))
    }

    private fun reusedMetadataTarget(
        sourceEntry: StoredEntry,
        targetEntry: StoredEntry?
    ): StoredEntry? {
        if (!ManagedDownloadTreeNaming.isMetadataName(sourceEntry.name)) {
            return null
        }
        return targetEntry?.takeIf { target ->
            sourceEntry.reference.isNotBlank() && sourceEntry.reference == target.reference
        }
    }

    private fun reusedEquivalentTarget(
        sourceEntry: StoredEntry,
        targetEntry: StoredEntry?,
        existingEntry: StoredEntry?
    ): StoredEntry? {
        return targetEntry
            ?.takeIf { entry -> ManagedDownloadMigrationNamePlanner.isEquivalentMigrationTarget(sourceEntry, entry) }
            ?: existingEntry
                ?.takeIf { entry -> ManagedDownloadMigrationNamePlanner.isEquivalentMigrationTarget(sourceEntry, entry) }
    }

    private fun findAlternateMetadataEntry(
        sourceEntry: StoredEntry,
        displayName: String,
        candidateEntries: Collection<StoredEntry>
    ): StoredEntry? {
        val sourceAudioName = ManagedDownloadTreeNaming.metadataAudioName(sourceEntry.name)
            ?: return null
        return candidateEntries
            .asSequence()
            .filter { entry -> !entry.name.equals(displayName, ignoreCase = true) }
            .filter { entry ->
                ManagedDownloadTreeNaming.metadataAudioName(entry.name)
                    ?.equals(sourceAudioName, ignoreCase = true) == true
            }
            .minWithOrNull(
                compareBy(
                    {
                        ManagedDownloadTreeNaming.metadataNameOrdinal(it.name, sourceAudioName)
                            ?: Int.MAX_VALUE
                    },
                    StoredEntry::name
                )
            )
    }

    private fun plannedWriteResult(displayName: String): StoredWriteResult {
        return StoredWriteResult(
            entry = StoredEntry(
                name = displayName,
                reference = "",
                mediaUri = "",
                localFilePath = null,
                sizeBytes = 0L,
                lastModifiedMs = 0L,
                isDirectory = false
            ),
            createdNew = true
        )
    }
}
