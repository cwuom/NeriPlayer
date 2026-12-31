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
    val isPlaybackOnly: Boolean = false
) {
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

        /** 旧行消失或被另一首歌占用时，只为播放恢复原文件，不授权回写 */
        fun recoverReindexedMediaStoreItem(
            context: Context,
            song: SongItem,
            itemReadable: Boolean
        ): ResolvedLocalMediaSource? {
            val item = song.mediaUri?.takeIf(::isMediaStoreAudioReference) ?: return null
            val reference = song.localFilePath ?: return null
            val file = absoluteLocalFile(reference) ?: return null
            val recovered = try {
                reindexedReference(context, item, file, reference, itemReadable)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                null
            } ?: return null
            return ResolvedLocalMediaSource(recovered, item, song, isPlaybackOnly = true)
        }

        private fun absoluteLocalFile(reference: String): File? {
            if (!reference.startsWith('/') && !reference.toUri().authority.isNullOrEmpty()) return null
            return directFile(reference)?.takeIf { it.isAbsolute }
        }

        private fun reindexedReference(
            context: Context,
            item: String,
            file: File,
            reference: String,
            itemReadable: Boolean
        ): String? {
            val row = context.contentResolver.query(item.toUri(), arrayOf("_data"), null, null, null)
                ?: return null
            val current = row.use {
                if (it.count == 0) null else singleMediaStoreFile(it) ?: return null
            }
            if (current == null) {
                if (itemReadable) return null
                return if (isReadableLocalFile(file)) reference else replacementRow(context, item, file)
            }
            if (current == file) return null
            return resolveReusedRow(context, item, file, reference)
        }

        private fun resolveReusedRow(context: Context, item: String, file: File, reference: String): String? {
            val replacement = replacementRow(context, item, file) ?: return null
            return if (isReadableLocalFile(file)) reference else replacement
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
