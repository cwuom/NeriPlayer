package moe.ouom.neriplayer.core.player.playback

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.debug.PlayerMainThreadContract

/** 切歌 token 只应在主线程推进；自增和 setter 共用一把锁，即使有越界调用也不会丢失更新 */
internal fun PlayerManager.advancePlaybackRequestToken(): Long {
    PlayerMainThreadContract.check("advancePlaybackRequestToken")
    return synchronized(storageCachePlaybackLock) { ++playbackRequestToken }
}
