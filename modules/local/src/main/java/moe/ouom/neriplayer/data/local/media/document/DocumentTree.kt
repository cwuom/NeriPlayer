package moe.ouom.neriplayer.data.local.media.document

import moe.ouom.neriplayer.data.local.media.DOCUMENT_CHILDREN_CACHE_MAX_CHILDREN
import moe.ouom.neriplayer.data.local.media.LocalDocumentNavigation
import moe.ouom.neriplayer.data.local.media.SAF_CHILDREN_QUERY_RETRY_COUNT
import moe.ouom.neriplayer.data.local.media.SAF_WRITE_READBACK_DELAYS_MS
import moe.ouom.neriplayer.data.local.media.SafAccessResult
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.local.media.inspection.queryContentInfo
import moe.ouom.neriplayer.data.local.media.isMediaStoreUri
import moe.ouom.neriplayer.data.local.media.sidecar.containsExactDocumentSource
import moe.ouom.neriplayer.data.local.media.sidecar.findExactDocumentSidecarChild
import moe.ouom.neriplayer.data.local.media.sidecar.findExactManagedSidecarDirectory
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import java.util.LinkedHashMap
import moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.net.toUri
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeNaming
import moe.ouom.neriplayer.data.local.storage.LocalStorageRootGeneration

internal class DocumentTree(
    private val documentCache: DocumentTreeCache
) {
    internal fun queryDocumentChildrenForMutation(
        context: Context,
        baseUri: Uri,
        parentDocumentId: String?
    ): List<DocumentChild>? {
        val resolvedParentId = parentDocumentId?.takeIf(String::isNotBlank) ?: return null
        repeat(SAF_CHILDREN_QUERY_RETRY_COUNT) { attempt ->
            val result = queryDocumentChildrenUncached(
                context = context,
                baseUri = baseUri,
                parentDocumentId = resolvedParentId,
                maxChildren = null
            ) ?: return@repeat
            val stabilized = documentCache.stabilizeDocumentChildrenRefresh(
                baseUri = baseUri,
                parentDocumentId = resolvedParentId,
                result = result
            )
            documentCache.cacheDocumentChildren(
                baseUri = baseUri,
                parentDocumentId = resolvedParentId,
                children = stabilized.children,
                isComplete = stabilized.isComplete
            )
            if (stabilized.isComplete) {
                return stabilized.children
            }
            if (attempt + 1 < SAF_CHILDREN_QUERY_RETRY_COUNT) {
                SystemClock.sleep(SAF_WRITE_READBACK_DELAYS_MS[attempt + 1])
            }
        }
        return null
    }

    internal fun ensureDocumentSidecarDirectoryForMutation(
        context: Context,
        baseUri: Uri,
        parentDocumentId: String,
        directoryName: String,
        existingChildren: List<DocumentChild>? = null
    ): DocumentChild? {
        val children = existingChildren ?: queryDocumentChildrenForMutation(
            context = context,
            baseUri = baseUri,
            parentDocumentId = parentDocumentId
        ) ?: return null
        val knownChildren = (children + documentCache.cachedDocumentChildren(baseUri, parentDocumentId))
            .distinctBy(DocumentChild::uri)
        findExactManagedSidecarDirectory(knownChildren, directoryName)?.let { return it }
        val refreshedChildren = queryDocumentChildrenForMutation(
            context = context,
            baseUri = baseUri,
            parentDocumentId = parentDocumentId
        ) ?: return null
        val refreshedKnownChildren = (
            refreshedChildren + documentCache.cachedDocumentChildren(baseUri, parentDocumentId)
            ).distinctBy(DocumentChild::uri)
        findExactManagedSidecarDirectory(refreshedKnownChildren, directoryName)?.let { return it }
        findCanonicalExternalStorageChildForMutation(
            context = context,
            baseUri = baseUri,
            parentDocumentId = parentDocumentId,
            displayName = directoryName,
            isDirectory = true
        )?.let { canonical ->
            documentCache.rememberDocumentChild(baseUri, parentDocumentId, canonical)
            return canonical
        }
        val parentUri = buildDocumentReferenceUri(baseUri, parentDocumentId)
        NPLogger.d(
            LOCAL_MEDIA_TAG,
            "create local SAF sidecar directory: name=$directoryName, parent=$parentDocumentId, " +
                "knownCount=${refreshedKnownChildren.size}"
        )
        val createdUri = try {
            DocumentsContract.createDocument(
                context.contentResolver,
                parentUri,
                DocumentsContract.Document.MIME_TYPE_DIR,
                directoryName
            )
        } catch (error: SecurityException) {
            throw error
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            NPLogger.w(LOCAL_MEDIA_TAG, "create sidecar directory failed for $parentUri: ${error.message}")
            null
        } ?: return null
        // DocumentsProvider 可能在 createDocument 返回后延迟刷新 children 查询。
        // 返回 URI 已经是 provider 确认的目标，优先使用它避免误判为创建失败。
        val resolved = documentChildFromCreatedUri(
            context = context,
            uri = createdUri,
            isDirectory = true
        )
            ?: queryDocumentChildrenForMutation(
                context = context,
                baseUri = baseUri,
                parentDocumentId = parentDocumentId
            ).orEmpty().let { children ->
                findExactManagedSidecarDirectory(children, directoryName)
            }
            ?: return null
        documentCache.rememberDocumentChild(baseUri, parentDocumentId, resolved)
        return resolved
    }

    internal fun createDocumentSidecarForMutation(
        context: Context,
        baseUri: Uri,
        parentDocumentId: String,
        mimeType: String,
        displayName: String,
        existingChildren: List<DocumentChild>? = null
    ): DocumentChild? {
        val currentChildren = existingChildren ?: queryDocumentChildrenForMutation(
            context = context,
            baseUri = baseUri,
            parentDocumentId = parentDocumentId
        ) ?: return null
        val knownChildren = (currentChildren + documentCache.cachedDocumentChildren(baseUri, parentDocumentId))
            .distinctBy(DocumentChild::uri)
        findExactDocumentSidecarChild(knownChildren, displayName)?.let { return it }
        val refreshedChildren = queryDocumentChildrenForMutation(
            context = context,
            baseUri = baseUri,
            parentDocumentId = parentDocumentId
        ) ?: return null
        val refreshedKnownChildren = (
            refreshedChildren + documentCache.cachedDocumentChildren(baseUri, parentDocumentId)
            ).distinctBy(DocumentChild::uri)
        findExactDocumentSidecarChild(refreshedKnownChildren, displayName)?.let { return it }
        findCanonicalExternalStorageChildForMutation(
            context = context,
            baseUri = baseUri,
            parentDocumentId = parentDocumentId,
            displayName = displayName,
            isDirectory = false
        )?.let { canonical ->
            documentCache.rememberDocumentChild(baseUri, parentDocumentId, canonical)
            return canonical
        }
        val parentUri = buildDocumentReferenceUri(baseUri, parentDocumentId)
        NPLogger.d(
            LOCAL_MEDIA_TAG,
            "create local SAF sidecar file: name=$displayName, parent=$parentDocumentId, " +
                "knownCount=${refreshedKnownChildren.size}"
        )
        val createdUri = try {
            DocumentsContract.createDocument(
                context.contentResolver,
                parentUri,
                ManagedDownloadTreeNaming.documentCreateMimeType(
                    desiredName = displayName,
                    mimeType = mimeType
                ),
                displayName
            )
        } catch (error: SecurityException) {
            throw error
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            NPLogger.w(LOCAL_MEDIA_TAG, "create sidecar document failed for $parentUri: ${error.message}")
            null
        } ?: return null
        // 同上，先消费 createDocument 的返回值，再把刷新查询作为兼容回退。
        val resolved = documentChildFromCreatedUri(
            context = context,
            uri = createdUri,
            isDirectory = false
        )
            ?.copy(createdByCurrentMutation = true)
            ?: queryDocumentChildrenForMutation(
                context = context,
                baseUri = baseUri,
                parentDocumentId = parentDocumentId
            ).orEmpty().let { children ->
                findExactDocumentSidecarChild(children, displayName)
            }
            ?: return null
        documentCache.rememberDocumentChild(baseUri, parentDocumentId, resolved)
        return resolved
    }

    internal fun queryDocumentChildren(
        context: Context,
        baseUri: Uri,
        parentDocumentId: String?
    ): List<DocumentChild> {
        val resolvedParentId = parentDocumentId?.takeIf { it.isNotBlank() } ?: return emptyList()
        return try {
            run read@{
                val cacheKey = documentParentCacheKey(baseUri, resolvedParentId)
                documentCache.getFreshDocumentChildren(cacheKey)?.let { return@read it }
            val children = queryDocumentChildrenUncached(
                    context = context,
                    baseUri = baseUri,
                    parentDocumentId = resolvedParentId
                ) ?: return@read emptyList()
                val stabilized = documentCache.stabilizeDocumentChildrenRefresh(
                    baseUri = baseUri,
                    parentDocumentId = resolvedParentId,
                    result = children
                )
                documentCache.cacheDocumentChildren(
                    baseUri = baseUri,
                    parentDocumentId = resolvedParentId,
                    children = stabilized.children,
                    isComplete = stabilized.isComplete
                )
                stabilized.children
            }
        } catch (error: SecurityException) {
            documentCache.invalidateSafReadCaches()
            val failure = classifySafReadFailure(
                baseUri = baseUri,
                attemptedDocumentId = resolvedParentId,
                error = error
            )
            NPLogger.w(
                LOCAL_MEDIA_TAG,
                "SAF 只读目录查询失败: kind=${failure::class.simpleName}, " +
                    "base=$baseUri, parent=$resolvedParentId, message=${error.message}"
            )
            emptyList()
        }
    }

    /**
     * MediaStore 不会从音频 URI 暴露同级文件，使用 RELATIVE_PATH 回到已保存的外部存储树
     * 让 scoped storage 变化后仍能找到 Lyrics、Covers 和元数据侧载
     */
    internal fun resolveWritableLocalMediaUri(
        context: Context,
        sourceUri: Uri
    ): Uri? {
        if (!isMediaStoreUri(sourceUri)) return sourceUri
        val contentInfo = queryContentInfo(context, sourceUri)
        val displayName = contentInfo.displayName?.trim()?.takeIf(String::isNotBlank)
            ?: return null
        val navigation = resolveMediaStoreDocumentNavigation(context, sourceUri) ?: return null
        val parentDocumentId = navigation.parentDocumentId ?: return null
        val baseUri = navigation.treeUri ?: navigation.baseUri
        return queryDocumentChildren(context, baseUri, parentDocumentId)
            .firstOrNull { child ->
                !child.isDirectory && child.displayName.equals(displayName, ignoreCase = true)
            }
            ?.uri
            ?.toUri()
            ?.takeIf { isWritableDocumentUri(context, it) }
    }

    internal fun resolveLocalDocumentNavigation(
        context: Context,
        uri: Uri
    ): LocalDocumentNavigation? {
        if (!uri.scheme.equals("content", ignoreCase = true)) return null
        val cacheKey = "generation=${LocalStorageRootGeneration.current()}|$uri"
        documentCache.readFreshNavigationEntry(cacheKey)?.let { return it.navigation }
        val navigation = if (isMediaStoreUri(uri)) {
            resolveMediaStoreDocumentNavigation(context, uri)
        } else {
            val treeDocumentId = try {
                DocumentsContract.getTreeDocumentId(uri)
            } catch (error: SecurityException) {
                throw error
            } catch (_: Exception) {
                null
            }
            val documentId = try {
                DocumentsContract.getDocumentId(uri)
            } catch (error: SecurityException) {
                throw error
            } catch (_: Exception) {
                null
            }
            val treeUri = try {
                val authority = uri.authority
                if (authority == null) {
                    null
                } else {
                    treeDocumentId?.let { DocumentsContract.buildTreeDocumentUri(authority, it) }
                }
            } catch (error: SecurityException) {
                throw error
            } catch (_: Exception) {
                null
            }
            val documentUri = if (treeUri != null && documentId != null) {
                DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
            } else {
                uri
            }
            val providerParentId = findDocumentParentId(context, documentUri)
            LocalDocumentNavigation(
                baseUri = uri,
                treeUri = treeUri,
                parentDocumentId = providerParentId ?: treeDocumentId
            )
        }
        documentCache.rememberNavigation(cacheKey, navigation)
        return navigation
    }

    internal fun resolveMediaStoreDocumentNavigation(
        context: Context,
        sourceUri: Uri
    ): LocalDocumentNavigation? {
        val info = queryContentInfo(context, sourceUri)
        val relativePath = info.relativePath
            ?.trim()
            ?.trim('/')
            ?.takeIf(String::isNotBlank)
            ?: return null
        val volumeId = mediaStoreDocumentVolumeId(sourceUri, info.volumeName) ?: return null
        val treeUri = matchingExternalStorageTree(
            context, relativePath, requireWrite = false, volumeId = volumeId
        ) ?: return null
        val treeDocumentId = try {
            DocumentsContract.getTreeDocumentId(treeUri)
        } catch (error: SecurityException) {
            throw error
        } catch (_: Exception) {
            null
        } ?: return null
        val rootSegments = documentPathSegments(treeDocumentId)
        val relativeSegments = documentPathSegments(relativePath)
        val targetSegments = when {
            rootSegments.isNotEmpty() && relativeSegments.startsWithSegments(rootSegments) -> {
                relativeSegments.drop(rootSegments.size)
            }
            rootSegments.isEmpty() -> relativeSegments
            else -> return null
        }
        var parentDocumentId = treeDocumentId
        targetSegments.forEach { segment ->
            val child = queryDocumentChildren(
                context = context,
                baseUri = treeUri,
                parentDocumentId = parentDocumentId
            ).firstOrNull { it.isDirectory && it.displayName == segment }
                ?: return null
            parentDocumentId = child.documentId
        }
        return LocalDocumentNavigation(
            baseUri = treeUri,
            treeUri = treeUri,
            parentDocumentId = parentDocumentId
        )
    }
}

