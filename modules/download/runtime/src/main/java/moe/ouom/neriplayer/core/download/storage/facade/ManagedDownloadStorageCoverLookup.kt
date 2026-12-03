package moe.ouom.neriplayer.core.download.storage.facade

import android.content.Context
import androidx.core.net.toUri
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.DownloadLibrarySnapshot
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.storage.lookup.ManagedDownloadCoverLookup
import moe.ouom.neriplayer.core.download.storage.operation.*
import moe.ouom.neriplayer.core.download.storage.operation.content.*
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.*
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSettings
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSidecarSnapshot
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSnapshotBuilder
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSnapshotPublication
import moe.ouom.neriplayer.core.download.storage.recovery.*
import moe.ouom.neriplayer.core.download.storage.snapshot.ManagedDownloadSnapshotCacheStore

internal class ManagedDownloadStorageCoverLookup(
    private val settings: ManagedDownloadStorageSettings,
    private val snapshotCacheStore: ManagedDownloadSnapshotCacheStore,
    private val sidecarSnapshot: ManagedDownloadStorageSidecarSnapshot,
    private val snapshotBuilder: ManagedDownloadStorageSnapshotBuilder,
    private val snapshotPublication: ManagedDownloadStorageSnapshotPublication
) {
    internal fun peekCoverReference(audio: StoredEntry): String? {
        val snapshot = snapshotCacheStore.peekSnapshot() ?: return null
        return ManagedDownloadCoverLookup.findCoverReference(snapshot, audio)
    }

    internal fun coverLookupRevision(): String =
        "${snapshotCacheStore.coverRevision.value}:${settings.fileNameTemplateState.value.revision}"

    internal suspend fun findCoverReferenceByFileName(
        context: Context,
        fileName: String?,
        forceRefresh: Boolean = true,
        preferSidecarRefresh: Boolean = false
    ): String? = findCoverReferenceByFileNameImpl(context, fileName, forceRefresh, preferSidecarRefresh)

    internal suspend fun isManagedCoverReference(
        context: Context,
        reference: String?
    ): Boolean = isManagedCoverReferenceImpl(context, reference)

    internal suspend fun findCoverReferenceByAssetHash(
        context: Context,
        assetHash: String?
    ): String? = findCoverReferenceByAssetHashImpl(context, assetHash)

    internal suspend fun findCoverReference(context: Context, audio: StoredEntry): String? = withContext(Dispatchers.IO) {
        val snapshot = snapshotPublication.resolveSnapshotForIndexedLookup(context)
            ?: snapshotBuilder.buildDownloadLibrarySnapshotBlocking(context)
        ManagedDownloadCoverLookup.findCoverReference(snapshot, audio)
    }

    internal suspend fun findCoverReferenceByFileNameImpl(
        context: Context,
        fileName: String?,
        forceRefresh: Boolean = true,
        preferSidecarRefresh: Boolean = false
    ): String? = withContext(Dispatchers.IO) {
        val normalizedName = fileName
            ?.trim()
            ?.takeIf { name ->
                name.isNotBlank() &&
                    name != "." &&
                    name != ".." &&
                    '/' !in name &&
                    '\\' !in name
            }
            ?: return@withContext null
        fun findReference(snapshot: DownloadLibrarySnapshot): String? {
            return snapshot.coverEntriesByName[normalizedName]?.reference
                ?: snapshot.coverEntriesByName.values.firstOrNull { entry ->
                    entry.name.equals(normalizedName, ignoreCase = true)
                }?.reference
        }

        val cachedSnapshot = snapshotCacheStore.cachedSnapshot(
            context = context,
            restorePersisted = true
        )
        if (shouldUseSidecarRefreshForCoverLookup(
                forceRefresh = forceRefresh,
                preferSidecarRefresh = preferSidecarRefresh,
                hasCachedSnapshot = cachedSnapshot != null
            )
        ) {
            // 播放侧只需刷新歌词和封面目录，不要在大 SAF 目录上重新解析每条音频元数据
            // 这样切歌时不会被整棵目录拖慢
            val snapshotForRefresh = cachedSnapshot ?: return@withContext null
            val refreshedSnapshot = sidecarSnapshot.refreshDownloadSidecarSnapshotBlocking(
                context = context,
                snapshot = snapshotForRefresh,
                respectThrottle = true
            )
            return@withContext findReference(refreshedSnapshot)
        }
        val snapshot = if (forceRefresh) {
            snapshotBuilder.buildDownloadLibrarySnapshotBlocking(
                context = context,
                forceRefresh = true
            )
        } else {
            cachedSnapshot ?: snapshotBuilder.buildDownloadLibrarySnapshotBlocking(
                context = context,
                forceRefresh = false
            )
        }
        findReference(snapshot)
    }

    internal suspend fun isManagedCoverReferenceImpl(
        context: Context,
        reference: String?
    ): Boolean = withContext(Dispatchers.IO) {
        val normalizedReference = normalizeCoverReference(reference) ?: return@withContext false
        val snapshot = snapshotBuilder.buildDownloadLibrarySnapshotBlocking(
            context = context,
            forceRefresh = false
        )
        snapshot.coverEntriesByName.values.any { entry ->
            listOf(entry.reference, entry.mediaUri, entry.localFilePath)
                .any { candidate ->
                    normalizeCoverReference(candidate) == normalizedReference
                }
        }
    }

    internal suspend fun findCoverReferenceByAssetHashImpl(
        context: Context,
        assetHash: String?
    ): String? = withContext(Dispatchers.IO) {
        val normalizedHash = assetHash
            ?.trim()
            ?.takeIf { it.matches(Regex("[0-9a-fA-F]{64}")) }
            ?: return@withContext null
        val snapshot = snapshotBuilder.buildDownloadLibrarySnapshotBlocking(
            context = context,
            forceRefresh = true
        )
        snapshot.coverEntriesByName.values.firstOrNull { entry ->
            entry.name.substringBeforeLast('.', entry.name)
                .equals(normalizedHash, ignoreCase = true)
        }?.reference
    }
}

internal fun shouldUseSidecarRefreshForCoverLookup(
    forceRefresh: Boolean,
    preferSidecarRefresh: Boolean,
    hasCachedSnapshot: Boolean
): Boolean = forceRefresh && preferSidecarRefresh && hasCachedSnapshot

internal fun normalizeCoverReference(reference: String?): String? {
    val raw = reference?.trim()?.takeIf(String::isNotBlank) ?: return null
    val uri = runCatching { raw.toUri() }.getOrNull()
    if (uri?.scheme?.equals("file", ignoreCase = true) != true) {
        return raw
    }
    val path = uri.path?.takeIf(String::isNotBlank) ?: return raw
    return runCatching { File(path).canonicalPath }.getOrElse { path }
}
