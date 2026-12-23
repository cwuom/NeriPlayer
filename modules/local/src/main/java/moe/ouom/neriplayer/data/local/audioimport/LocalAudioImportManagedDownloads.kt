package moe.ouom.neriplayer.data.local.audioimport

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.net.toUri
import java.io.File
import java.util.Locale
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFallback
import moe.ouom.neriplayer.core.download.policy.publication.isFinalizedDownloadedAudioEntry
import moe.ouom.neriplayer.core.download.storage.recovery.ManagedDownloadPendingAudioWriteNames
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeNaming
import moe.ouom.neriplayer.data.local.media.LocalKnownSidecarReferences
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.media.NearbyLyricReferences
import moe.ouom.neriplayer.data.local.media.isMediaStoreSidecarReference
import moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadLibraryEntry
import moe.ouom.neriplayer.data.model.download.DownloadLibrarySnapshot
import moe.ouom.neriplayer.data.model.local.LocalAudioScanPhase

internal const val LEGACY_DOWNLOAD_ROOT = "/storage/emulated/0/neriplayer-download"

internal fun buildKnownManagedSidecarReferences(
    context: Context,
    songs: List<SongItem>
): Map<String, LocalKnownSidecarReferences> {
    val snapshot = runCatching {
        LocalMediaHostAccess.downloads.cachedDownloadLibrarySnapshot(context)
    }.getOrNull() ?: return emptyMap()
    val metadataByName = snapshot.metadataEntriesByAudioName.entries.associateBy(
        keySelector = { it.key.lowercase(Locale.ROOT) },
        valueTransform = { it.value }
    )
    val metadataValuesByName = snapshot.metadataByAudioName.entries.associateBy(
        keySelector = { it.key.lowercase(Locale.ROOT) },
        valueTransform = { it.value }
    )
    return songs.mapNotNull { song ->
        val localPath = song.localFilePath
            ?.takeIf { path ->
                path == LEGACY_DOWNLOAD_ROOT ||
                    path.startsWith(LEGACY_DOWNLOAD_ROOT + File.separator)
            }
            ?: return@mapNotNull null
        val displayName = song.localFileName
            ?.takeIf(String::isNotBlank)
            ?: File(localPath).name
        val normalizedName = displayName.lowercase(Locale.ROOT)
        val metadataReference = metadataByName[normalizedName]
            ?.reference
            ?.takeIf(String::isNotBlank)
            ?.takeUnless(::isMediaStoreSidecarReference)
        val coverReference = metadataValuesByName[normalizedName]
            ?.coverPath
            ?.takeIf(snapshot.knownReferences::contains)
        if (metadataReference == null && coverReference == null) {
            return@mapNotNull null
        }
        val source = song.mediaUri?.takeIf(String::isNotBlank)
            ?: return@mapNotNull null
        source to LocalKnownSidecarReferences(
            lyrics = NearbyLyricReferences(
            original = null,
            translated = null,
            romanized = null
            ),
            metadata = metadataReference,
            cover = coverReference
        )
    }.toMap()
}

internal fun configuredManagedDownloadTreeDocumentId(): String? {
    val configuredUri = LocalMediaHostAccess.downloads.configuredDirectoryUri() ?: return null
    if (configuredUri.isBlank()) return null
    return runCatching {
        DocumentsContract.getTreeDocumentId(configuredUri.toUri())
    }.getOrNull()
}

internal suspend fun loadManagedDownloadSnapshotForScan(
    context: Context,
    progress: LocalAudioScanProgressEmitter? = null,
    forceRefresh: Boolean = false
): DownloadLibrarySnapshot? {
    val cachedSnapshot = if (forceRefresh) null else runCatching {
        readDownloadIndexStage(progress) {
            LocalMediaHostAccess.downloads.cachedDownloadLibrarySnapshot(context)
        }
    }.logFallback(LOCAL_AUDIO_IMPORT_TAG) { "cached download index unavailable for local scan, rebuilding" }.getOrNull()
    if (cachedSnapshot?.isCompleteForScan() == true) {
        return cachedSnapshot
    }
    return runCatching {
        readDownloadIndexStage(progress) {
            LocalMediaHostAccess.downloads.buildDownloadLibrarySnapshot(
                context = context,
                forceRefresh = true
            )
        }
    }.getOrRethrowCancellation { error ->
        NPLogger.w(LOCAL_AUDIO_IMPORT_TAG, "managed download snapshot unavailable for local scan", error)
    }
}