internal const val LOCAL_MEDIA_TAG = "LocalMediaSupport"

internal fun List<String>.startsWithSegments(prefix: List<String>): Boolean {
    return size >= prefix.size && prefix.indices.all { index -> this[index] == prefix[index] }
}

internal fun documentChildFromUri(
    context: Context,
    uri: Uri,
    isDirectory: Boolean
): DocumentChild? {
    val documentId = try {
        DocumentsContract.getDocumentId(uri)
    } catch (error: SecurityException) {
        throw error
    } catch (_: Exception) {
        null
    }?.takeIf(String::isNotBlank) ?: return null
    val document = try {
        DocumentFile.fromSingleUri(context, uri)
    } catch (error: SecurityException) {
        throw error
    } catch (_: Exception) {
        null
    }
    val actualName = try {
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
        }
    } catch (error: SecurityException) {
        throw error
    } catch (_: Exception) {
        null
    } ?: document?.name ?: return null
    return DocumentChild(
        documentId = documentId,
        displayName = actualName,
        isDirectory = document?.isDirectory ?: isDirectory,
        uri = uri.toString()
    )
}

internal fun documentChildFromCreatedUri(
    context: Context,
    uri: Uri,
    isDirectory: Boolean
): DocumentChild? {
    // createDocument 返回的 URI 可能对应 provider 改写后的名字, 立即查询实际条目
    return documentChildFromUri(
        context = context,
        uri = uri,
        isDirectory = isDirectory
    )
}

