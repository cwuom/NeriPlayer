package moe.ouom.neriplayer.core.player.hold

import moe.ouom.neriplayer.core.player.network.PlaybackNetworkResume

/** 歌曲的来源没了：断网，或者存储卡、U 盘被拔掉。停在原位等它回来，而不是报错或跳光队列 */
internal class PlaybackSourceHold(
    private val network: PlaybackNetworkResume,
    private val storage: PlaybackStorageHold
) {
    /** 已经停下并开始等待时返回 true。[canSkip] 表示这首歌还没开始放，可以换到队列里别的能放的歌 */
    fun holdIfSourceLost(reason: String, canSkip: Boolean = false): Boolean =
        network.holdPlaybackForNetworkIfOffline(reason) || storage.holdIfVolumeMissing(reason, canSkip)

    fun onStorageVolumeEvent(event: StorageVolumeEvent) = storage.onVolumeEvent(event)
}
