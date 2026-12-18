package moe.ouom.neriplayer.core.player.state

import androidx.annotation.VisibleForTesting
import androidx.media3.common.Player
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import moe.ouom.neriplayer.core.player.LocalPlaylistPlaybackSource
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.AudioDevice

/**
 * 正在播放的可观察状态：当前曲目、播放器状态、循环模式、输出设备与队列展示版本
 * 只有这里能写，调用方通过具名 publish 方法更新，便于按调用点审计
 */
internal class NowPlayingStateOwner {
    private val song = MutableStateFlow<SongItem?>(null)
    private val playWhenReadyState = MutableStateFlow(false)
    private val engineState = MutableStateFlow(Player.STATE_IDLE)
    private val controlPlayingState = MutableStateFlow(false)
    private val repeatModeState = MutableStateFlow(Player.REPEAT_MODE_OFF)
    private val audioDeviceState = MutableStateFlow<AudioDevice?>(null)
    // 暂时读不到连接列表时，按存在车机处理译文
    private val bluetoothOutputState = MutableStateFlow(true)
    private val usbExclusivePreparingState = MutableStateFlow(false)
    private val queueDisplayRevisionState = MutableStateFlow(0L)

    val currentSong: StateFlow<SongItem?> = song.asStateFlow()
    val playWhenReady: StateFlow<Boolean> = playWhenReadyState.asStateFlow()
    val playerPlaybackState: StateFlow<Int> = engineState.asStateFlow()

    /** 播放/暂停按钮的视觉状态，跟随最近一次播放控制意图，避免淡入淡出时图标滞后 */
    val playbackControlPlaying: StateFlow<Boolean> = controlPlayingState.asStateFlow()
    val repeatMode: StateFlow<Int> = repeatModeState.asStateFlow()
    val currentAudioDevice: StateFlow<AudioDevice?> = audioDeviceState.asStateFlow()
    val bluetoothOutputConnected: StateFlow<Boolean> = bluetoothOutputState.asStateFlow()
    val usbExclusivePlaybackPreparing: StateFlow<Boolean> = usbExclusivePreparingState.asStateFlow()
    val queueDisplayRevision: StateFlow<Long> = queueDisplayRevisionState.asStateFlow()

    /** 用户选择的循环模式；实际下发给 ExoPlayer 的模式还要结合睡眠定时器 */
    var repeatModeSetting: Int = Player.REPEAT_MODE_OFF
        private set

    @Volatile
    var localPlaylistSource: LocalPlaylistPlaybackSource? = null
        private set

    fun publishCurrentSong(value: SongItem?) {
        song.value = value
    }

    fun publishPlayWhenReady(value: Boolean) {
        playWhenReadyState.value = value
    }

    fun publishPlayerPlaybackState(value: Int) {
        engineState.value = value
    }

    fun publishPlaybackControlPlaying(value: Boolean) {
        controlPlayingState.value = value
    }

    fun publishRepeatMode(value: Int) {
        repeatModeState.value = value
    }

    fun updateRepeatModeSetting(value: Int) {
        repeatModeSetting = value
    }

    fun publishBluetoothOutputConnected(connected: Boolean) {
        bluetoothOutputState.value = connected
    }

    fun publishAudioDevice(value: AudioDevice?) {
        audioDeviceState.value = value
    }

    /** 返回值表示状态是否真的变化，只有变化时调用方才记录日志 */
    fun markUsbExclusivePlaybackPreparing(preparing: Boolean): Boolean {
        if (usbExclusivePreparingState.value == preparing) return false
        usbExclusivePreparingState.value = preparing
        return true
    }

    fun bumpQueueDisplayRevision() {
        queueDisplayRevisionState.update { it + 1 }
    }

    @VisibleForTesting
    fun restoreQueueDisplayRevisionForTest(value: Long) {
        queueDisplayRevisionState.value = value
    }

    fun bindLocalPlaylistSource(source: LocalPlaylistPlaybackSource?) {
        localPlaylistSource = source
    }
}
