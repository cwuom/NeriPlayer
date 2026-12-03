package moe.ouom.neriplayer.core.player.url.refresh

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo

/**
 * 当前曲目解析后的媒体地址和音频信息，供恢复播放、错误恢复和界面展示使用。
 * 三个值由调用方按各自的门控分步写入，这里不合并写入，保持原有的写入顺序
 */
internal class CurrentPlaybackMediaOwner {
    private val mediaUrlState = MutableStateFlow<String?>(null)
    private val audioInfoState = MutableStateFlow<PlaybackAudioInfo?>(null)
    val mediaUrl: StateFlow<String?> = mediaUrlState.asStateFlow()
    val audioInfo: StateFlow<PlaybackAudioInfo?> = audioInfoState.asStateFlow()

    /** 地址解析时的 elapsedRealtime；0 表示地址不是本次会话解析的，续播时按过期处理 */
    var resolvedAtMs: Long = 0L
        private set

    fun publishMediaUrl(url: String?) {
        mediaUrlState.value = url
    }

    fun publishResolvedMediaUrl(url: String, resolvedAtMs: Long) {
        mediaUrlState.value = url
        this.resolvedAtMs = resolvedAtMs
    }

    fun publishAudioInfo(info: PlaybackAudioInfo?) {
        audioInfoState.value = info
    }

    /** 只在音频信息仍是 [expected] 时替换，晚到的回调不能覆盖新曲目的信息 */
    fun replaceAudioInfo(expected: PlaybackAudioInfo, updated: PlaybackAudioInfo): Boolean =
        audioInfoState.compareAndSet(expected, updated)

    fun markResolvedAt(resolvedAtMs: Long) {
        this.resolvedAtMs = resolvedAtMs
    }

    fun clearResolvedAt() {
        resolvedAtMs = 0L
    }

    fun clearMediaUrl() {
        mediaUrlState.value = null
        resolvedAtMs = 0L
    }

    fun clear() {
        mediaUrlState.value = null
        audioInfoState.value = null
        resolvedAtMs = 0L
    }

    fun restore(mediaUrl: String?, resolvedAtMs: Long, audioInfo: PlaybackAudioInfo?) {
        mediaUrlState.value = mediaUrl
        this.resolvedAtMs = resolvedAtMs
        audioInfoState.value = audioInfo
    }
}
