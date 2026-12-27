package moe.ouom.neriplayer.core.download.storage.tree.query

import android.content.Context
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.storage.tree.cache.QueriedTreeChild
import java.io.IOException
import java.util.concurrent.TimeoutException

private const val TAG = "ManagedDownloadTreeQuery"
private const val SLOW_QUERY_MS = 3_000L

internal object ManagedDownloadTreeChildQuery {
    private val queryRunner = BoundedStorageQueryRunner<QueryResult>()
    internal enum class State {
        COMPLETE,
        LOADING,
        PROVIDER_ERROR,
        FAILED
    }

    internal data class QueryResult(
        val children: List<QueriedTreeChild>,
        val state: State,
        val failure: Throwable? = null,
        val hasUnidentifiedChildren: Boolean = false
    ) {
        val isComplete: Boolean
            get() = state == State.COMPLETE
    }

    fun queryChildren(
        context: Context,
        parent: DocumentFile,
        onQueryFailure: (Throwable) -> Unit
    ): List<QueriedTreeChild> = queryChildrenWithStatus(
        context = context,
        parent = parent,
        onQueryFailure = onQueryFailure
    ).children

    fun queryChildrenWithStatus(
        context: Context,
        parent: DocumentFile,
        onQueryFailure: (Throwable) -> Unit
    ): QueryResult {
        val startedAtNanos = System.nanoTime()
        val result = queryRunner.query(parent.uri.toString()) {
            queryChildrenBlocking(context, parent)
        } ?: QueryResult(
            children = emptyList(),
            state = State.FAILED,
            failure = TimeoutException("DocumentsProvider query unavailable within bounded wait")
        )
        val elapsedMs = (System.nanoTime() - startedAtNanos) / 1_000_000L
        if (!result.isComplete || elapsedMs >= SLOW_QUERY_MS) {
            NPLogger.d(
                TAG,
                "SAF 目录枚举不完整或过慢: parent=${parent.uri}, state=${result.state}, " +
                    "children=${result.children.size}, elapsedMs=$elapsedMs"
            )
        }
        result.failure?.let(onQueryFailure)
        return result
    }

    /** 在调用线程查询，不与进行中的查询合并，也不会因等待上限或查询池占满而返回空结果 */
    fun queryChildrenNow(context: Context, parent: DocumentFile): QueryResult =
        queryChildrenBlocking(context, parent)

    /** 不搭正在进行的整库扫描的车，免得拿到它更早列出的内容；同样有等待上限，等不到时返回 null */
    fun queryChildrenApart(context: Context, parent: DocumentFile): QueryResult? =
        queryRunner.query("apart:${parent.uri}") { queryChildrenBlocking(context, parent) }

    private fun queryChildrenBlocking(context: Context, parent: DocumentFile): QueryResult {
        val parentUri = parent.uri
        val documentId = try {
            DocumentsContract.getDocumentId(parentUri)
        } catch (error: SecurityException) {
            throw error
        } catch (_: Exception) {
            null
        } ?: return QueryResult(
            children = listChildrenWithDocumentFile(parent),
            state = State.FAILED
        )

        val childrenUri = try {
            DocumentsContract.buildChildDocumentsUriUsingTree(parentUri, documentId)
        } catch (error: IllegalArgumentException) {
            NPLogger.fallback(TAG, "SAF 子文档地址无法构造，改用 DocumentFile 枚举", error)
            return QueryResult(
                children = listChildrenWithDocumentFile(parent),
                state = State.FAILED
            )
        }
        return try {
            val cursor = context.contentResolver.query(
                childrenUri,
                CHILD_PROJECTION,
                null,
                null,
                null
            ) ?: throw IOException("DocumentsProvider returned null cursor for $childrenUri")
            val queryResult = cursor.use { cursor ->
                val idIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeTypeIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                val modifiedIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                if (idIndex < 0 || nameIndex < 0 || mimeTypeIndex < 0) {
                    throw UnsupportedOperationException("DocumentsProvider omitted required child columns")
                }
                var hasUnidentifiedChildren = false
                val children = buildList {
                    while (cursor.moveToNext()) {
                        val childDocumentId = cursor.getString(idIndex)
                        val childName = cursor.getString(nameIndex)
                        val childMimeType = cursor.getString(mimeTypeIndex).orEmpty()
                        val isIdentified = !childDocumentId.isNullOrBlank() && !childName.isNullOrBlank() && childMimeType.isNotBlank()
                        if (!isIdentified) hasUnidentifiedChildren = true
                        if (childDocumentId == null || childName == null) continue
                        val childUri = DocumentsContract.buildDocumentUriUsingTree(parentUri, childDocumentId)
                        add(
                            QueriedTreeChild(
                                name = childName,
                                documentUri = childUri,
                                sizeBytes = if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                                    cursor.getLong(sizeIndex)
                                } else {
                                    null
                                },
                                lastModifiedMs = if (modifiedIndex >= 0 && !cursor.isNull(modifiedIndex)) {
                                    cursor.getLong(modifiedIndex)
                                } else {
                                    0L
                                },
                                isDirectory = childMimeType == DocumentsContract.Document.MIME_TYPE_DIR,
                                isIdentified = isIdentified
                            )
                        )
                    }
                }
                val extras = cursor.extras
                val providerError = extras?.getString(DocumentsContract.EXTRA_ERROR)
                val loading = extras?.getBoolean(DocumentsContract.EXTRA_LOADING, false) == true
                if (!providerError.isNullOrBlank()) NPLogger.w(TAG, "DocumentsProvider 报告目录错误: $providerError")
                QueryResult(
                    children = children,
                    hasUnidentifiedChildren = hasUnidentifiedChildren,
                    state = when {
                        loading -> State.LOADING
                        !providerError.isNullOrBlank() -> State.PROVIDER_ERROR
                        else -> State.COMPLETE
                    }
                )
            }
            queryResult
        } catch (error: SecurityException) {
            throw error
        } catch (error: Exception) {
            QueryResult(
                // 只有查询能力不兼容才回退，失联 Provider 上继续逐文件 Binder 调用会放大故障
                children = if (error is UnsupportedOperationException || error is IllegalArgumentException) {
                    listChildrenWithDocumentFile(parent)
                } else {
                    emptyList()
                },
                state = State.FAILED,
                failure = error
            )
        }
    }

    private fun listChildrenWithDocumentFile(parent: DocumentFile): List<QueriedTreeChild> {
        val files = try {
            parent.listFiles().toList()
        } catch (error: SecurityException) {
            throw error
        } catch (error: Exception) {
            NPLogger.fallback(TAG, "DocumentFile 枚举目录失败，按空目录处理", error)
            emptyList()
        }
        return files
            .mapNotNull { file ->
                file.name?.let { name ->
                    QueriedTreeChild(
                        name = name,
                        documentUri = file.uri,
                        sizeBytes = file.length(),
                        lastModifiedMs = file.lastModified(),
                        isDirectory = file.isDirectory
                    )
                }
            }
    }

    internal fun isCompleteQuery(loading: Boolean, providerError: String?): Boolean {
        return !loading && providerError.isNullOrBlank()
    }

    private val CHILD_PROJECTION = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
        DocumentsContract.Document.COLUMN_SIZE,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED
    )
}
