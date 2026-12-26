package moe.ouom.neriplayer.core.download.storage.backend

import android.content.ContentResolver
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import java.io.FileNotFoundException
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.storage.reference.ManagedDownloadReferenceIo

/**
 * SAF 改名的统一入口
 *
 * 安卓 9 的系统文件提供方管着内部存储和 SD 卡，它先把文件改好名，再用旧名字查一次文件，
 * 查不到就抛 FileNotFoundException；应用看不见的 U 盘没有旧路径可查，会在通知媒体扫描时抛空指针。
 * 两种情况下文件都已经是新名字，调用方却以为失败。安卓 10 起没有这个问题
 *
 * 所以改名前先记下原文件的大小、时间和系统会用的新名字，报错后全部对得上才当作成功，
 * 分不清时照旧当作失败
 */
internal object SafDocumentRename {
    private const val TAG = "SafDocumentRename"
    private const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"
    private const val MAX_FILE_NAME_BYTES = 255

    // 与 FileUtils.buildUniqueFile 一致：重名时最多编到 (32)
    private const val MAX_NAME_NUMBER = 32
    private const val INVALID_NAME_CHARS = "\"*/:<>?\\|\u007f"

    private val renameLock = Any()

    @Throws(FileNotFoundException::class)
    fun rename(resolver: ContentResolver, documentUri: Uri, displayName: String): Uri? {
        if (
            Build.VERSION.SDK_INT != Build.VERSION_CODES.P ||
            documentUri.authority != EXTERNAL_STORAGE_AUTHORITY
        ) {
            return DocumentsContract.renameDocument(resolver, documentUri, displayName)
        }
        // 推算新名字和改名之间不能插进另一次改名，否则会认错文件
        return synchronized(renameLock) { renameAndConfirm(resolver, documentUri, displayName) }
    }

    private fun renameAndConfirm(resolver: ContentResolver, documentUri: Uri, displayName: String): Uri? {
        // 系统会先把这种名字改掉再移动文件，之后谁也找不到它，不如不动
        check(isKeptBySystem(displayName)) { "Android 9 would store another name than $displayName" }
        val source = lookUp(resolver, documentUri) as? Lookup.Present
            ?: return DocumentsContract.renameDocument(resolver, documentUri, displayName)
        val expected = predictTarget(resolver, documentUri, displayName)
        return try {
            DocumentsContract.renameDocument(resolver, documentUri, displayName)
        } catch (error: Exception) {
            val thrownAfterRename = error is FileNotFoundException || error is NullPointerException
            if (!thrownAfterRename || expected == null || !isDone(resolver, documentUri, source, expected)) throw error
            NPLogger.d(TAG, "安卓 9 改名已完成但系统报错，按成功处理: $displayName, error=$error")
            expected.target
        }
    }

    private fun isDone(
        resolver: ContentResolver,
        documentUri: Uri,
        source: Lookup.Present,
        expected: ExpectedNames
    ): Boolean = lookUp(resolver, documentUri) == Lookup.Absent &&
        lookUp(resolver, expected.target) == source &&
        expected.next?.let { lookUp(resolver, it) == Lookup.Absent } != false &&
        expected.taken.none { lookUp(resolver, it) == Lookup.Absent }

    /**
     * 目标名在改名的一瞬间被别人占走，系统会改用 [next]；[taken] 里的名字恰好空出来，系统会用那一个。
     * 出现这两种情况就分不清哪个是自己的文件
     */
    private class ExpectedNames(val target: Uri, val next: Uri?, val taken: List<Uri>)

    /** 系统会把文件改成哪个名字：同名已被占用时依次试 (1)、(2)…；推算不出来时返回空 */
    private fun predictTarget(resolver: ContentResolver, documentUri: Uri, displayName: String): ExpectedNames? {
        val sourceId = DocumentsContract.getDocumentId(documentUri)
        val parentId = sourceId.substring(0, maxOf(sourceId.lastIndexOf('/'), sourceId.indexOf(':', 1)) + 1)
        if (parentId.isEmpty()) return null
        val extension = displayName.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        val baseName = displayName.substringBeforeLast('.')
        val taken = mutableListOf<Uri>()
        var target: Uri? = null
        for (number in 0..MAX_NAME_NUMBER) {
            val name = if (number == 0) "$baseName$extension" else "$baseName ($number)$extension"
            val candidate = siblingUri(documentUri, parentId + name)
            when (lookUp(resolver, candidate)) {
                Lookup.Absent -> target = target?.let { return ExpectedNames(it, candidate, taken) } ?: candidate
                is Lookup.Present -> taken += candidate
                Lookup.Unknown -> return null
            }
        }
        return target?.let { ExpectedNames(it, next = null, taken) }
    }

    /** 含非法字符或太长的名字会被系统改写 */
    private fun isKeptBySystem(displayName: String): Boolean =
        displayName.isNotEmpty() && displayName != "." && displayName != ".." &&
            displayName.none { it < ' ' || it in INVALID_NAME_CHARS } &&
            displayName.toByteArray(Charsets.UTF_8).size <= MAX_FILE_NAME_BYTES

    private fun siblingUri(documentUri: Uri, documentId: String): Uri =
        if (DocumentsContract.isTreeUri(documentUri)) {
            DocumentsContract.buildDocumentUriUsingTree(documentUri, documentId)
        } else {
            DocumentsContract.buildDocumentUri(documentUri.authority, documentId)
        }

    private sealed interface Lookup {
        data class Present(val sizeBytes: Long, val lastModifiedMs: Long) : Lookup
        data object Absent : Lookup
        data object Unknown : Lookup
    }

    private fun lookUp(resolver: ContentResolver, uri: Uri): Lookup = try {
        resolver.query(uri, LOOKUP_COLUMNS, null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use Lookup.Absent
            fun long(column: String): Long? =
                cursor.getColumnIndex(column).takeIf { it >= 0 && !cursor.isNull(it) }?.let(cursor::getLong)
            val sizeBytes = long(DocumentsContract.Document.COLUMN_SIZE) ?: return@use Lookup.Unknown
            val lastModifiedMs = long(DocumentsContract.Document.COLUMN_LAST_MODIFIED) ?: return@use Lookup.Unknown
            Lookup.Present(sizeBytes, lastModifiedMs)
        } ?: Lookup.Unknown
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        // 这里只是辅助核对，权限等问题留给改名本身去报
        if (ManagedDownloadReferenceIo.isMissingDocumentFailure(error)) Lookup.Absent else Lookup.Unknown
    }

    private val LOOKUP_COLUMNS = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_SIZE,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED
    )
}
