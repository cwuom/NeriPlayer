package moe.ouom.neriplayer.core.download.storage.facade

import moe.ouom.neriplayer.core.download.storage.lookup.ManagedDownloadManagedAudioPolicy
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.playbackLogReference
import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.DownloadLibrarySnapshot
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.naming.candidateManagedDownloadBaseNames
import moe.ouom.neriplayer.core.download.naming.renderManagedDownloadBaseName
import moe.ouom.neriplayer.core.download.storage.DOWNLOAD_STAGING_FILE_PREFIX
import moe.ouom.neriplayer.core.download.storage.DOWNLOAD_STAGING_FILE_SUFFIX
import moe.ouom.neriplayer.core.download.storage.LEGACY_DOWNLOAD_ROOT_PATH
import moe.ouom.neriplayer.core.download.storage.LEGACY_DOWNLOAD_ROOT_RELATIVE_PATH
import moe.ouom.neriplayer.core.download.storage.LOG_HOT_AUDIO_HITS
import moe.ouom.neriplayer.core.download.storage.MANAGED_DOWNLOAD_STORAGE_TAG as TAG
import moe.ouom.neriplayer.core.download.storage.audioExtensions
import moe.ouom.neriplayer.core.download.storage.lookup.ManagedDownloadStorageLookup
import moe.ouom.neriplayer.core.download.storage.operation.*
import moe.ouom.neriplayer.core.download.storage.operation.ManagedDownloadStorageDirectoryAccess
import moe.ouom.neriplayer.core.download.storage.operation.areEquivalentDirectoryUris
import moe.ouom.neriplayer.core.download.storage.operation.content.*
import moe.ouom.neriplayer.core.download.storage.operation.content.ManagedDownloadStorageMetadata
import moe.ouom.neriplayer.core.download.storage.operation.content.inspectStorageReference
import moe.ouom.neriplayer.core.download.storage.operation.content.isPathInside
import moe.ouom.neriplayer.core.download.storage.operation.content.managedDownloadTreeUri
import moe.ouom.neriplayer.core.download.storage.operation.content.resolveStoredEntryPlaybackUri
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.*
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSettings
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSnapshotBuilder
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSnapshotPublication
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.isMigrationReferenceBoundToRoot
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.metadataForAudioEntry
import moe.ouom.neriplayer.core.download.storage.operation.rootKeyForResolvedRoot
import moe.ouom.neriplayer.core.download.storage.recovery.*
import moe.ouom.neriplayer.core.download.storage.recovery.ManagedDownloadPendingAudioWriteNames
import moe.ouom.neriplayer.core.download.storage.reference.ManagedDownloadReferenceIo
import moe.ouom.neriplayer.core.download.storage.reference.ManagedDownloadStoredReferenceLookup
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle as RootHandle
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootResolver
import moe.ouom.neriplayer.core.download.storage.snapshot.ManagedDownloadSnapshotCacheStore
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeDirectories
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeNaming
import moe.ouom.neriplayer.data.identity.remoteDownloadIdentityOrNull
import moe.ouom.neriplayer.data.identity.remoteSourceIdentityOrNull
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import moe.ouom.neriplayer.data.model.stableKey

private fun SongItem.independentExternalImportReference(defaultRoot: File): String? {
    val references = listOfNotNull(localFilePath, mediaUri)
    // content 别名不能证明归属, 播放时只交付 Imports 副本本身
    return runCatching {
        val importsDirectory = File(defaultRoot.canonicalFile, "Imports")
        references.mapNotNull { reference ->
            if (reference.startsWith("content://", ignoreCase = true)) return@mapNotNull null
            val path = when {
                reference.startsWith("/") -> reference
                reference.startsWith("file:", ignoreCase = true) -> reference.toUri().path
                else -> null
            } ?: return@runCatching null
            val originalFile = File(path)
            val file = originalFile.canonicalFile
            if (file.parentFile != importsDirectory) return@runCatching null
            // 临时文件的别名不能借用已完成文件的名称绕过门禁
            if (listOf(originalFile.name, file.name).any { name ->
                    ManagedDownloadPendingAudioWriteNames.isArtifactName(name) ||
                        name.endsWith(".partial", ignoreCase = true) ||
                        name.endsWith(".stale", ignoreCase = true) ||
                        (name.startsWith(DOWNLOAD_STAGING_FILE_PREFIX) &&
                            name.endsWith(DOWNLOAD_STAGING_FILE_SUFFIX))
                }
            ) return@runCatching null
            file.absolutePath
        }.firstOrNull()
    }.getOrNull()
}