internal fun findCanonicalExternalStorageChildForMutation(
    context: Context,
    baseUri: Uri,
    parentDocumentId: String,
    displayName: String,
    isDirectory: Boolean
): DocumentChild? {
    // documentId 是 Provider 的 opaque 身份, 不能从父 ID 和文件名反推
    return null
}

internal fun classifySafReadFailure(
    baseUri: Uri,
    attemptedDocumentId: String,
    error: SecurityException
): SafAccessResult<Nothing> {
    val treeUri = if (DocumentsContract.isTreeUri(baseUri)) {
        baseUri
    } else {
        runCatching {
            DocumentsContract.buildTreeDocumentUri(
                baseUri.authority ?: return@runCatching baseUri,
                attemptedDocumentId
            )
        }.getOrDefault(baseUri)
    }
    val message = error.message.orEmpty()
    return if (message.contains("not a descendant", ignoreCase = true)) {
        SafAccessResult.OutOfScope(treeUri, attemptedDocumentId, error)
    } else {
        SafAccessResult.PermissionLost(treeUri, error)
    }
}

internal fun queryDocumentChildrenUncached(
    context: Context,
    baseUri: Uri,
    parentDocumentId: String?,
    maxChildren: Int? = DOCUMENT_CHILDREN_CACHE_MAX_CHILDREN
): DocumentChildrenQueryResult? {
    val queriedChildren = queryDocumentChildrenDirect(
        context = context,
        baseUri = baseUri,
        parentDocumentId = parentDocumentId,
        maxChildren = maxChildren
    )
    if (queriedChildren != null) return queriedChildren
    val resolvedParentId = parentDocumentId?.takeIf(String::isNotBlank) ?: return null
    return DocumentChildrenQueryResult(
        children = listDocumentChildrenWithDocumentFile(
            context = context,
            baseUri = baseUri,
            parentDocumentId = resolvedParentId,
            maxChildren = maxChildren
        ),
        isComplete = false
    )
}

