package moe.ouom.neriplayer.core.download.storage.backend

import android.Manifest
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import java.io.File
import java.io.FileNotFoundException
import org.robolectric.Robolectric

/**
 * 按安卓 9 的 FileSystemProvider 和 ExternalStorageProvider 写的 SD 卡
 *
 * 改名照抄系统的顺序：先改文件名，再用旧编号查文件，所以每次成功的改名都会抛错
 */
class PieDocumentsProvider : DocumentsProvider() {
    /**
     * 真机上 ContentResolver 总是用 Bundle 查询 DocumentsProvider，Robolectric 却按老格式查询并被拒绝，
     * 这一层只把查询换成真机的格式，其余原样转交
     */
    class ResolverBridge : ContentProvider() {
        val provider = PieDocumentsProvider()

        override fun attachInfo(context: Context, info: ProviderInfo) {
            super.attachInfo(context, info)
            provider.attachInfo(context, info)
        }

        override fun onCreate() = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor? {
            if (provider.queriesDenied) throw SecurityException("Permission Denial: reading $uri")
            return provider.query(uri, projection, null, null)
        }

        override fun call(method: String, arg: String?, extras: Bundle?): Bundle? = provider.call(method, arg, extras)

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? = provider.openFile(uri, mode)

        override fun getType(uri: Uri): String? = provider.getType(uri)

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
            if (provider.deleteDenied != null) provider.checkDeleteAllowed(DocumentsContract.getDocumentId(uri))
            return 0
        }

        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    }

    lateinit var card: File
    var renameFails = false

    /** 安卓 10 起改名后不再查旧名字 */
    var renameWorks = false
    var queriesDenied = false
    var deleteDenied: File? = null
    var hiddenFromDirectQuery: Uri? = null

    /** 应用能否直接看到这张卡，U 盘通常不能 */
    var visible = true
    var beforeRename: () -> Unit = {}
    var beforeQueryDocument: (String) -> Unit = {}
    var beforeCreate: () -> Unit = {}
    var afterListing: () -> Unit = {}
    var afterDelete: (File) -> Unit = {}

    /** 有的提供方列目录时会漏掉某些文件的类型 */
    var withoutType: Set<String> = emptySet()

    val tree: Uri = DocumentsContract.buildTreeDocumentUri(AUTHORITY, "$VOLUME:Music")

    val folder: Uri = DocumentsContract.buildDocumentUriUsingTree(tree, "$VOLUME:Music")

    fun document(path: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, "$VOLUME:Music/$path")

    fun file(path: String) = File(card, "Music/$path")

    override fun onCreate() = true

    override fun queryRoots(projection: Array<out String>?): Cursor = MatrixCursor(projection ?: emptyArray())

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor =
        cursor(projection).also { rows ->
            beforeQueryDocument(documentId)
            if (hiddenFromDirectQuery?.let(DocumentsContract::getDocumentId) != documentId) {
                rows.add(documentId, fileOf(documentId))
            }
        }

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>?,
        sortOrder: String?
    ): Cursor = cursor(projection).also { rows ->
        fileOf(parentDocumentId).listFiles().orEmpty().forEach { rows.add(idOf(it), it) }
        afterListing()
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean = try {
        fileOf(documentId).canonicalFile.startsWith(fileOf(parentDocumentId).canonicalFile)
    } catch (error: FileNotFoundException) {
        throw IllegalArgumentException(
            "Failed to determine if $documentId is child of $parentDocumentId: $error"
        )
    }

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        beforeCreate()
        val file = uniqueFile(fileOf(parentDocumentId), displayName)
        val created = if (mimeType == Document.MIME_TYPE_DIR) file.mkdir() else file.createNewFile()
        check(created) { "Failed to create $file" }
        return idOf(file)
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor =
        ParcelFileDescriptor.open(fileOf(documentId), ParcelFileDescriptor.parseMode(mode))

    private fun checkDeleteAllowed(documentId: String): File {
        val file = fileOf(documentId)
        // 递归删除父目录也不能绕过文件的删除限制
        if (deleteDenied?.startsWith(file) == true) throw SecurityException("Cannot delete $file")
        return file
    }

    override fun deleteDocument(documentId: String) {
        val file = checkDeleteAllowed(documentId)
        check(file.deleteRecursively()) { "Failed to delete $file" }
        afterDelete(file)
    }

    override fun renameDocument(documentId: String, displayName: String): String {
        beforeRename()
        val before = fileOf(documentId)
        val after = uniqueFile(before.parentFile!!, displayName)
        if (renameFails) throw FileNotFoundException("Missing file for $documentId at $before")
        check(before.renameTo(after)) { "Failed to rename to $after" }
        if (renameWorks) return idOf(after)
        if (!visible) throw NullPointerException("file")
        fileOf(documentId)
        return idOf(after)
    }

    private fun fileOf(documentId: String): File {
        val file = File(card, documentId.substringAfter(':'))
        if (!file.exists()) throw FileNotFoundException("Missing file for $documentId at $file")
        return file
    }

    private fun idOf(file: File) = "$VOLUME:${file.relativeTo(card).invariantSeparatorsPath}"

    private fun uniqueFile(parent: File, displayName: String): File {
        val extension = displayName.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        val base = displayName.substringBeforeLast('.')
        val taken = parent.list().orEmpty().map(String::lowercase)
        return (0..32).asSequence()
            .map { if (it == 0) "$base$extension" else "$base ($it)$extension" }
            .firstOrNull { it.lowercase() !in taken }
            ?.let { File(parent, it) }
            ?: throw FileNotFoundException("Failed to create unique file")
    }

    private fun cursor(projection: Array<out String>?) = MatrixCursor(projection ?: COLUMNS)

    private fun MatrixCursor.add(documentId: String, file: File) {
        newRow().apply {
            add(Document.COLUMN_DOCUMENT_ID, documentId)
            add(Document.COLUMN_DISPLAY_NAME, file.name)
            add(Document.COLUMN_SIZE, file.length())
            add(Document.COLUMN_LAST_MODIFIED, file.lastModified())
            add(
                Document.COLUMN_MIME_TYPE,
                when {
                    file.name in withoutType -> null
                    file.isDirectory -> Document.MIME_TYPE_DIR
                    else -> "application/octet-stream"
                }
            )
            add(
                Document.COLUMN_FLAGS,
                Document.FLAG_SUPPORTS_WRITE or Document.FLAG_SUPPORTS_DELETE or
                    Document.FLAG_SUPPORTS_RENAME or Document.FLAG_DIR_SUPPORTS_CREATE
            )
        }
    }

    companion object {
        const val AUTHORITY = "com.android.externalstorage.documents"
        private const val VOLUME = "0000-0000"
        private val COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_FLAGS
        )

        fun insert(card: File): PieDocumentsProvider {
            File(card, "Music").mkdirs()
            val info = ProviderInfo().apply {
                authority = AUTHORITY
                exported = true
                grantUriPermissions = true
                readPermission = Manifest.permission.MANAGE_DOCUMENTS
                writePermission = Manifest.permission.MANAGE_DOCUMENTS
            }
            return Robolectric.buildContentProvider(ResolverBridge::class.java).create(info).get()
                .provider.also { it.card = card }
        }
    }
}
