package moe.ouom.neriplayer.core.download.resource

import android.os.Environment
import android.os.StatFs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 自动下载给手机留的空间；低于它时，自动排队的歌曲停在队列里，用户自己点的下载不受影响
 *
 * 看的是手机自带存储，下载目录在存储卡上时也一样
 */
object AutomaticDownloadSpace {
    const val MINIMUM_FREE_GB = 32

    private val mutableHeldSongKeys = MutableStateFlow<Set<String>>(emptySet())

    /** 因为空间不足停着的歌曲 */
    val heldSongKeys: StateFlow<Set<String>> = mutableHeldSongKeys.asStateFlow()

    /** 读不到时返回 null */
    fun freeBytes(): Long? = runCatching { StatFs(Environment.getDataDirectory().path) }.getOrNull()
        ?.takeIf { it.totalBytes > 0L }
        ?.availableBytes

    /** 读不到时不拦，真正写入前还有 [DownloadStorageSpaceGuard] 把关 */
    fun isShort(freeBytes: Long? = freeBytes()): Boolean =
        freeBytes != null && freeBytes < MINIMUM_FREE_GB * BYTES_PER_GB

    internal fun hold(songKeys: Set<String>) {
        mutableHeldSongKeys.value = songKeys
    }

    private const val BYTES_PER_GB = 1L shl 30
}