internal fun queryDocumentChildrenDirect(
    context: Context,
    baseUri: Uri,
    parentDocumentId: String?,
    maxChildren: Int? = DOCUMENT_CHILDREN_CACHE_MAX_CHILDREN
): DocumentChildrenQueryResult? {
    val resolvedParentId = parentDocumentId?.takeIf(String::isNotBlank) ?: return null
    val childrenUri = try {
        if (DocumentsContract.isTreeUri(baseUri)) {
            DocumentsContract.buildChildDocumentsUriUsingTree(baseUri, resolvedParentId)
        } else {
            DocumentsContract.buildChildDocumentsUri(
                baseUri.authority ?: return null,
                resolvedParentId
            )
        }
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: SecurityException) {
        throw error
    } catch (error: Exception) {
        NPLogger.w(LOCAL_MEDIA_TAG, "build document children uri failed for $baseUri: ${error.message}")
        null
    } ?: return null
    val queriedChildren = try {
        context.contentResolver.query(
            childrenUri,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            ),
            null,
            null,
            null
        )?.use { cursor ->
            val idIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            if (idIndex < 0 || nameIndex < 0 || mimeIndex < 0) {
                return@use null
            }
            var truncated = false
            var malformedRows = false
            val children = buildList {
                while (cursor.moveToNext()) {
                    if (hasReachedDocumentChildrenQueryLimit(size, maxChildren)) {
                        // 巨型目录只保留有界预览，后续按需路径仍可继续查询
                        truncated = true
                        break
                    }
                    val childId = cursor.getString(idIndex)
                    val childName = cursor.getString(nameIndex)
                    if (childId.isNullOrBlank() || childName.isNullOrBlank()) {
                        malformedRows = true
                        continue
                    }
                    val mimeType = cursor.getString(mimeIndex).orEmpty()
                    if (mimeType.isBlank()) malformedRows = true
                    val child = DocumentChild(
                        documentId = childId,
                        displayName = childName,
                        isDirectory = mimeType == DocumentsContract.Document.MIME_TYPE_DIR,
                        uri = buildDocumentReferenceUri(baseUri, childId).toString()
                    )
                    add(child)
                }
            }
            val extras = cursor.extras
            val loading = extras?.getBoolean(DocumentsContract.EXTRA_LOADING, false) == true
            val providerError = extras?.getString(DocumentsContract.EXTRA_ERROR)
            DocumentChildrenQueryResult(
                children = children,
                isComplete = !loading && providerError.isNullOrBlank() && !truncated && !malformedRows
            )
        }
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: SecurityException) {
        throw error
    } catch (error: Exception) {
        NPLogger.w(LOCAL_MEDIA_TAG, "query document children failed for $baseUri: ${error.message}")
        null
    }
    return queriedChildren
}

