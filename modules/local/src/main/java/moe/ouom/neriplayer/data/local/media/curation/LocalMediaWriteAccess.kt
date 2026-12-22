package moe.ouom.neriplayer.data.local.media.curation

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.UriPermission
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.media.document.mediaStoreDocumentVolumeId
import moe.ouom.neriplayer.data.local.media.inspection.queryContentInfo
import moe.ouom.neriplayer.data.local.media.localMediaUri
import moe.ouom.neriplayer.data.local.media.metadata.canCreateSidecarTemporaryFile
import moe.ouom.neriplayer.data.local.media.source.ResolvedLocalMediaSource
import moe.ouom.neriplayer.data.model.SongItem

private const val MEDIA_STORE_AUTHORITY = "media"
private const val TAG = "LocalMediaWriteAccess"

/** 系统单次修改请求最多接受 2000 个条目，留出余量分批申请 */
internal const val MAX_URIS_PER_WRITE_REQUEST = 1_000

/** 批量写入前需要用户完成的授权 */
sealed interface LocalMediaWriteAccessPlan {
    /** 所有文件都已可写 */
    data object Ready : LocalMediaWriteAccessPlan

    /** Android 11 起依次弹出系统修改授权，每个请求最多 [MAX_URIS_PER_WRITE_REQUEST] 首 */
    data class SystemConsent(val requests: List<PendingIntent>, val pendingItems: Int) : LocalMediaWriteAccessPlan

    /**
     * 存储文档以及没有可用媒体授权的路径，需要其所在目录的写权限
     * 跨存储卷或用户选了别的目录时一次覆盖不全，授权后需要重新规划
     */
    data class FolderGrant(
        val suggestedFolder: StorageDocumentPath?,
        val pendingSongs: Int
    ) : LocalMediaWriteAccessPlan

    /** 系统拒绝创建授权请求，继续写入必然整批失败 */
    data class Unavailable(val error: Throwable) : LocalMediaWriteAccessPlan
}

/**
 * Android 10 起修改其他应用创建的媒体文件需要用户授权。批量写入前集中申请，
 * 避免每首歌都因 RecoverableSecurityException 失败
 */
object LocalMediaWriteAccess {
    fun isMediaStoreItem(uri: Uri): Boolean =
        uri.scheme.equals("content", ignoreCase = true) && uri.authority == MEDIA_STORE_AUTHORITY

    /** 单曲的媒体修改授权不包括相邻的歌词、封面和元数据文件 */
    suspend fun planSidecars(context: Context, song: SongItem): LocalMediaWriteAccessPlan =
        withContext(Dispatchers.IO) {
            val source = song.localMediaUri() ?: return@withContext LocalMediaWriteAccessPlan.Ready
            try {
                if (ResolvedLocalMediaSource.writableSidecarFile(context, song) != null) {
                    return@withContext LocalMediaWriteAccessPlan.Ready
                }
                val folder = sidecarFolder(context, source) ?: return@withContext LocalMediaWriteAccessPlan.Ready
                val writable = FolderArtworkLocator.writableExternalStorageDocumentUri(
                    FolderArtworkLocator.documentUriFor(folder),
                    folder,
                    context.contentResolver.persistedUriPermissions.orEmpty()
                )
                if (writable != null) LocalMediaWriteAccessPlan.Ready
                else LocalMediaWriteAccessPlan.FolderGrant(folder, 1)
            } catch (error: IOException) {
                LocalMediaWriteAccessPlan.Unavailable(error)
            } catch (error: SecurityException) {
                LocalMediaWriteAccessPlan.Unavailable(error)
            }
        }

