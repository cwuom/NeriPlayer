package moe.ouom.neriplayer.core.download.storage.root

import android.content.Context
import android.os.Environment
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.IOException
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.core.download.storage.ROOT_DIR_NAME
import moe.ouom.neriplayer.core.download.storage.TREE_ROOT_CACHE_VALIDATE_INTERVAL_MS
import moe.ouom.neriplayer.common.storage.directory.ManagedDownloadDirectoryIdentity
import moe.ouom.neriplayer.core.download.storage.reference.ManagedDownloadReferenceIo

private const val JVM_FALLBACK_DIRECTORY_NAME = "neriplayer-jvm"
private const val TAG = "ManagedDownloadRoot"

internal class ManagedDownloadRootResolver(
    private val locks: ManagedDownloadTreeDirectoryLocks
) {
    @Volatile
    private var cachedTreeRoot: CachedTreeRoot? = null

    @Volatile
    private var lastReportedUnavailability: String? = null

    fun normalizeDirectoryUri(uriString: String?): String? {
        return ManagedDownloadDirectoryIdentity.normalizeDirectoryUri(uriString)
    }

    fun resolveConfiguredRoot(
        context: Context,
        configuredDirectoryUri: String?,
        onUnavailableTreeRoot: (String) -> Unit
    ): ManagedDownloadRootHandle {
        val configuredUri = normalizeDirectoryUri(configuredDirectoryUri)
        resolveTreeRoot(context, configuredUri)?.let { return it }
        if (configuredUri != null) {
            onUnavailableTreeRoot(configuredUri)
            throw ManagedDownloadRootUnavailableException(configuredUri)
        }
        return createDefaultRoot(context)
    }

    fun resolveRoot(context: Context, directoryUriString: String?): ManagedDownloadRootHandle? {
        val normalizedUri = normalizeDirectoryUri(directoryUriString)
        return if (normalizedUri == null) {
            createDefaultRoot(context)
        } else {
            resolveTreeRoot(context, normalizedUri)
        }
    }

    fun resolveTreeRoot(context: Context, directoryUriString: String?): ManagedDownloadRootHandle.TreeRoot? {
        val normalizedUri = ManagedDownloadDirectoryIdentity.normalizeConfiguredDirectoryUri(directoryUriString)
            ?: return null
        val identity = ManagedDownloadDirectoryIdentity.directoryIdentity(normalizedUri) ?: normalizedUri
        if (requiresPersistedPermission(normalizedUri) &&
            !hasPersistedWritePermissionForIdentity(context, identity)
        ) {
            invalidateCachedTreeRoot(normalizedUri, identity)
            reportUnavailable(identity, "持久化读写授权不存在或只剩其中一项")
            return null
        }
        resolveCachedTreeRoot(context, normalizedUri, identity)?.let { return it }

        val lock = locks.lockFor("tree_root:$identity")
        return synchronized(lock) {
            resolveCachedTreeRoot(context, normalizedUri, identity)?.let { return@synchronized it }
            val treeUri = runCatching { normalizedUri.toUri() }.getOrNull() ?: return@synchronized null
            val tree = DocumentFile.fromTreeUri(context, treeUri) ?: return@synchronized null
            tree.takeIf { isAccessibleDirectory(context, it) }
                ?.let { rememberCachedTreeRoot(normalizedUri, identity, ManagedDownloadRootHandle.TreeRoot(it)) }
                ?: run {
                    reportUnavailable(identity, "授权仍在，但目录已不存在或拒绝访问")
                    null
                }
        }
    }

    fun probeTreeRoot(
        context: Context,
        directoryUriString: String?
    ): ManagedDownloadRootProbeResult {
        val normalizedUri = ManagedDownloadDirectoryIdentity
            .normalizeConfiguredDirectoryUri(directoryUriString)
            ?: return ManagedDownloadRootProbeResult.Accessible
        return try {
            if (resolveTreeRoot(context, normalizedUri) != null) {
                ManagedDownloadRootProbeResult.Accessible
            } else {
                ManagedDownloadRootProbeResult.Unavailable
            }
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

    fun hasPersistedWritePermission(context: Context, directoryUriString: String?): Boolean {
        val normalizedUri = ManagedDownloadDirectoryIdentity.normalizeConfiguredDirectoryUri(directoryUriString)
            ?: return false
        val identity = ManagedDownloadDirectoryIdentity.directoryIdentity(normalizedUri) ?: normalizedUri
        return hasPersistedWritePermissionForIdentity(context, identity)
    }

    fun createDefaultRoot(context: Context): ManagedDownloadRootHandle.FileRoot {
        val dir = defaultRootDirectory(context).apply { mkdirs() }
        return ManagedDownloadRootHandle.FileRoot(dir)
    }

    fun clearCache() {
        cachedTreeRoot = null
    }

    private fun resolveCachedTreeRoot(
        context: Context,
        normalizedUri: String,
        identity: String
    ): ManagedDownloadRootHandle.TreeRoot? {
        val now = System.currentTimeMillis()
        val cachedRoot = cachedTreeRoot
            ?.takeIf { it.identity == identity && it.normalizedUri == normalizedUri }
            ?: return null
        if (now - cachedRoot.validatedAtMs <= TREE_ROOT_CACHE_VALIDATE_INTERVAL_MS) {
            return cachedRoot.root
        }
        return cachedRoot.root
            .takeIf { isAccessibleDirectory(context, it.tree) }
            ?.also {
                cachedTreeRoot = cachedRoot.copy(validatedAtMs = now)
            }
    }

    private fun hasPersistedWritePermissionForIdentity(
        context: Context,
        identity: String
    ): Boolean {
        val permissions = runCatching {
            context.contentResolver.persistedUriPermissions
        }.logFailure(TAG) { "读取已授权目录列表失败，按未授权处理: directory=$identity" }.getOrNull() ?: return false
        return permissions.any { permission ->
            permission.isReadPermission &&
                permission.isWritePermission &&
                ManagedDownloadDirectoryIdentity.directoryIdentity(permission.uri.toString()) == identity
        }
    }

    // 目录不可用期间每次读写都会重新解析，原因不变时只记第一次
    private fun reportUnavailable(identity: String, reason: String) {
        val report = "$identity|$reason"
        if (lastReportedUnavailability == report) return
        lastReportedUnavailability = report
        NPLogger.w(TAG, "自定义下载目录不可访问: directory=$identity, reason=$reason")
    }

    private fun isAccessibleDirectory(context: Context, directory: DocumentFile): Boolean {
        return requireAccessibleManagedDownloadRoot(
            reference = directory.uri.toString(),
            result = ManagedDownloadReferenceIo.inspectDirectory(context, directory.uri)
        )
    }

    private fun invalidateCachedTreeRoot(normalizedUri: String, identity: String) {
        if (cachedTreeRoot?.normalizedUri == normalizedUri && cachedTreeRoot?.identity == identity) {
            cachedTreeRoot = null
        }
    }

    private fun requiresPersistedPermission(normalizedUri: String): Boolean {
        return runCatching { normalizedUri.toUri().authority }
            .getOrNull() == EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY
    }

    companion object {
        const val EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY =
            "com.android.externalstorage.documents"

        internal fun defaultRootDirectory(context: Context): File {
            // Android 单元测试的 Context 可能返回空或相对路径，避免把回退目录落到项目中
            val externalFilesDir = runCatching {
                context.getExternalFilesDir(Environment.DIRECTORY_MUSIC)
            }.getOrNull()
            val filesDir = runCatching { context.filesDir }.getOrNull()
            val baseDir = externalFilesDir?.takeIf { it.isAbsolute }
                ?: filesDir?.takeIf { it.isAbsolute }
                ?: jvmFallbackDirectory()
            return File(baseDir, ROOT_DIR_NAME)
        }

        private fun jvmFallbackDirectory(): File {
            val tempDir = System.getProperty("java.io.tmpdir")
                ?.takeIf(String::isNotBlank)
                ?.let(::File)
                ?.takeIf { it.isAbsolute }
                ?: error("java.io.tmpdir must be an absolute path")
            return File(tempDir, JVM_FALLBACK_DIRECTORY_NAME)
        }
    }

    private fun rememberCachedTreeRoot(
        normalizedUri: String,
        identity: String,
        root: ManagedDownloadRootHandle.TreeRoot
    ): ManagedDownloadRootHandle.TreeRoot {
        if (lastReportedUnavailability != null) {
            lastReportedUnavailability = null
            NPLogger.i(TAG, "自定义下载目录恢复可访问: directory=$identity")
        }
        cachedTreeRoot = CachedTreeRoot(
            identity = identity,
            normalizedUri = normalizedUri,
            root = root,
            validatedAtMs = System.currentTimeMillis()
        )
        return root
    }

    private data class CachedTreeRoot(
        val identity: String,
        val normalizedUri: String,
        val root: ManagedDownloadRootHandle.TreeRoot,
        val validatedAtMs: Long
    )
}

class ManagedDownloadRootProviderException(
    reference: String,
    cause: Throwable
) : IOException("DocumentsProvider 暂时无法检查下载目录: $reference", cause)

sealed interface ManagedDownloadRootProbeResult {
    data object Accessible : ManagedDownloadRootProbeResult
    data object Unavailable : ManagedDownloadRootProbeResult
    data class ProviderFailure(
        val error: ManagedDownloadRootProviderException
    ) : ManagedDownloadRootProbeResult
}

internal fun requireAccessibleManagedDownloadRoot(
    reference: String,
    result: ManagedDownloadReferenceIo.AccessResult
): Boolean {
    return when (result) {
        ManagedDownloadReferenceIo.AccessResult.Accessible -> true
        ManagedDownloadReferenceIo.AccessResult.Missing,
        ManagedDownloadReferenceIo.AccessResult.PermissionLost -> false
        is ManagedDownloadReferenceIo.AccessResult.ProviderFailure -> {
            throw ManagedDownloadRootProviderException(reference, result.error)
        }
    }
}