internal fun mergeDocumentChildren(
    previous: Collection<DocumentChild>,
    refreshed: Collection<DocumentChild>
): List<DocumentChild> {
    val childrenByUri = LinkedHashMap<String, DocumentChild>()
    previous.forEach { child -> childrenByUri[child.uri] = child }
    refreshed.forEach { child -> childrenByUri[child.uri] = child }
    return childrenByUri.values.toList()
}

internal fun listDocumentChildrenWithDocumentFile(
    context: Context,
    baseUri: Uri,
    parentDocumentId: String,
    maxChildren: Int? = DOCUMENT_CHILDREN_CACHE_MAX_CHILDREN
): List<DocumentChild> {
    val parentUri = try {
        buildDocumentReferenceUri(baseUri, parentDocumentId)
    } catch (error: SecurityException) {
        throw error
    } catch (_: Exception) {
        null
    } ?: return emptyList()
    val parent = try {
        // buildDocumentReferenceUri 返回子文档 ID 对应的文档 URI
        // 某些 Provider 对这个 URI 调用 fromTreeUri 会错误探测父路径
        if (DocumentsContract.isTreeUri(parentUri)) {
            DocumentFile.fromTreeUri(context, parentUri)
        } else {
            DocumentFile.fromSingleUri(context, parentUri)
        }
    } catch (error: SecurityException) {
        throw error
    } catch (_: Exception) {
        null
    } ?: return emptyList()
    return try {
        val children = parent.listFiles().asSequence().let { sequence ->
            maxChildren?.let(sequence::take) ?: sequence
        }
        children.mapNotNull { child ->
            val name = child.name?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            val documentId = try {
                DocumentsContract.getDocumentId(child.uri)
            } catch (error: SecurityException) {
                throw error
            } catch (_: Exception) {
                null
            }?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            DocumentChild(
                documentId = documentId,
                displayName = name,
                isDirectory = child.isDirectory,
                uri = child.uri.toString()
            )
        }.toList()
    } catch (error: SecurityException) {
        throw error
    } catch (error: Exception) {
        NPLogger.fallback(LOCAL_MEDIA_TAG, "无法列出目录内容，按空目录处理: parent=$parentUri", error)
        emptyList()
    }
}

