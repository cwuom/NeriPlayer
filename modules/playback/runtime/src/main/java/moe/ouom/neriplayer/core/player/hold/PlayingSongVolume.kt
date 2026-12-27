package moe.ouom.neriplayer.core.player.hold

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest

/**
 * 记住正在放的歌在哪个存储卷上。媒体库编号里看不出来，等到卡弹出时再问，系统媒体库可能正忙，会卡住主线程，
 * 所以一开始放就问好
 */
internal class PlayingSongVolume(private val volumeNameOf: suspend (String) -> String?) {
    private var known: Pair<String, String>? = null

    suspend fun follow(playingUrl: Flow<String?>) = playingUrl.collectLatest { url ->
        known = null
        if (url != null && url.startsWith("content://", ignoreCase = true)) {
            known = volumeNameOf(url)?.let { url to it }
        }
    }

    /** 还没问到，或者问不到时返回 null */
    fun nameOf(playingUrl: String?): String? = known?.takeIf { it.first == playingUrl }?.second
}
