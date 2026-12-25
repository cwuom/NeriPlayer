package moe.ouom.neriplayer.data.local.library

import android.content.Context
import android.os.Environment
import android.os.storage.StorageManager
import java.io.File
import moe.ouom.neriplayer.data.model.SongItem

/** 歌曲文件的真实路径；云盘、MediaStore 编号这类推不出路径的引用返回 null */
fun localSongFilePath(song: SongItem, primaryRoot: String = primaryStorageRoot): String? =
    sequenceOf(song.localFilePath, song.explicitLocalSourceReference, song.mediaUri)
        .firstNotNullOfOrNull { reference -> localReferenceFilePath(reference, primaryRoot) }

/** 播放地址指向的真实路径；在线地址和推不出路径的引用返回 null */
fun localPlaybackFilePath(reference: String?): String? = localReferenceFilePath(reference)

/** [path] 所在的存储卡或 U 盘的根，例如 /storage/1234-5678；在内部存储上返回 null */
fun removableVolumeRootOf(path: String): String? =
    storageVolumeRoot(path).takeIf { root -> localStorageVolumeOf(root) == LocalStorageVolume.REMOVABLE }

/** [path] 就是 [directory]，或者在它下面；存储卷的名字在不同系统上大小写不一定相同 */
fun isPathInside(path: String, directory: String): Boolean {
    val root = directory.trimEnd('/')
    return path.equals(root, ignoreCase = true) || path.startsWith("$root/", ignoreCase = true)
}

/** 存储卡或 U 盘现在能不能读。系统不认识这个卷时看目录在不在，有些车机不向系统登记 U 盘 */
fun isStorageVolumeMounted(context: Context, volumeRoot: String): Boolean {
    val directory = File(volumeRoot)
    val volume = context.getSystemService(StorageManager::class.java)?.storageVolumes
        ?.firstOrNull { it.uuid.equals(directory.name, ignoreCase = true) }
    return when (volume?.state ?: Environment.getExternalStorageState(directory)) {
        Environment.MEDIA_MOUNTED, Environment.MEDIA_MOUNTED_READ_ONLY -> true
        Environment.MEDIA_UNKNOWN -> directory.isDirectory
        else -> false
    }
}

/** [reference]（文件路径、文件引用或授权文件夹）所在的存储卡或 U 盘没有连接；在内部存储上或者看不出位置时为 false */
fun isOnMissingStorageVolume(context: Context, reference: String?): Boolean {
    val path = localReferenceFilePath(reference) ?: reference?.let { localTreeDirectory(it) } ?: return false
    val root = removableVolumeRootOf(path) ?: return false
    return !isStorageVolumeMounted(context, root)
}