internal fun hasReachedDocumentChildrenQueryLimit(
    currentSize: Int,
    maxChildren: Int?
): Boolean = maxChildren != null && currentSize >= maxChildren

internal fun buildDocumentReferenceUri(baseUri: Uri, documentId: String): Uri {
    return if (DocumentsContract.isTreeUri(baseUri)) {
        DocumentsContract.buildDocumentUriUsingTree(baseUri, documentId)
    } else {
        DocumentsContract.buildDocumentUri(
            baseUri.authority ?: error("Document URI has no authority: $baseUri"),
            documentId
        )
    }
}

internal fun buildExternalStorageDocumentIdImpl(
    parentDocumentId: String,
    displayName: String
): String? {
    if (parentDocumentId.isBlank() || displayName.isBlank()) return null
    if (displayName.contains('/') || displayName.contains('\\')) return null
    return "${parentDocumentId.trimEnd('/')}/$displayName"
}

internal fun isWritableDocumentUri(context: Context, uri: Uri): Boolean {
    return try {
        context.contentResolver.openFileDescriptor(uri, "rw")?.use { true } == true
    } catch (error: SecurityException) {
        throw error
    } catch (error: Exception) {
        NPLogger.fallback(LOCAL_MEDIA_TAG, "文档不可写: uri=$uri", error)
        false
    }
}

internal fun hasCompanionTree(context: Context, relativePath: String, volumeId: String?): Boolean {
    // 卷未知时只判断是否可能已有伴随文件，不返回其它卷上的同名目录用于读写
    return matchingExternalStorageTree(context, relativePath, requireWrite = true, volumeId = volumeId) != null
}