internal class ManagedDownloadStorageCatalogLookup(
    private val settings: ManagedDownloadStorageSettings,
    private val snapshotCacheStore: ManagedDownloadSnapshotCacheStore,
    private val treeDirectories: ManagedDownloadTreeDirectories,
    private val directoryAccess: ManagedDownloadStorageDirectoryAccess,
    private val metadata: ManagedDownloadStorageMetadata,
    private val snapshotBuilder: ManagedDownloadStorageSnapshotBuilder,
    private val snapshotPublication: ManagedDownloadStorageSnapshotPublication
) {
    internal fun buildDisplayBaseName(song: SongItem): String {
        return renderManagedDownloadBaseName(song, settings.fileNameTemplate)
    }

    internal fun peekDownloadedAudio(song: SongItem): StoredEntry? {
        return snapshotCacheStore.peekSnapshot()?.let { snapshot ->
            findAudioEntry(snapshot, song)
        }
    }

    internal fun isLikelyManagedDownloadSong(context: Context, song: SongItem): Boolean {
        return isLikelyManagedDownloadSongImpl(context, song)
    }

    internal fun isLikelyManagedDownloadSongFast(
        context: Context,
        song: SongItem
    ): Boolean {
        return isLikelyManagedDownloadSongFastImpl(context, song)
    }

    internal fun buildCandidateBaseNames(song: SongItem): List<String> {
        return candidateManagedDownloadBaseNames(song, settings.fileNameTemplate)
    }

    internal suspend fun findDownloadedAudio(
        context: Context,
        song: SongItem,
        forceRefresh: Boolean = false
    ): StoredEntry? = withContext(Dispatchers.IO) {
        findDownloadedAudioBlocking(context, song, forceRefresh)
    }

    internal suspend fun findDownloadedAudioByCandidateBaseNames(
        context: Context,
        candidateBaseNames: List<String>
    ): StoredEntry? = findDownloadedAudioByCandidateBaseNamesImpl(context, candidateBaseNames)

    internal fun findDownloadedAudio(snapshot: DownloadLibrarySnapshot, song: SongItem): StoredEntry? {
        return findAudioEntry(snapshot, song)
    }

    internal fun findDownloadedAudioIncludingMetadataLess(
        snapshot: DownloadLibrarySnapshot,
        song: SongItem
    ): StoredEntry? {
        return findDownloadedAudioIncludingMetadataLessImpl(snapshot, song)
    }

    internal fun findPendingDownloadedAudio(
        snapshot: DownloadLibrarySnapshot,
        song: SongItem
    ): StoredEntry? {
        return findPendingDownloadedAudioImpl(snapshot, song)
    }

    internal fun peekPendingDownloadedAudio(song: SongItem): StoredEntry? {
        return snapshotCacheStore.peekSnapshot()?.let { snapshot ->
            findPendingDownloadedAudio(snapshot, song)
        }
    }

    internal suspend fun queryStoredEntry(context: Context, reference: String?): StoredEntry? = queryStoredEntryImpl(context, reference)

    internal suspend fun findMetadataForAudio(context: Context, audio: StoredEntry): StoredEntry? = findMetadataForAudioImpl(context, audio)

    internal fun isLikelyManagedDownloadSongImpl(context: Context, song: SongItem): Boolean {
        if (hasManagedDownloadIdentityHint(song)) {
            return traceManagedSongClassification(song, "slow", true, "identity_hint")
        }
        val defaultRoot = ManagedDownloadRootResolver.defaultRootDirectory(context)
        val independentImportReference = song.independentExternalImportReference(defaultRoot)
        if (independentImportReference != null) {
            return traceManagedSongClassification(song, "slow", false, "import_copy", independentImportReference)
        }
        val cachedAudio = peekDownloadedAudio(song)
        if (cachedAudio != null) {
            return traceManagedSongClassification(song, "slow", true, "catalog_snapshot", cachedAudio.reference)
        }
        val configuredRoot = defaultRoot.absolutePath
        val directPaths = listOfNotNull(song.localFilePath, song.mediaUri)
            .mapNotNull { reference ->
                when {
                    reference.startsWith("/") -> reference
                    reference.startsWith("file:", ignoreCase = true) -> {
                        runCatching { reference.toUri().path }.getOrNull()
                    }
                    else -> null
                }
            }
        for (directPath in directPaths) {
            if (isPathInside(directPath, configuredRoot)) {
                return traceManagedSongClassification(song, "slow", true, "private_path", directPath)
            }
            if (isPathInside(directPath, LEGACY_DOWNLOAD_ROOT_PATH)) {
                return traceManagedSongClassification(song, "slow", true, "historical_root", directPath)
            }
        }
        val configuredTree = settings.configuredDirectoryUri
            ?.takeIf(String::isNotBlank)
            ?.let { runCatching { it.toUri() }.getOrNull() }
        val songReferences = listOfNotNull(song.mediaUri, song.localFilePath)
            .filter { it.startsWith("content://", ignoreCase = true) }
            .mapNotNull { rawReference -> runCatching { rawReference.toUri() }.getOrNull() }
        val treeDocumentId = configuredTree
            ?.let { tree -> runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull() }
        if (
            isMediaStoreSongWithinManagedRoot(
                context = context,
                songReferences = songReferences,
                treeDocumentId = treeDocumentId
            )
        ) {
            return traceManagedSongClassification(
                song,
                "slow",
                true,
                "media_store",
                songReferences.firstOrNull { it.authority.equals("media", ignoreCase = true) }?.toString()
            )
        }
        val currentTreeReference = songReferences.firstOrNull { songReference ->
            val documentId = runCatching {
                DocumentsContract.getDocumentId(songReference)
            }.getOrNull()
            documentId != null && isKnownManagedDownloadDocumentId(
                documentId = documentId,
                treeDocumentId = treeDocumentId
            )
        }
        if (currentTreeReference != null) {
            return traceManagedSongClassification(song, "slow", true, "current_tree", currentTreeReference.toString())
        }
        if (configuredTree != null && songReferences.isNotEmpty()) {
            if (!treeDocumentId.isNullOrBlank()) {
                val treeAuthority = configuredTree.authority
                val providerDocumentReference = songReferences.firstOrNull { songReference ->
                    songReference.authority == treeAuthority &&
                        isDocumentWithinManagedTree(
                            context = context,
                            songReference = songReference,
                            treeDocumentId = treeDocumentId
                        )
                }
                if (providerDocumentReference != null) {
                    return traceManagedSongClassification(
                        song,
                        "slow",
                        true,
                        "provider_document_path",
                        providerDocumentReference.toString()
                    )
                }
            }
        }
        return traceManagedSongClassification(song, "slow", false, "unmatched")
    }

    internal fun isLikelyManagedDownloadSongFastImpl(
        context: Context,
        song: SongItem
    ): Boolean {
        if (!LocalSongSupport.isLocalSong(song, null)) {
            return traceManagedSongClassification(song, "fast", false, "not_local")
        }
        if (hasManagedDownloadIdentityHint(song)) {
            return traceManagedSongClassification(song, "fast", true, "identity_hint")
        }
        val defaultRoot = runCatching {
            ManagedDownloadRootResolver.defaultRootDirectory(context)
        }.getOrNull()
        val independentImportReference = defaultRoot?.let(song::independentExternalImportReference)
        if (independentImportReference != null) {
            return traceManagedSongClassification(song, "fast", false, "import_copy", independentImportReference)
        }
        val cachedAudio = peekDownloadedAudio(song)
        if (cachedAudio != null) {
            return traceManagedSongClassification(song, "fast", true, "catalog_snapshot", cachedAudio.reference)
        }

        val configuredRoot = settings.configuredDirectoryUri
            ?.takeIf(String::isNotBlank)
            ?.let { runCatching { it.toUri() }.getOrNull() }
        val songTree = listOfNotNull(song.mediaUri, song.localFilePath)
            .firstNotNullOfOrNull { reference ->
                managedDownloadTreeUri(reference)?.let { tree -> reference to tree }
            }
        if (configuredRoot != null && songTree != null) {
            return traceManagedSongClassification(
                song,
                "fast",
                areEquivalentDirectoryUris(songTree.second.toString(), configuredRoot.toString()),
                "current_tree",
                songTree.first
            )
        }

        val directPaths = listOfNotNull(song.localFilePath, song.mediaUri)
            .mapNotNull { reference ->
                when {
                    reference.startsWith("/") -> reference
                    reference.startsWith("file:", ignoreCase = true) -> {
                        runCatching { reference.toUri().path }.getOrNull()
                    }
                    else -> null
                }
            }
        for (path in directPaths) {
            if (defaultRoot != null && isPathInside(path, defaultRoot.absolutePath)) {
                return traceManagedSongClassification(song, "fast", true, "private_path", path)
            }
            if (isPathInside(path, LEGACY_DOWNLOAD_ROOT_PATH)) {
                return traceManagedSongClassification(song, "fast", true, "historical_root", path)
            }
        }
        return traceManagedSongClassification(song, "fast", false, "unmatched")
    }

    private fun traceManagedSongClassification(
        song: SongItem,
        mode: String,
        result: Boolean,
        reason: String,
        reference: String? = song.localFilePath ?: song.mediaUri
    ): Boolean {
        val channel = song.channelId?.filterNot { it.isISOControl() }?.take(80) ?: "none"
        NPLogger.d(
            TAG,
            "LocalPlaybackTrace stage=managed_classification mode=$mode " +
                "songId=${song.id} channel=$channel " +
                "audioIdPresent=${!song.audioId.isNullOrBlank()} " +
                "sourceStableKeyPresent=${!song.sourceStableKey.isNullOrBlank()} " +
                "result=$result reason=$reason " +
                "configuredRoot=${playbackLogReference(settings.configuredDirectoryUri)} " +
                "reference=${playbackLogReference(reference)}"
        )
        return result
    }

    internal suspend fun findDownloadedAudioByCandidateBaseNamesImpl(
        context: Context,
        candidateBaseNames: List<String>
    ): StoredEntry? = withContext(Dispatchers.IO) {
        val normalizedBaseNames = candidateBaseNames
            .map(String::trim)
            .filter(String::isNotBlank)
            .distinct()
        if (normalizedBaseNames.isEmpty()) {
            return@withContext null
        }
        val root = directoryAccess.resolveRootBlocking(context)
        val refresh = treeDirectories.refreshRootEntries(context, root)
        if (!refresh.isComplete) {
            NPLogger.w(TAG, "取消清理跳过不完整根目录查询: candidates=${normalizedBaseNames.size}")
            return@withContext null
        }
        findAudioEntry(
            audioEntries = refresh.entries,
            baseNames = normalizedBaseNames
        )
    }

    internal fun findDownloadedAudioIncludingMetadataLessImpl(
        snapshot: DownloadLibrarySnapshot,
        song: SongItem
    ): StoredEntry? {
        findAudioEntry(snapshot, song)?.let { return it }
        if (snapshot.audioEntriesWithoutMetadata.isEmpty()) return null
        return ManagedDownloadStorageLookup.findAudioEntry(
            audioEntries = snapshot.audioEntriesWithoutMetadata,
            baseNames = candidateManagedDownloadBaseNames(song, settings.fileNameTemplate)
        )
    }

    internal fun findPendingDownloadedAudioImpl(
        snapshot: DownloadLibrarySnapshot,
        song: SongItem
    ): StoredEntry? {
        val pendingEntries = snapshot.pendingAudioEntries
        if (pendingEntries.isEmpty()) {
            return null
        }
        val localReferences = listOfNotNull(song.localFilePath, song.mediaUri)
            .filter { reference ->
                reference.startsWith("/") || reference.startsWith("content://", ignoreCase = true)
            }
            .distinct()
        localReferences.firstNotNullOfOrNull { reference ->
            pendingEntries.firstOrNull { entry ->
                entry.reference == reference ||
                    entry.mediaUri == reference ||
                    entry.localFilePath == reference
            }
        }?.let { return it }

        val stableKeys = setOfNotNull(
            song.stableKey().takeIf(String::isNotBlank),
            song.sourceStableKey?.trim()?.takeIf(String::isNotBlank)
        ).toMutableSet().apply {
            song.remoteDownloadIdentityOrNull()
                ?.stableKey()
                ?.takeIf(String::isNotBlank)
                ?.let(::add)
        }
        val metadataMatch = pendingEntries.mapNotNull { entry ->
            val metadata = metadataForAudioEntry(snapshot, entry) ?: return@mapNotNull null
            val matchesIdentity = metadata.stableKey in stableKeys ||
                (song.id > 0L && metadata.songId == song.id) ||
                metadata.mediaUri != null && metadata.mediaUri == song.mediaUri
            if (matchesIdentity) entry to metadata else null
        }.maxWithOrNull(
            compareBy<Pair<StoredEntry, DownloadedAudioMetadata>> {
                it.second.downloadFinalized == true
            }
                .thenBy { it.first.sizeBytes }
                .thenBy { it.first.lastModifiedMs }
        )
        if (metadataMatch != null) {
            return metadataMatch.first
        }
        return ManagedDownloadStorageLookup.findPendingAudioEntry(
            audioEntries = pendingEntries,
            // pending 音频也要遵循当前模板及历史模板, 自定义命名不能漏掉
            baseNames = candidateManagedDownloadBaseNames(song, settings.fileNameTemplate)
        )
    }

    internal suspend fun queryStoredEntryImpl(context: Context, reference: String?): StoredEntry? = withContext(Dispatchers.IO) {
        val target = reference?.takeIf { it.isNotBlank() } ?: return@withContext null
        val root = directoryAccess.resolveRootBlocking(context)
        val knownEntry = snapshotCacheStore.cachedSnapshot(context, restorePersisted = false)
            ?.takeIf { snapshotCacheStore.currentKey(context) == rootKeyForResolvedRoot(root) }
            ?.audioEntriesByLookupKey?.get(target)
        ManagedDownloadStoredReferenceLookup.query(
            context = context,
            root = root,
            reference = target,
            knownEntry = knownEntry
        )
    }

    internal suspend fun findMetadataForAudioImpl(context: Context, audio: StoredEntry): StoredEntry? =
        withContext(Dispatchers.IO) {
        val snapshot = snapshotPublication.resolveSnapshotForIndexedLookup(context)
            ?: snapshotBuilder.buildDownloadLibrarySnapshotBlocking(context)
        val canonicalAudioName = ManagedDownloadTreeNaming.canonicalLookupName(audio.name)
        val canonicalLogicalName = ManagedDownloadTreeNaming.canonicalLookupName(audio.logicalName)
        snapshot.metadataEntriesByAudioName[audio.logicalName]
            ?: snapshot.metadataEntriesByCanonicalAudioName[canonicalAudioName]
            ?: snapshot.metadataEntriesByCanonicalAudioName[canonicalLogicalName]
            ?: metadata.findMetadataByDirectLookup(context, audio)
    }

    internal fun findAudioEntry(
        snapshot: DownloadLibrarySnapshot,
        song: SongItem
    ): StoredEntry? {
        return ManagedDownloadStorageLookup.findAudioEntry(
            snapshot = snapshot,
            song = song,
            fileNameTemplate = settings.fileNameTemplate
        )?.let { result ->
            if (LOG_HOT_AUDIO_HITS) {
                NPLogger.d(TAG, "命中已下载音频(${result.hitType}): song=${song.displayName()}, file=${result.entry.name}")
            }
            result.entry
        }
    }

    internal fun findAudioEntry(audioEntries: List<StoredEntry>, baseNames: List<String>): StoredEntry? {
        return ManagedDownloadStorageLookup.findAudioEntry(audioEntries, baseNames)
    }

    internal fun findDownloadedAudioBlocking(
        context: Context,
        song: SongItem,
        forceRefresh: Boolean = false
    ): StoredEntry? {
        val snapshot = snapshotBuilder.buildDownloadLibrarySnapshotBlocking(context, forceRefresh = forceRefresh)
        val entry = findAudioEntry(snapshot, song) ?: return null
        if (
            resolveStoredEntryPlaybackUri(entry)?.let { playbackUri ->
                inspectStorageReference(context, playbackUri)
            } ==
                ManagedDownloadReferenceIo.AccessResult.Accessible
        ) {
            return entry
        }
        if (forceRefresh) {
            return null
        }
        return findDownloadedAudioBlocking(context, song, forceRefresh = true)
    }
}

