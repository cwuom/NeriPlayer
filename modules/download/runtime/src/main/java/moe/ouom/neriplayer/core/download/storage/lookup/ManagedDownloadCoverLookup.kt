package moe.ouom.neriplayer.core.download.storage.lookup

import moe.ouom.neriplayer.core.download.naming.candidateManagedDownloadBaseNames
import moe.ouom.neriplayer.core.download.cleanup.ManagedDownloadArtifactPlanner
import moe.ouom.neriplayer.core.download.storage.naming.ManagedDownloadStorageNaming
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import moe.ouom.neriplayer.core.download.DownloadLibrarySnapshot
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.metadataForAudioEntry

internal object ManagedDownloadCoverLookup {
    fun findCoverReference(
        snapshot: DownloadLibrarySnapshot,
        audio: StoredEntry
    ): String? {
        metadataForAudioEntry(snapshot, audio)?.let { metadata ->
            return resolveMetadataCoverReference(
                snapshot = snapshot,
                audioName = audio.name,
                metadata = metadata
            )
        }
        return findCoverByAudioBaseName(snapshot, audio.nameWithoutExtension)
    }

    fun resolveMetadataCoverReference(
        snapshot: DownloadLibrarySnapshot,
        audioName: String,
        metadata: DownloadedAudioMetadata
    ): String? {
        ManagedDownloadArtifactPlanner.trustedMetadataReference(metadata.coverPath, snapshot)
            ?.let { return it }
        val baseName = audioName.substringBeforeLast('.', audioName)
        val stableKey = metadata.stableKey
            ?.takeIf(String::isNotBlank)
        if (stableKey != null) {
            findIndexedEntryByNames(
                names = ManagedDownloadStorageNaming.buildStableCoverCandidateNames(baseName, stableKey),
                entriesByName = snapshot.coverEntriesByName
            )?.reference?.let { return it }
            return findCoverByAudioBaseName(
                snapshot = snapshot,
                baseName = baseName,
                allowNumberedNameFallback = false
            )
        }
        return findCoverByAudioBaseName(snapshot, baseName)
    }

    private fun findCoverByAudioBaseName(
        snapshot: DownloadLibrarySnapshot,
        baseName: String,
        allowNumberedNameFallback: Boolean = true
    ): String? {
        val candidateBaseNames = if (allowNumberedNameFallback) {
            candidateManagedDownloadBaseNames(baseName)
        } else {
            listOf(baseName)
        }
        return findIndexedEntryByNames(
            names = ManagedDownloadStorageNaming.buildSidecarCandidateNames(
                candidateBaseNames
            ),
            entriesByName = snapshot.coverEntriesByName
        )?.reference
    }

    private fun findIndexedEntryByNames(
        names: List<String>,
        entriesByName: Map<String, StoredEntry>
    ): StoredEntry? {
        return ManagedDownloadStorageLookup.findIndexedEntryByNames(names, entriesByName)
    }
}