/** 只读授权可用于查找伴随文件，写入时需要排除 */
private fun matchingExternalStorageTree(
    context: Context,
    relativePath: String,
    requireWrite: Boolean,
    volumeId: String?
): Uri? {
    val persisted = context.contentResolver.persistedUriPermissions
    val candidates = buildList {
        persisted.filter { it.isReadPermission && it.isWritePermission }.forEach { add(it.uri) }
        if (!requireWrite) {
            persisted.filter { it.isReadPermission && !it.isWritePermission }.forEach { add(it.uri) }
        }
        // 已配置的下载目录即使暂时失去授权，也不能绕过伴随文件的写入校验
        LocalMediaHostAccess.downloads.configuredDirectoryUri()
            ?.let { runCatching { it.toUri() }.getOrNull() }
            ?.let(::add)
    }.filter { uri ->
        uri.authority == "com.android.externalstorage.documents" &&
            runCatching { DocumentsContract.isTreeUri(uri) }.getOrDefault(false)
    }.distinctBy(Uri::toString)

    val relativeSegments = documentPathSegments(relativePath)
    return candidates.firstOrNull { treeUri ->
        val treeId = try {
            DocumentsContract.getTreeDocumentId(treeUri)
        } catch (error: SecurityException) {
            throw error
        } catch (_: Exception) {
            null
        }
        if (treeId == null || volumeId != null && !treeId.substringBefore(':').equals(volumeId, ignoreCase = true)) {
            return@firstOrNull false
        }
        val rootSegments = documentPathSegments(treeId)
        rootSegments.isEmpty() || relativeSegments.startsWithSegments(rootSegments)
    }
}

internal fun mediaStoreDocumentVolumeId(uri: Uri, volumeName: String?): String? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
    // 聚合媒体库可能同时包含手机和存储卡上同名的目录
    val volume = uri.pathSegments.firstOrNull().takeUnless { it == MediaStore.VOLUME_EXTERNAL } ?: volumeName
    return when (volume) {
        MediaStore.VOLUME_EXTERNAL_PRIMARY -> "primary"
        MediaStore.VOLUME_EXTERNAL -> null
        else -> volume?.takeIf(String::isNotBlank)
    }
}

internal fun documentPathSegments(value: String?): List<String> {
    val decoded = Uri.decode(value.orEmpty())
    val path = decoded.substringAfter(':', decoded)
    return path.split('/').filter(String::isNotBlank)
}

/**
 * MediaStore 条目的文档 ID 是 `audio:21` 这类媒体库编号，与授权文件夹里的 SAF 子项不可比；
 * 它在文件夹中的镜像由父目录与文件名唯一确定，仍按精确文档 ID 匹配
 */
internal fun resolveSidecarSourceDocumentId(
    sourceUri: Uri,
    parentDocumentId: String,
    displayName: String
): String? {
    if (isMediaStoreUri(sourceUri)) return buildExternalStorageDocumentIdImpl(parentDocumentId, displayName)
    return try {
        DocumentsContract.getDocumentId(sourceUri)
    } catch (error: SecurityException) {
        throw error
    } catch (_: Exception) {
        null
    }
}

internal fun documentChildrenContainSource(
    parentChildren: Collection<DocumentChild>,
    sourceUri: Uri,
    displayName: String,
    parentDocumentId: String
): Boolean {
    val sourceDocumentId = resolveSidecarSourceDocumentId(sourceUri, parentDocumentId, displayName)
    val containsSource = containsExactDocumentSource(
        documentIds = parentChildren
            .filterNot(DocumentChild::isDirectory)
            .map(DocumentChild::documentId),
        sourceDocumentId = sourceDocumentId
    )
    if (!containsSource) {
        NPLogger.w(
            LOCAL_MEDIA_TAG,
            "SAF 子项枚举未包含当前音频，拒绝创建侧载: " +
                "source=$sourceUri, parent=$parentDocumentId, name=$displayName"
        )
    }
    return containsSource
}

internal fun findDocumentParentId(context: Context, documentUri: Uri): String? {
    if (isMediaStoreUri(documentUri)) return null
    return try {
        DocumentsContract.findDocumentPath(context.contentResolver, documentUri)
            ?.path
            ?.dropLast(1)
            ?.lastOrNull()
            ?.takeIf(String::isNotBlank)
    } catch (error: SecurityException) {
        throw error
    } catch (_: Exception) {
        null
    }
}


internal fun documentParentCacheKey(baseUri: Uri, parentDocumentId: String): String {
    val treeDocumentId = try {
        DocumentsContract.getTreeDocumentId(baseUri)
    } catch (error: SecurityException) {
        throw error
    } catch (_: Exception) {
        null
    }?.takeIf(String::isNotBlank)
    val scope = treeDocumentId ?: baseUri.toString()
    return "generation=${LocalStorageRootGeneration.current()}|" +
        "${baseUri.authority.orEmpty()}|$scope|$parentDocumentId"
}