internal fun resolveIndependentExternalImportReference(context: Context, song: SongItem): String? {
    return resolveIndependentExternalImportReferenceImpl(context, song)
}

internal fun hasManagedDownloadIdentityHint(song: SongItem): Boolean {
    return hasManagedDownloadIdentityHintImpl(song)
}

internal fun isKnownManagedDownloadDocumentId(
    documentId: String,
    treeDocumentId: String?
): Boolean {
    return isKnownManagedDownloadDocumentIdImpl(documentId, treeDocumentId)
}

internal fun isManagedDownloadRelativePath(
    relativePath: String?,
    treeDocumentId: String?
): Boolean {
    return isManagedDownloadRelativePathImpl(relativePath, treeDocumentId)
}

internal fun normalizeManagedAudioFileName(raw: String?): String? {
    return normalizeManagedAudioFileNameImpl(raw)
}

internal fun resolveManagedAudioDisplayName(
    context: Context,
    song: SongItem
): String? {
    return resolveManagedAudioDisplayNameImpl(context, song)
}

internal fun shouldTreatAudioAsManaged(
    audioName: String,
    metadataAudioNames: Set<String>,
    coverEntryNames: Set<String>,
    lyricEntryNames: Set<String>,
    allowMetadataLessAudio: Boolean
): Boolean {
    return ManagedDownloadManagedAudioPolicy.shouldTreatAudioAsManaged(
        audioName = audioName,
        metadataAudioNames = metadataAudioNames,
        coverEntryNames = coverEntryNames,
        lyricEntryNames = lyricEntryNames,
        allowMetadataLessAudio = allowMetadataLessAudio
    )
}