private fun DownloadLibrarySnapshot.isCompleteForScan(): Boolean {
    return rootEntriesComplete && sidecarEntriesComplete
}

private suspend fun <T> readDownloadIndexStage(
    progress: LocalAudioScanProgressEmitter?,
    block: suspend () -> T
): T {
    if (progress == null) return block()
    return awaitScanStage(progress = progress, phase = LocalAudioScanPhase.READING_DOWNLOAD_INDEX, block = block)
}

internal fun isManagedExternalAudioCandidate(
    context: Context,
    uri: Uri,
    sourceFile: File?
): Boolean {
    val probe = managedExternalAudioProbe(uri, sourceFile)
    return runCatching {
        LocalMediaHostAccess.downloads.isLikelyManagedDownloadSong(context, probe)
    }.getOrRethrowCancellation { error ->
        NPLogger.d(LOCAL_AUDIO_IMPORT_TAG, "managed external audio check unavailable for $uri: ${error.message}")
    } == true
}

private fun managedExternalAudioProbe(uri: Uri, sourceFile: File?): SongItem {
    return SongItem(
        id = 0L,
        name = sourceFile?.name ?: uri.lastPathSegment ?: uri.toString(),
        artist = "",
        album = LocalSongSupport.LOCAL_ALBUM_IDENTITY,
        albumId = 0L,
        durationMs = 0L,
        coverUrl = null,
        mediaUri = uri.toString(),
        localFileName = sourceFile?.name,
        localFilePath = sourceFile?.absolutePath,
        channelId = "local"
    )
}

internal class ManagedMediaStoreSidecarIndex(
    private val snapshot: DownloadLibrarySnapshot?,
    private val treeDocumentId: String?
) {
    internal val publicationGate = ManagedDownloadCandidatePublicationGate(
        snapshot = snapshot,
        treeDocumentId = treeDocumentId
    )
    internal val audioByName = snapshot
        ?.audioEntries
        ?.associateBy { entry -> entry.name.lowercase(Locale.ROOT) }
        .orEmpty()

    fun shouldPublish(
        relativePath: String?,
        displayName: String,
        candidateReferences: Collection<String> = emptyList()
    ): Boolean {
        return publicationGate.evaluateRelativePath(
            relativePath = relativePath,
            displayName = displayName,
            candidateReferences = candidateReferences
        ).shouldPublish
    }

    fun resolve(
        relativePath: String?,
        displayName: String
    ): LocalKnownSidecarReferences? {
        val currentSnapshot = snapshot ?: return null
        if (!shouldPublish(relativePath = relativePath, displayName = displayName)) {
            return null
        }
        if (!LocalMediaHostAccess.downloads.isManagedDownloadRelativePath(relativePath, treeDocumentId)) {
            return null
        }
        val audio = audioByName[displayName.lowercase(Locale.ROOT)] ?: return null
        val metadataReference = currentSnapshot.metadataEntriesByAudioName[audio.name]
            ?.reference
            ?.takeIf(String::isNotBlank)
            ?.takeUnless(::isMediaStoreSidecarReference)
        val coverReference = currentSnapshot.metadataByAudioName[audio.name]
            ?.coverPath
            ?.takeIf(currentSnapshot.knownReferences::contains)
        if (metadataReference == null && coverReference == null) return null
        return LocalKnownSidecarReferences(
            lyrics = NearbyLyricReferences(
                original = null,
                translated = null,
                romanized = null
            ),
            metadata = metadataReference,
            cover = coverReference
        )
    }
}

enum class ManagedDownloadCandidatePublication {
    NON_MANAGED,
    FINALIZED,
    WITHHELD;

    val shouldPublish: Boolean
        get() = this != WITHHELD
}

