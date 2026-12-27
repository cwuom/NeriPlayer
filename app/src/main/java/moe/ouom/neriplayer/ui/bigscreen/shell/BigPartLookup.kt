package moe.ouom.neriplayer.ui.bigscreen.shell

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.bilibili.video.VideoBasicInfo
import moe.ouom.neriplayer.ui.viewmodel.playlist.BiliVideoItem

private const val TAG = "BigPartLookup"

/** 查 B 站视频有没有分段。一次只查一个，查完之前又点了别的，这次的结果就不要了 */
internal class BigPartLookup(
    private val scope: CoroutineScope,
    private val controls: () -> Long = { PlayerManager.localControlVersion.value },
    private val find: suspend (BiliVideoItem) -> VideoBasicInfo? = ::biliVideoInfo
) {
    private var running: Job? = null

    fun start(video: BiliVideoItem, onParts: (VideoBasicInfo) -> Unit, playWhole: () -> Unit) {
        cancel()
        val asked = controls()
        running = scope.launch {
            val info = find(video)
            // 查完了，接下来的播放不用再取消它
            running = null
            if (info != null && info.pages.size > 1) onParts(info)
            // 等的时候用媒体键、车机或模组换了歌，不能再抢回来
            else if (asked == controls()) playWhole()
        }
    }

    fun cancel() {
        running?.cancel()
        running = null
    }
}

/** 查不到分段信息时仍然按单段播放，播放器自己会给出失败原因 */
private suspend fun biliVideoInfo(video: BiliVideoItem): VideoBasicInfo? = withContext(Dispatchers.IO) {
    try {
        if (video.bvid.isNotBlank()) AppContainer.biliClient.getVideoBasicInfoByBvid(video.bvid)
        else AppContainer.biliClient.getVideoBasicInfoByAvid(video.id)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        NPLogger.w(TAG, "Bilibili parts unavailable: aid=${video.id}", error)
        null
    }
}