internal fun resolveIndependentExternalImportReferenceImpl(
    context: Context,
    song: SongItem
): String? {
    if (hasManagedDownloadIdentityHint(song)) return null
    return runCatching {
        song.independentExternalImportReference(ManagedDownloadRootResolver.defaultRootDirectory(context))
    }.getOrNull()
}

internal fun hasManagedDownloadIdentityHintImpl(song: SongItem): Boolean {
    if (!LocalSongSupport.isLocalSong(song, null)) {
        return false
    }
    val rawChannel = song.channelId?.trim()?.takeIf(String::isNotBlank)
    if (rawChannel?.equals("local", ignoreCase = true) == true) {
        return false
    }
    val sourceChannel = rawChannel
        ?.trim()
        ?.takeIf { !it.equals("local", ignoreCase = true) }
    if (song.remoteSourceIdentityOrNull() != null) {
        return true
    }
    if (
        sourceChannel != null &&
            (
                !song.audioId.isNullOrBlank() ||
                    !song.subAudioId.isNullOrBlank() ||
                    song.id > 0L
                )
    ) {
        return true
    }
    return hasManagedDownloadPathHint(song)
}

internal fun isKnownManagedDownloadDocumentIdImpl(
    documentId: String,
    treeDocumentId: String?
): Boolean {
    val normalizedDocumentId = documentId.trim().takeIf(String::isNotBlank)
        ?: return false
    val normalizedTreeDocumentId = treeDocumentId
        ?.trim()
        ?.takeIf(String::isNotBlank)
        ?: return false
    // Provider 文档 ID 是不透明值，其中的斜线和冒号都是数据，不能拿来推断层级
    return normalizedDocumentId == normalizedTreeDocumentId
}

