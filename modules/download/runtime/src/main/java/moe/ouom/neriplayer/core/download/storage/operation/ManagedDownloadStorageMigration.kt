package moe.ouom.neriplayer.core.download.storage.operation

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.storage.directory.ManagedDownloadDirectoryIdentity
import moe.ouom.neriplayer.common.time.elapsedMillisSince
import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.storage.MANAGED_DOWNLOAD_STORAGE_TAG as TAG
import moe.ouom.neriplayer.core.download.storage.facade.*
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedDownloadMigrationEntryCollector
import moe.ouom.neriplayer.core.download.storage.operation.content.*
import moe.ouom.neriplayer.core.download.storage.operation.content.treeDocumentIdOrNull
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.*
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSettings
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSnapshotPublication
import moe.ouom.neriplayer.core.download.storage.recovery.*
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle as RootHandle
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootProbeResult
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootProviderException
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootResolver
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootUnavailableException
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeChildRegistry
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeDirectories
import moe.ouom.neriplayer.data.local.storage.LocalAssetInvalidationBus
import moe.ouom.neriplayer.data.local.storage.LocalStorageRootGeneration

internal class ManagedDownloadStorageDirectoryAccess(
    private val rootResolver: ManagedDownloadRootResolver,
    private val settings: ManagedDownloadStorageSettings,
    private val treeChildRegistry: ManagedDownloadTreeChildRegistry,
    private val treeDirectories: ManagedDownloadTreeDirectories,
    private val snapshotPublication: ManagedDownloadStorageSnapshotPublication
) {
    internal fun primeSettings(directoryUri: String?, directoryLabel: String?, fileNameTemplate: String? = null) {
        return primeSettingsImpl(directoryUri, directoryLabel, fileNameTemplate)
    }

    internal fun updateCustomDirectoryUri(uri: String?) {
        // 设置保存回调和偏好观察者会重复通知同一目录，不能打断正在重建的快照
        if (!settings.updateDirectoryUri(uri)) return
        val generation = LocalStorageRootGeneration.update(uri)
        LocalAssetInvalidationBus.publishRootChanged(generation)
        clearTreeDirectoryCache()
        snapshotPublication.invalidateSnapshotCache()
    }

    internal fun updateConfiguredTreeUri(uri: String?) {
        updateCustomDirectoryUri(uri)
    }

    internal fun updateCustomDirectoryLabel(label: String?) {
        settings.updateDirectoryLabel(label)
    }

    internal fun updateDownloadFileNameTemplate(template: String?) {
        settings.updateFileNameTemplate(template)
    }

    internal fun currentDownloadFileNameTemplate(): String? = settings.fileNameTemplate

    internal fun configuredDirectoryUri(): String? = settings.configuredDirectoryUri

    internal fun isConfiguredDirectoryUri(uri: String): Boolean = settings.configuredDirectoryUri == uri

    internal fun describeConfiguredDirectory(
        context: Context,
        uriString: String? = settings.configuredDirectoryUri
    ): String {
        return settings.describeDirectory(context, uriString)
    }

    internal suspend fun hasMigratableDownloads(
        context: Context,
        directoryUri: String?
    ): Boolean = hasMigratableDownloadsImpl(context, directoryUri)

    internal suspend fun hasActualDirectoryEntries(
        context: Context,
        directoryUri: String?
    ): Boolean = hasActualDirectoryEntriesImpl(context, directoryUri)

    internal suspend fun usesDocumentTree(context: Context): Boolean = withContext(Dispatchers.IO) {
        // SAF 配置目录失去权限时必须停止下载, 不能隐式切换到私有目录
        resolveUsesDocumentTreeSafely(settings.configuredDirectoryUri) {
            resolveRootBlocking(context) is RootHandle.TreeRoot
        }
    }

    internal suspend fun probeStorageRoot(
        context: Context
    ): ManagedDownloadRootProbeResult = probeStorageRootImpl(context)

    internal suspend fun isStorageRootResolvable(context: Context): Boolean {
        return probeStorageRoot(context) is ManagedDownloadRootProbeResult.Accessible
    }

    internal suspend fun currentSnapshotRootKey(context: Context): String = withContext(Dispatchers.IO) {
        resolveSnapshotCacheKey(context)
    }

    internal suspend fun probeStorageRootImpl(
        context: Context
    ): ManagedDownloadRootProbeResult = withContext(Dispatchers.IO) {
        try {
            val configuredUri = rootResolver.normalizeDirectoryUri(settings.configuredDirectoryUri)
            if (configuredUri.isNullOrBlank()) {
                ManagedDownloadRootProbeResult.Accessible
            } else {
                rootResolver.probeTreeRoot(context, configuredUri)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: ManagedDownloadRootProviderException) {
            ManagedDownloadRootProbeResult.ProviderFailure(error)
        } catch (error: Exception) {
            ManagedDownloadRootProbeResult.ProviderFailure(
                ManagedDownloadRootProviderException(
                    reference = "configured-root",
                    cause = error
                )
            )
        }
    }

    internal fun primeSettingsImpl(directoryUri: String?, directoryLabel: String?, fileNameTemplate: String? = null) {
        settings.prime(
            directoryUri = directoryUri,
            directoryLabel = directoryLabel,
            fileNameTemplate = fileNameTemplate
        )
        val generation = LocalStorageRootGeneration.update(directoryUri)
        LocalAssetInvalidationBus.publishRootChanged(generation)
        clearTreeDirectoryCache()
        snapshotPublication.invalidateSnapshotCache()
        NPLogger.i(
            TAG,
            "下载目录设置已生效: directory=${directoryIdentity(directoryUri) ?: "default"}, " +
                "generation=$generation, template=${settings.fileNameTemplate ?: "default"}"
        )
    }

    internal suspend fun hasMigratableDownloadsImpl(
        context: Context,
        directoryUri: String?
    ): Boolean = withContext(Dispatchers.IO) {
        val startedAtNanos = System.nanoTime()
        try {
            val root = resolveRoot(context, directoryUri)
                ?: throw ManagedDownloadRootUnavailableException(directoryUri.orEmpty())
            val allowMetadataLessAudio = shouldIndexMetadataLessAudio(directoryUri)
            var sidecarEnumerationRequired = false
            val refresh = treeDirectories.refreshManagedMigrationEntries(
                context = context,
                root = root,
                requiresSidecarEntries = { rootEntries ->
                    ManagedDownloadMigrationEntryCollector.requiresSidecarEvidence(
                        rootEntries = rootEntries,
                        allowMetadataLessAudio = allowMetadataLessAudio
                    ).also { required ->
                        sidecarEnumerationRequired = required
                    }
                }
            )
            requireCompleteMigrationDirectoryScan(
                root = root,
                isComplete = refresh.isComplete
            )
            val hasManagedEntries = ManagedDownloadMigrationEntryCollector.hasAnyManagedEntry(
                rootEntries = refresh.rootEntries,
                coverEntries = refresh.coverEntries,
                lyricEntries = refresh.lyricEntries,
                allowMetadataLessAudio = allowMetadataLessAudio
            )
            NPLogger.d(
                TAG,
                "migration_preflight stage=presence_scan status=complete " +
                    "rootType=${if (root is RootHandle.TreeRoot) "tree" else "file"} " +
                    "rootEntries=${refresh.rootEntries.size} " +
                    "coverEntries=${refresh.coverEntries.size} " +
                    "lyricEntries=${refresh.lyricEntries.size} " +
                    "sidecarEnumerationRequired=$sidecarEnumerationRequired " +
                    "managedEntriesPresent=$hasManagedEntries " +
                    "elapsedMs=${elapsedMillisSince(startedAtNanos)}"
            )
            hasManagedEntries
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            NPLogger.w(
                TAG,
                "migration_preflight stage=presence_scan status=failed " +
                    "errorType=${error::class.java.simpleName} " +
                    "elapsedMs=${elapsedMillisSince(startedAtNanos)}"
            )
            throw error
        }
    }

    internal suspend fun hasActualDirectoryEntriesImpl(
        context: Context,
        directoryUri: String?
    ): Boolean = withContext(Dispatchers.IO) {
        val startedAtNanos = System.nanoTime()
        try {
            val root = resolveRoot(context, directoryUri)
                ?: throw ManagedDownloadRootUnavailableException(directoryUri.orEmpty())
            val refresh = treeDirectories.refreshRootEntries(context, root)
            requireCompleteMigrationDirectoryScan(
                root = root,
                isComplete = refresh.isComplete
            )
            val rootDocumentId = (root as? RootHandle.TreeRoot)
                ?.tree
                ?.uri
                ?.let(::treeDocumentIdOrNull)
            var ignoredSelfRows = 0
            val hasActualEntries = refresh.entries.any { entry ->
                val isVirtualSelfRow = rootDocumentId != null &&
                    runCatching { treeDocumentIdOrNull(entry.mediaUri.toUri()) }
                        .getOrNull() == rootDocumentId
                if (isVirtualSelfRow) {
                    ignoredSelfRows++
                }
                !isVirtualSelfRow
            }
            NPLogger.d(
                TAG,
                "migration_preflight stage=target_non_empty status=complete " +
                    "rootType=${if (root is RootHandle.TreeRoot) "tree" else "file"} " +
                    "rootEntries=${refresh.entries.size} " +
                    "ignoredSelfRows=$ignoredSelfRows " +
                    "nonEmpty=$hasActualEntries " +
                    "elapsedMs=${elapsedMillisSince(startedAtNanos)}"
            )
            hasActualEntries
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            NPLogger.w(
                TAG,
                "migration_preflight stage=target_non_empty status=failed " +
                    "errorType=${error::class.java.simpleName} " +
                    "elapsedMs=${elapsedMillisSince(startedAtNanos)}"
            )
            throw error
        }
    }

    internal fun resolveRootForOperation(
        context: Context,
        directoryUri: String?,
        useDefaultRootWhenDirectoryUriMissing: Boolean,
        unavailableMessage: String
    ): RootHandle? {
        val normalizedDirectoryUri = directoryUri
            ?.trim()
            ?.takeIf(String::isNotBlank)
        if (normalizedDirectoryUri != null) {
            return resolveRootBlocking(context, normalizedDirectoryUri)
                ?: run {
                    NPLogger.w(
                        TAG,
                        "$unavailableMessage: directoryUri=$normalizedDirectoryUri"
                    )
                    null
                }
        }
        return if (useDefaultRootWhenDirectoryUriMissing) {
            rootResolver.createDefaultRoot(context)
        } else {
            resolveRootBlocking(context)
        }
    }

    internal fun resolveRootBlocking(context: Context): RootHandle {
        return rootResolver.resolveConfiguredRoot(
            context = context,
            configuredDirectoryUri = settings.configuredDirectoryUri,
            onUnavailableTreeRoot = { configuredUri ->
                NPLogger.w(TAG, "自定义下载目录不可用，停止读写并等待重新授权: $configuredUri")
            }
        )
    }

    internal fun resolveRootBlocking(context: Context, directoryUriString: String?): RootHandle? {
        return rootResolver.resolveRoot(context, directoryUriString)
    }


    internal fun shouldIndexMetadataLessAudio(directoryUri: String?): Boolean {
        return rootResolver.normalizeDirectoryUri(directoryUri) == null
    }


    internal fun clearTreeDirectoryCache() {
        treeDirectories.clear()
        treeChildRegistry.clear()
        rootResolver.clearCache()
    }


    internal fun resolveSnapshotCacheKey(context: Context): String {
        val appContext = context.applicationContext
        val configuredUri = rootResolver.normalizeDirectoryUri(settings.configuredDirectoryUri)
        if (configuredUri != null) {
            val identity = ManagedDownloadDirectoryIdentity.directoryIdentity(configuredUri)
                ?: configuredUri
            return "tree:$identity"
        }
        val resolvedRoot = rootResolver.resolveRoot(appContext, settings.configuredDirectoryUri)
            ?: RootHandle.FileRoot(ManagedDownloadRootResolver.defaultRootDirectory(appContext))
        return rootKeyForResolvedRoot(resolvedRoot)
    }



    internal suspend fun resolveRoot(context: Context, directoryUriString: String?): RootHandle? = withContext(Dispatchers.IO) {
        resolveRootBlocking(context, directoryUriString)
    }

    internal fun shouldIndexMetadataLessAudio(): Boolean {
        return shouldIndexMetadataLessAudio(settings.configuredDirectoryUri)
    }
}

internal fun directoryIdentity(uriString: String?): String? {
    return ManagedDownloadDirectoryIdentity.directoryIdentity(uriString)
}

internal fun areEquivalentDirectoryUris(first: String?, second: String?): Boolean {
    return ManagedDownloadDirectoryIdentity.areEquivalentDirectoryUris(first, second)
}

internal fun canonicalizeDirectoryUri(uriString: String?): String? {
    return ManagedDownloadDirectoryIdentity.normalizeConfiguredDirectoryUri(uriString)
}

internal fun releasePersistedDirectoryPermission(context: Context, uriString: String?) {
    return releasePersistedDirectoryPermissionImpl(context, uriString)
}

internal fun resolveUsesDocumentTreeSafely(
    configuredDirectoryUri: String?,
    resolveRoot: () -> Boolean
): Boolean {
    return resolveUsesDocumentTreeSafelyImpl(configuredDirectoryUri, resolveRoot)
}

internal fun releasePersistedDirectoryPermissionImpl(context: Context, uriString: String?) {
    val uri = uriString?.takeIf { it.isNotBlank() }?.let(Uri::parse) ?: return
    runCatching {
        context.contentResolver.releasePersistableUriPermission(
            uri,
            android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        )
    }.onFailure {
        NPLogger.w(TAG, "释放下载目录权限失败: ${it.message}", it)
    }
}

internal fun resolveUsesDocumentTreeSafelyImpl(
    configuredDirectoryUri: String?,
    resolveRoot: () -> Boolean
): Boolean {
    if (configuredDirectoryUri.isNullOrBlank()) {
        return false
    }
    return try {
        resolveRoot()
    } catch (error: CancellationException) {
        throw error
    } catch (error: ManagedDownloadRootProviderException) {
        NPLogger.w(
            TAG,
            "检查 SAF 下载目录时 provider 暂时不可用，保留 SAF 写入模式: " +
                "${error.message}",
            error
        )
        true
    } catch (error: Exception) {
        NPLogger.w(
            TAG,
            "检查配置 SAF 下载目录失败，保留 SAF 写入模式: " +
                "${error.javaClass.simpleName}: ${error.message}",
            error
        )
        true
    }
}

internal fun rootKeyForResolvedRoot(root: RootHandle): String {
    return when (root) {
        is RootHandle.TreeRoot -> {
            val treeIdentity = ManagedDownloadDirectoryIdentity.directoryIdentity(
                root.tree.uri.toString()
            ) ?: root.tree.uri.toString()
            "tree:$treeIdentity"
        }
        is RootHandle.FileRoot -> "file:${root.dir.absolutePath}"
    }
}
