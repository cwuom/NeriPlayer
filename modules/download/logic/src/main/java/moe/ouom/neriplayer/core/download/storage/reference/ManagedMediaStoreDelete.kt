package moe.ouom.neriplayer.core.download.storage.reference

import android.content.ContentProviderOperation
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.common.logging.NPLogger

/** 系统提供映射和原 URI 的授权，删除后仍以 SAF 物理状态为准 */
object ManagedMediaStoreDelete {
    fun deleteConfirmed(context: Context, documents: List<Uri>): Set<Uri> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptySet()
        val startedAt = System.nanoTime()
        val targets = documents.mapNotNull { prepare(context, it) }
        if (targets.isEmpty()) return emptySet()
        val preparedAt = System.nanoTime()
        var deletedAt = preparedAt
        val operations = ArrayList<ContentProviderOperation>(targets.size)
        targets.forEach { target ->
            operations += ContentProviderOperation.newDelete(target.media)
                // 目录或文件名改变后不再删除这个 MediaStore 行
                .withSelection("${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=?",
                    arrayOf(target.name, target.relativePath))
                .withExceptionAllowed(true)
                .build()
        }
        val confirmed = deleteAndConfirmDocuments(
            targets = targets,
            delete = {
                try {
                    context.contentResolver.applyBatch(MediaStore.AUTHORITY, operations)
                } finally {
                    deletedAt = System.nanoTime()
                }
            },
            inspect = { target ->
                ManagedDownloadReferenceIo.inspect(context, target.document)
            }
        ).mapTo(linkedSetOf()) { it.document }
        NPLogger.d("ManagedMediaStoreDelete", "requested=${documents.size}, mapped=${targets.size}, " +
            "confirmed=${confirmed.size}, prepareMs=${(preparedAt - startedAt) / 1_000_000}, " +
            "deleteMs=${(deletedAt - preparedAt) / 1_000_000}, " +
            "confirmMs=${(System.nanoTime() - deletedAt) / 1_000_000}")
        return confirmed
    }

    /** 只读：把 SAF 文档对应到媒体库里的行，对应不上（未索引、非系统存储、系统太旧）返回 null */
    fun mapDocument(context: Context, document: Uri): Target? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return prepare(context, document)
    }

    /**
     * 一次 Provider 调用删掉一批文件，每个文件都带上"名字、目录、大小、修改时间仍和预期一样"的条件，
     * 由媒体库在删除时自己比较；对不上的那个不删。返回删除后确认已经不在的文档
     */
    fun deleteUnchanged(context: Context, expected: List<ExpectedTarget>): Set<Uri> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || expected.isEmpty()) return emptySet()
        val operations = expected.mapTo(ArrayList(expected.size)) { item ->
            ContentProviderOperation.newDelete(item.target.media)
                .withSelection(
                    "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=? AND " +
                        "${MediaStore.MediaColumns.SIZE}=? AND ${MediaStore.MediaColumns.DATE_MODIFIED}=?",
                    arrayOf(
                        item.target.name,
                        item.target.relativePath,
                        item.sizeBytes.toString(),
                        (item.lastModifiedMs / 1000L).toString()
                    )
                )
                .withExceptionAllowed(true)
                .build()
        }
        val startedAt = System.nanoTime()
        var deletedAt = startedAt
        val confirmed = deleteAndConfirmDocuments(
            targets = expected,
            delete = {
                try {
                    context.contentResolver.applyBatch(MediaStore.AUTHORITY, operations)
                } finally {
                    deletedAt = System.nanoTime()
                }
            },
            inspect = { item -> ManagedDownloadReferenceIo.inspect(context, item.target.document) }
        ).mapTo(linkedSetOf()) { it.target.document }
        NPLogger.d("ManagedMediaStoreDelete", "guarded requested=${expected.size}, confirmed=${confirmed.size}, " +
            "deleteMs=${(deletedAt - startedAt) / 1_000_000}, confirmMs=${(System.nanoTime() - deletedAt) / 1_000_000}")
        return confirmed
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun prepare(context: Context, document: Uri): Target? {
        if (document.authority != "com.android.externalstorage.documents") return null
        return try {
            val name = context.contentResolver.query(document, arrayOf(
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            ), null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst() ||
                    cursor.getString(1) == DocumentsContract.Document.MIME_TYPE_DIR
                ) return null
                cursor.getString(0)
            } ?: return null
            val media = MediaStore.getMediaUri(context, document) ?: return null
            if (media.scheme != "content" || media.authority != MediaStore.AUTHORITY) return null
            resolveMappedTarget(context, document, media, name)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // 未索引、权限不足或不支持转换的文档继续使用 DocumentsProvider
            null
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    fun resolveMappedTarget(context: Context, document: Uri, media: Uri, name: String): Target? {
        return try {
            val target = context.contentResolver.query(media, arrayOf(
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.RELATIVE_PATH
            ), null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst() || cursor.getString(0) != name || cursor.isNull(1)) return null
                Target(document, media, name, cursor.getString(1))
            } ?: return null
            // 行 ID 会跨目录移动，读取行属性后再核对其仍对应原 SAF 文档
            val currentDocument = MediaStore.getDocumentUri(context, media) ?: return null
            target.takeIf {
                currentDocument.authority == document.authority &&
                    DocumentsContract.getDocumentId(currentDocument) == DocumentsContract.getDocumentId(document)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
    }

    data class Target(val document: Uri, val media: Uri, val name: String, val relativePath: String)

    data class ExpectedTarget(val target: Target, val sizeBytes: Long, val lastModifiedMs: Long)
}

fun <T> deleteAndConfirmDocuments(
    targets: Collection<T>,
    delete: () -> Unit,
    inspect: (T) -> ManagedDownloadReferenceIo.AccessResult
): Set<T> {
    try {
        delete()
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        NPLogger.fallback("ManagedMediaStoreDelete", "媒体库批量删除失败，逐项核对: count=${targets.size}", error)
        // Provider 可能已完成部分操作，逐项核对后再走原来的删除路径
    }
    return targets.filterTo(linkedSetOf()) { target ->
        try {
            inspect(target) == ManagedDownloadReferenceIo.AccessResult.Missing
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            false
        }
    }
}