internal fun isManagedDownloadRelativePathImpl(
    relativePath: String?,
    treeDocumentId: String?
): Boolean {
    val normalizedRelativePath = relativePath
        ?.replace('\\', '/')
        ?.trim()
        ?.trim('/')
        ?.takeIf(String::isNotBlank)
        ?: return false
    val managedRoots = buildList {
        treeDocumentId
            ?.substringAfter(':', missingDelimiterValue = treeDocumentId)
            ?.replace('\\', '/')
            ?.trim('/')
            ?.takeIf(String::isNotBlank)
            ?.let(::add)
        add(LEGACY_DOWNLOAD_ROOT_RELATIVE_PATH)
    }.distinct()
    return managedRoots.any { managedRoot ->
        normalizedRelativePath == managedRoot ||
            normalizedRelativePath.startsWith("$managedRoot/") ||
            normalizedRelativePath.endsWith("/$managedRoot") ||
            normalizedRelativePath.contains("/$managedRoot/")
    }
}

internal fun normalizeManagedAudioFileNameImpl(raw: String?): String? {
    val value = raw?.trim()?.takeIf(String::isNotBlank) ?: return null
    if (value.startsWith("/")) {
        return File(value).name.takeIf(String::isNotBlank)
    }
    val segment: String = runCatching {
        value.toUri().lastPathSegment
    }.getOrNull()?.takeIf(String::isNotBlank)
        ?: value.substringAfterLast('/')
    val decoded = runCatching { Uri.decode(segment) }
        .getOrNull()
        ?.takeIf(String::isNotBlank)
        ?: runCatching {
            java.net.URLDecoder.decode(segment, Charsets.UTF_8.name())
        }.getOrDefault(segment)
    return decoded
        .substringAfterLast('/')
        .substringAfterLast(':')
        .takeIf(String::isNotBlank)
}