    private fun sidecarFolder(context: Context, source: Uri): StorageDocumentPath? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && isMediaStoreItem(source)) {
            return mediaStoreSidecarFolder(context, source)
        }
        val (file, path) = sharedAudioFileAndPath(source)
            ?: return FolderArtworkLocator.externalStorageDocumentParent(source)
        if (canCreateSidecarTemporaryFile(file)) return null
        return path.copy(relativePath = path.relativePath.substringBeforeLast('/', ""))
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun mediaStoreSidecarFolder(context: Context, source: Uri): StorageDocumentPath? {
        val segments = source.pathSegments
        if (segments.size != 4 || segments[1] != "audio" || segments[2] != "media" ||
            segments[3].toLongOrNull() == null || segments.first() == MediaStore.VOLUME_INTERNAL
        ) return null
        val info = queryContentInfo(context, source)
        val volume = mediaStoreDocumentVolumeId(source, info.volumeName) ?: return null
        val directory = info.relativePath?.trimEnd('/') ?: return null
        if (directory.split('/').any { it.isBlank() || it == "." || it == ".." }) return null
        val volumeId = if (volume == "primary") volume else volume.uppercase(Locale.ROOT)
        return StorageDocumentPath(volumeId, directory)
    }

    suspend fun plan(context: Context, songs: List<SongItem>): LocalMediaWriteAccessPlan =
        withContext(Dispatchers.IO) {
            val permissions by lazy(LazyThreadSafetyMode.NONE) {
                context.contentResolver.persistedUriPermissions.orEmpty()
            }
            val folders = mutableListOf<StorageDocumentPath?>()
            val pending = linkedSetOf<Uri>()
            for (song in songs) {
                ensureActive()
                val source = song.localMediaUri() ?: continue
                val documentFolder = pendingDocumentFolder(source) { permissions }
                if (documentFolder != null) {
                    folders += documentFolder
                    continue
                }
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) continue
                val pathTarget = resolveSharedAudioPathWriteTarget(context, source) { permissions }
                val folderNeedingGrant = pathTarget?.folderNeedingGrant
                if (folderNeedingGrant != null) {
                    folders += folderNeedingGrant
                    continue
                }
                val uri = (pathTarget?.uri ?: source).takeIf(::isMediaStoreItem) ?: continue
                if (hasWriteGrant(context, uri) ||
                    pathTarget == null && FolderArtworkLocator.isInsideWritableTree(context, song)
                ) continue
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    if (pathTarget == null || !isOwnedByApp(context, uri)) pending += uri
                } else if (!isOwnedByApp(context, uri)) {
                    folders += FolderArtworkLocator.storagePathOf(context, song)
                }
            }
            NPLogger.i(TAG, "write access plan: songs=${songs.size}, needFolderGrant=${folders.size}, needSystemConsent=${pending.size}")
            when {
                folders.isNotEmpty() -> folderGrantPlan(folders)
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ->
                    systemConsentPlan(pending.toList()) { batch -> MediaStore.createWriteRequest(context.contentResolver, batch) }
                else -> LocalMediaWriteAccessPlan.Ready
            }
        }

    private inline fun pendingDocumentFolder(
        uri: Uri,
        permissions: () -> List<UriPermission>
    ): StorageDocumentPath? {
        val parent = FolderArtworkLocator.externalStorageDocumentParent(uri) ?: return null
        return parent.takeIf {
            FolderArtworkLocator.writableExternalStorageDocumentUri(uri, it, permissions()) == null
        }
    }

    internal fun hasWriteGrant(context: Context, uri: Uri): Boolean {
        return context.checkUriPermission(
            uri,
            Process.myPid(),
            Process.myUid(),
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        ) == PackageManager.PERMISSION_GRANTED
    }

    /** 应用自己写入的媒体文件无需附加授权 */
    private fun isOwnedByApp(context: Context, uri: Uri): Boolean = runCatching {
        context.contentResolver.query(uri, arrayOf(OWNER_PACKAGE_NAME_COLUMN), null, null, null)?.use { cursor ->
            cursor.moveToFirst() && cursor.getString(0) == context.packageName
        } == true
    }.getOrDefault(false)

    private const val OWNER_PACKAGE_NAME_COLUMN = "owner_package_name"
}

internal fun systemConsentPlan(
    pending: List<Uri>,
    createRequest: (List<Uri>) -> PendingIntent
): LocalMediaWriteAccessPlan {
    if (pending.isEmpty()) return LocalMediaWriteAccessPlan.Ready
    return runCatching {
        pending.chunked(MAX_URIS_PER_WRITE_REQUEST).map(createRequest)
    }.fold(
        onSuccess = { LocalMediaWriteAccessPlan.SystemConsent(it, pending.size) },
        onFailure = { error ->
            NPLogger.e(TAG, "create write request failed for ${pending.size} items", error)
            LocalMediaWriteAccessPlan.Unavailable(error)
        }
    )
}

internal fun folderGrantPlan(pendingDirectories: List<StorageDocumentPath?>): LocalMediaWriteAccessPlan {
    if (pendingDirectories.isEmpty()) return LocalMediaWriteAccessPlan.Ready
    return LocalMediaWriteAccessPlan.FolderGrant(
        suggestedFolder = FolderArtworkLocator.commonAncestor(pendingDirectories.filterNotNull().distinct()),
        pendingSongs = pendingDirectories.size
    )
}
