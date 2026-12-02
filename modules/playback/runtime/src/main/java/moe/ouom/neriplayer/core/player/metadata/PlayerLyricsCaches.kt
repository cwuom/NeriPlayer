package moe.ouom.neriplayer.core.player.metadata

import android.util.LruCache

/** 播放器会话内的歌词接口缓存，交给 [PlayerLyricsProvider] 读写，并随来源偏好或手动清理一起清空 */
internal class PlayerLyricsCaches {
    // YouTube Music 歌词缓存, 避免短时间内重复请求
    val youTubeMusic = LruCache<String, YouTubeMusicLyricsCacheEntry>(20)
    // 网易云歌词缓存, 避免原文/翻译和编辑器回退重复打接口
    val netease = LruCache<Long, NeteaseLyricsCacheEntry>(20)

    fun clear() {
        PlayerLyricsProvider.clearLyricsCaches(netease, youTubeMusic)
    }
}