internal fun resolveManagedAudioDisplayNameImpl(
    context: Context,
    song: SongItem
): String? {
    val rawFileName = song.localFileName?.trim()?.takeIf(String::isNotBlank)
    val normalizedHint = normalizeManagedAudioFileName(rawFileName)
        ?: normalizeManagedAudioFileName(song.localFilePath)
        ?: normalizeManagedAudioFileName(song.mediaUri)
    val contentUri = listOfNotNull(song.mediaUri, song.localFilePath)
        .firstOrNull { it.startsWith("content://", ignoreCase = true) }
        ?.let { runCatching { it.toUri() }.getOrNull() }
    val hintLooksUsable = (
        normalizedHint
            ?.substringAfterLast('.', "")
            ?.lowercase()
            ?.let { it in audioExtensions }
            == true
        )
    if (contentUri == null || (hintLooksUsable && '%' !in rawFileName.orEmpty())) {
        return normalizedHint
    }
    val queriedName = try {
        context.contentResolver.query(
            contentUri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index >= 0 && cursor.moveToFirst()) {
                cursor.getString(index)?.takeIf(String::isNotBlank)
            } else {
                null
            }
        }
    } catch (error: SecurityException) {
        throw error
    } catch (_: Exception) {
        null
    }
    return queriedName
        ?: try {
            DocumentFile.fromSingleUri(context, contentUri)?.name
        } catch (error: SecurityException) {
            throw error
        } catch (_: Exception) {
            null
        }
        ?: normalizedHint
}