class ManagedDownloadCandidatePublicationGate(
    private val snapshot: DownloadLibrarySnapshot?,
    private val treeDocumentId: String?
) {
    internal val audioByName = indexAudioByName(snapshot?.audioEntries.orEmpty())
    internal val audioByReference = indexAudioByReference(snapshot?.audioEntries.orEmpty())
    private val pendingAudioNames = pendingAudioLookupNames(snapshot)

    private fun indexAudioByName(entries: List<DownloadLibraryEntry>): Map<String, DownloadLibraryEntry> {
        return entries.associateBy { entry -> entry.name.lowercase(Locale.ROOT) }
    }

    private fun indexAudioByReference(entries: List<DownloadLibraryEntry>): Map<String, DownloadLibraryEntry> {
        return entries.flatMap { entry ->
            listOfNotNull(entry.reference, entry.mediaUri, entry.localFilePath)
                .filter(String::isNotBlank)
                .map { reference -> reference to entry }
        }.toMap()
    }

    private fun pendingAudioLookupNames(snapshot: DownloadLibrarySnapshot?): Set<String> {
        snapshot ?: return emptySet()
        return (snapshot.pendingAudioEntries + snapshot.audioEntries.filter { it.isPendingAudioWrite })
            .mapTo(hashSetOf()) { ManagedDownloadTreeNaming.canonicalLookupName(it.logicalName) }
    }

    fun evaluateRelativePath(
        relativePath: String?,
        displayName: String,
        candidateReferences: Collection<String> = emptyList()
    ): ManagedDownloadCandidatePublication {
        return evaluate(
            isInsideManagedRoot = LocalMediaHostAccess.downloads.isManagedDownloadRelativePath(
                relativePath,
                treeDocumentId
            ),
            displayName = displayName,
            candidateReferences = candidateReferences
        )
    }

    fun evaluate(
        isInsideManagedRoot: Boolean,
        displayName: String,
        candidateReferences: Collection<String> = emptyList()
    ): ManagedDownloadCandidatePublication {
        if (ManagedDownloadPendingAudioWriteNames.isArtifactName(displayName)) {
            return ManagedDownloadCandidatePublication.WITHHELD
        }
        val entryByReference = candidateReferences.asSequence()
            .mapNotNull { reference -> audioByReference[reference] }
            .firstOrNull()
        val entry = entryByReference ?: if (isInsideManagedRoot) {
            audioByName[displayName.lowercase(Locale.ROOT)]
        } else {
            null
        }
        if (!isInsideManagedRoot && entry == null) {
            return ManagedDownloadCandidatePublication.NON_MANAGED
        }
        val currentSnapshot = snapshot ?: return ManagedDownloadCandidatePublication.WITHHELD
        if (!currentSnapshot.rootEntriesComplete) {
            return ManagedDownloadCandidatePublication.WITHHELD
        }
        val canonicalAudioName = ManagedDownloadTreeNaming.canonicalLookupName(entry?.name ?: displayName)
        val metadata = entry?.let { currentSnapshot.metadataForAudioEntry(it) }
            ?: currentSnapshot.metadataByCanonicalAudioName[canonicalAudioName]
            ?: currentSnapshot.metadataByDeclaredAudioName[canonicalAudioName]
        val hasDownloadEvidence = metadata != null ||
            canonicalAudioName in currentSnapshot.metadataEntriesByCanonicalAudioName ||
            canonicalAudioName in currentSnapshot.pendingMetadataByCanonicalAudioName ||
            canonicalAudioName in pendingAudioNames
        // 下载目录也可以放普通音频，不能把没有下载凭据当成下载尚未完成
        if (!hasDownloadEvidence && entry?.isPendingAudioWrite != true) {
            return ManagedDownloadCandidatePublication.NON_MANAGED
        }
        if (entry == null) {
            return ManagedDownloadCandidatePublication.WITHHELD
        }
        return if (isFinalizedDownloadedAudioEntry(
                rootEntriesComplete = currentSnapshot.rootEntriesComplete,
                isPendingAudioWrite = entry.isPendingAudioWrite,
                metadata = metadata
            )
        ) {
            ManagedDownloadCandidatePublication.FINALIZED
        } else {
            ManagedDownloadCandidatePublication.WITHHELD
        }
    }
}
