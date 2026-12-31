package moe.ouom.neriplayer.data.local.media.source

import android.content.Context
import android.content.UriPermission
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.net.toUri
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.playbackLogReference
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.media.curation.FolderArtworkLocator
import moe.ouom.neriplayer.data.local.media.curation.StorageDocumentPath
import moe.ouom.neriplayer.data.local.media.isReadableLocalFile
import moe.ouom.neriplayer.data.local.media.metadata.canCreateSidecarTemporaryFile
import moe.ouom.neriplayer.data.local.media.preferredLocalMediaReference
import moe.ouom.neriplayer.data.model.SongItem

/** 仅为当前歌曲快照保留已验证的文件来源，不注册可被其他歌曲借用的别名 */
class ResolvedLocalMediaSource private constructor(
    val reference: String,
    private val anchorReference: String,
    private val sourceSong: SongItem,
    private val access: Access = Access.NORMAL
) {
    private enum class Access { NORMAL, PLAYBACK_ONLY, CONFLICT }

    val isPlaybackOnly: Boolean get() = access != Access.NORMAL
    val hasSourceConflict: Boolean get() = access == Access.CONFLICT

    fun anchorFor(song: SongItem, actualReference: String?): String? = anchorReference.takeIf {
        sourceSong == song && reference == actualReference &&
            anchorReference == preferredLocalMediaReference(song.localFilePath, song.mediaUri)
    }

    // 原声明只用于阻止替换，不能证明当前引用属于手动文件
    fun unverifiedDeclaredReferenceFor(song: SongItem, actualReference: String?): String? {
        if (sourceSong != song || reference != actualReference) return null
        return preferredLocalMediaReference(song.localFilePath, song.mediaUri)?.takeIf {
            it != reference && it != anchorReference
        }
    }

    companion object {
        fun direct(song: SongItem, reference: String): ResolvedLocalMediaSource =
            ResolvedLocalMediaSource(reference, reference, song)

        /** 换号只恢复播放，不授权写入；发现地址冲突时不能再退回旧编号 */
        fun resolveMediaStorePlayback(
            context: Context,
            song: SongItem,
            itemReadable: Boolean
        ): ResolvedLocalMediaSource? = resolveMediaStoreSource(context, song) { itemReadable }

        internal fun resolveMediaStoreRead(context: Context, song: SongItem): ResolvedLocalMediaSource? =
            resolveMediaStoreSource(context, song) { item -> canReadDocument(context, item) }

        private fun resolveMediaStoreSource(
            context: Context,
            song: SongItem,
            itemReadable: (String) -> Boolean
        ): ResolvedLocalMediaSource? {
            val item = song.mediaStoreAudioUri() ?: return null
            val reference = song.localFilePath ?: return null
            val file = absoluteLocalFile(reference) ?: return null
            // 有些提供方不返回单条记录的路径，仍可按原路径核对集合中的唯一新编号
            val row = readRow(context, item)
                ?: return verifiedReplacement(context, song, item, file, reference)
            if (row.file == null && itemReadable(item)) return null
            if (row.file == file) return null
            return resolveChangedRow(context, song, item, file, reference, row.file)
        }

        private fun resolveChangedRow(
            context: Context, song: SongItem, item: String, file: File, reference: String, current: File?
        ): ResolvedLocalMediaSource? {
            val readable = isReadableLocalFile(file)
            if (current == null && readable) return ResolvedLocalMediaSource(reference, item, song, Access.PLAYBACK_ONLY)
            verifiedReplacement(context, song, item, file, reference, readable)?.let { return it }
            // 原文件仍能打开时不能把另一个文件当作改名后的它；同一文件的路径别名除外
            if (!readable || !pointsElsewhere(current, file)) return null
            return ResolvedLocalMediaSource(item, item, song, Access.CONFLICT)
        }

        private fun verifiedReplacement(
            context: Context, song: SongItem, item: String, file: File, reference: String, readable: Boolean? = null
        ): ResolvedLocalMediaSource? {
            val replacement = querySafely { replacementRow(context, item, file) } ?: return null
            val source = if (readable ?: isReadableLocalFile(file)) reference else replacement
            return ResolvedLocalMediaSource(source, item, song, Access.PLAYBACK_ONLY)
        }

        private fun pointsElsewhere(current: File?, file: File): Boolean {
            if (current == null) return false
            return runCatching { current.canonicalFile != file.canonicalFile }.getOrDefault(true)
        }

        internal fun absoluteLocalFile(reference: String?): File? {
            if (reference == null) return null
            if (!reference.startsWith('/') && !reference.toUri().authority.isNullOrEmpty()) return null
            return directFile(reference)?.takeIf { it.isAbsolute }
        }

        private class MediaRow(val file: File?)

        private fun readRow(context: Context, item: String): MediaRow? = querySafely {
            context.contentResolver.query(item.toUri(), arrayOf("_data"), null, null, null)?.use {
                if (it.count == 0) MediaRow(null) else singleMediaStoreFile(it)?.let(::MediaRow)
            }
        }

        private fun <T> querySafely(query: () -> T?): T? = try {
            query()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            null
        }

        /** 同一个编号也可能只是改名，只有原路径现在有另一个唯一编号时才认定发生了复用 */
        private fun replacementRow(context: Context, item: String, file: File): String? {
            val collection = item.substringBeforeLast('/').toUri()
            val cursor = context.contentResolver.query(
                collection, arrayOf("_id", "_data"), "_data = ?", arrayOf(file.path), null
            ) ?: return null
            return cursor.use {
                if (!it.moveToFirst() || it.isNull(0) || it.getString(1) != file.path) return null
                val id = it.getLong(0)
                if (id < 0 || id.toString() == item.substringAfterLast('/') || it.moveToNext()) return null
                "$collection/$id"
            }
        }

        fun verifiedReadableDeclaredFile(context: Context, song: SongItem, reference: String): ResolvedLocalMediaSource? {
            val anchor = preferredLocalMediaReference(song.localFilePath, song.mediaUri) ?: return null
            if (reference == anchor) return null
            val file = readableDeclaredDirectFile(song, reference) ?: return null
            val anchorFile = referenceFile(context, anchor) ?: return null
            if (file != anchorFile || hasConflictingDeclaredFile(song, anchorFile)) return null
            return ResolvedLocalMediaSource(reference, anchor, song)
        }

        fun writableSidecarFile(context: Context, song: SongItem): ResolvedLocalMediaSource? {
            val reference = song.localFilePath ?: return null
            val item = song.mediaUri?.takeIf(::isMediaStoreAudioItem) ?: return null
            val file = readableDeclaredDirectFile(song, reference) ?: return null
            val anchor = sidecarAnchor(context, item, reference, file) ?: return null
            return if (canCreateSidecarBeside(file)) ResolvedLocalMediaSource(reference, anchor, song) else null
        }

        private fun isMediaStoreAudioItem(reference: String): Boolean {
            val uri = reference.toUri()
            return uri.scheme == "content" && uri.authority == "media" && isMediaStoreAudioItemPath(uri.pathSegments)
        }

        /** 媒体条目仍可读时必须核实两者指向同一文件，否则沿用播放器的失效引用回退 */
        private fun sidecarAnchor(context: Context, item: String, reference: String, file: File): String? {
            val itemFile = referenceFile(context, item)
            return when {
                itemFile != null -> item.takeIf { itemFile == file }
                canReadDocument(context, item) -> null
                else -> reference
            }
        }

        private fun canCreateSidecarBeside(file: File): Boolean = try {
            canCreateSidecarTemporaryFile(file)
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        }

        fun recoverFromFolderGrant(context: Context, song: SongItem): ResolvedLocalMediaSource? {
            if (!LocalSongSupport.isLocalSong(song, context)) return null
            val anchor = preferredLocalMediaReference(song.localFilePath, song.mediaUri) ?: return null
            val file = referenceFile(context, anchor) ?: return null
            if (hasConflictingDeclaredFile(song, file)) return null
            val path = runCatching { FolderArtworkLocator.storagePathOf(file.canonicalPath) }
                .getOrNull() ?: return null
            val reference = readableGrantedReference(context, song, path) ?: return null
            return ResolvedLocalMediaSource(reference, anchor, song)
        }

        private fun readableGrantedReference(context: Context, song: SongItem, path: StorageDocumentPath): String? {
            val permissions = context.contentResolver.persistedUriPermissions.orEmpty()
            logFolderGrants(song, permissions)
            // 只恢复同一规范路径的树内文档，目录授权本身不能证明另一个音频别名
            return permissions.asSequence()
                .filter { it.isReadPermission }
                .map { it.uri }
                .filter { it.authority == "com.android.externalstorage.documents" }
                .filter { tree ->
                    runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull()
                        ?.let(path::isInside) == true
                }
                .mapNotNull { tree ->
                    runCatching {
                        DocumentsContract.buildDocumentUriUsingTree(tree, path.documentId).toString()
                    }.getOrNull()
                }
                .firstOrNull { canReadDocument(context, it) }
        }

        private fun canReadDocument(context: Context, reference: String): Boolean = runCatching {
            context.contentResolver.openAssetFileDescriptor(reference.toUri(), "r")?.use { true } == true
        }.getOrDefault(false)

        private fun logFolderGrants(song: SongItem, permissions: List<UriPermission>) {
            NPLogger.d(
                "NERI-LocalPlayback",
                "LocalPlaybackTrace stage=folder_grants id=${song.id} count=${permissions.size} " +
                    "grants=${permissions.take(8).map { permission ->
                        "${playbackLogReference(permission.uri.toString())}:read=${permission.isReadPermission}:write=${permission.isWritePermission}"
                    }}"
            )
        }

        fun hasConflictingDeclaredFile(context: Context, song: SongItem): Boolean {
            val anchor = preferredLocalMediaReference(song.localFilePath, song.mediaUri) ?: return false
            val file = referenceFile(context, anchor) ?: return false
            return hasConflictingDeclaredFile(song, file)
        }

        private fun hasConflictingDeclaredFile(song: SongItem, anchorFile: File): Boolean =
            listOf(song.localFilePath, song.mediaUri).mapNotNull(::directFile).any { declared ->
                runCatching { declared.canonicalFile != anchorFile }.getOrDefault(true)
            }

        private fun referenceFile(context: Context, reference: String): File? = runCatching {
            val file = directFile(reference) ?: contentReferenceFile(context, reference.toUri())
            file?.canonicalFile
        }.getOrNull()

        private fun readableDeclaredDirectFile(song: SongItem, reference: String): File? {
            if (reference !in listOf(song.localFilePath, song.mediaUri)) return null
            return runCatching { directFile(reference)?.takeIf(::isReadableLocalFile)?.canonicalFile }.getOrNull()
        }

        private fun contentReferenceFile(context: Context, uri: Uri): File? {
            if (!uri.scheme.equals("content", ignoreCase = true)) return null
            return when (uri.authority) {
                "com.android.externalstorage.documents" -> externalStorageFile(uri)
                "media" -> mediaStoreFile(context, uri)
                else -> null
            }
        }

        internal fun externalStorageFile(uri: Uri): File? {
            val documentId = DocumentsContract.getDocumentId(uri)
            val volume = documentId.substringBefore(':')
            val relative = documentId.substringAfter(':', "").takeIf(String::isNotBlank) ?: return null
            val root = externalStorageRoot(volume) ?: return null
            val file = File(root, relative).canonicalFile
            val path = FolderArtworkLocator.storagePathOf(file.path) ?: return null
            return file.takeIf { path.volumeId.equals(volume, ignoreCase = true) && path.relativePath == relative }
        }

        private fun externalStorageRoot(volume: String): String? = when {
            volume.equals("primary", ignoreCase = true) -> "/storage/emulated/0"
            volume.matches(Regex("[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}")) ->
                "/storage/${volume.uppercase(Locale.ROOT)}"
            else -> null
        }

        private fun mediaStoreFile(context: Context, uri: Uri): File? {
            if (!isMediaStoreAudioItemPath(uri.pathSegments)) return null
            return context.contentResolver.query(uri, arrayOf("_data"), null, null, null)?.use { cursor ->
                singleMediaStoreFile(cursor)
            }
        }

        private fun isMediaStoreAudioItemPath(segments: List<String>): Boolean {
            if (segments.size != 4 || segments[1] != "audio" || segments[2] != "media") return false
            val id = segments[3].toLongOrNull() ?: return false
            return id >= 0 && id.toString() == segments[3]
        }

        private fun singleMediaStoreFile(cursor: Cursor): File? {
            val column = cursor.getColumnIndex("_data")
            if (!cursor.moveToFirst() || column < 0) return null
            val path = cursor.getString(column)?.takeIf { it.startsWith('/') } ?: return null
            return if (cursor.moveToNext()) null else File(path)
        }

        private fun directFile(reference: String?): File? = when {
            reference == null -> null
            reference.startsWith('/') -> File(reference)
            reference.startsWith("file:", ignoreCase = true) ->
                runCatching { reference.toUri().path?.let(::File) }.getOrNull()
            else -> null
        }
    }
}