internal fun isMissingReplacementBackup(
    context: Context,
    targetRoot: RootHandle,
    backup: StoredEntry
): Boolean {
    val normalized = backup.reference.trim()
    if (!isMigrationReferenceBoundToRoot(targetRoot, normalized)) return false
    return when (inspectStorageReference(context, normalized)) {
        ManagedDownloadReferenceIo.AccessResult.Missing -> true
        else -> false
    }
}

internal fun hasManagedDownloadPathHint(song: SongItem): Boolean {
    return listOfNotNull(song.localFilePath, song.mediaUri).any { reference ->
        val raw = reference.trim().replace('\\', '/')
        val decoded = runCatching { Uri.decode(raw) }.getOrNull() ?: raw
        val normalized = "/${decoded.trim('/')}/"
            .replace("//", "/")
            .lowercase()
        normalized.contains("/neriplayer-download/")
    }
}

internal fun isMediaStoreSongWithinManagedRoot(
    context: Context,
    songReferences: List<Uri>,
    treeDocumentId: String?
): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
        return false
    }
    val mediaStoreReference = songReferences.firstOrNull { reference ->
        reference.authority.equals("media", ignoreCase = true)
    } ?: return false
    val relativePath = try {
        context.contentResolver.query(
            mediaStoreReference,
            arrayOf(MediaStore.MediaColumns.RELATIVE_PATH),
            null,
            null,
            null
        )?.use { cursor ->
            val index = cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
            if (index >= 0 && cursor.moveToFirst() && !cursor.isNull(index)) {
                cursor.getString(index)
            } else {
                null
            }
        }
    } catch (error: SecurityException) {
        throw error
    } catch (_: Exception) {
        null
    }
    return isManagedDownloadRelativePath(
        relativePath = relativePath,
        treeDocumentId = treeDocumentId
    )
}

internal fun isDocumentWithinManagedTree(
    context: Context,
    songReference: Uri,
    treeDocumentId: String
): Boolean {
    return try {
        DocumentsContract.findDocumentPath(
            context.contentResolver,
            songReference
        )?.path?.any { documentId -> documentId == treeDocumentId } == true
    } catch (error: SecurityException) {
        throw error
    } catch (_: Exception) {
        false
    }
}
