package moe.ouom.neriplayer.core.player.runtime.progress

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 写入播放进度和播放态的来源；多个输出端会互相覆盖，按来源 grep 才能审计谁在写 */
enum class PlaybackStatusWriter {
    /** ExoPlayer 回调与进度轮询 */
    ENGINE,
    /** 本地起播、暂停、拖动、切歌和曲目结束 */
    PLAYBACK_CONTROL,
    /** 播放中刷新 URL 后的定位 */
    URL_REFRESH,
    /** 启动看门狗与服务端播放恢复 */
    RECOVERY,
    /** 从持久化状态恢复或落盘前的进度快照 */
    PERSISTENCE,
    /** 播放器释放与服务重启挂起 */
    LIFECYCLE,
    LISTEN_TOGETHER,
    DLNA,
    LAN,
    USB_ROUTE
}

/** 播放进度与播放态的唯一写入口；只收口写入，取值仍由各写入者决定 */
class PlaybackStatusOwner {
    private val position = MutableStateFlow(0L)
    private val playing = MutableStateFlow(false)
    val positionMs: StateFlow<Long> = position.asStateFlow()
    val isPlaying: StateFlow<Boolean> = playing.asStateFlow()

    @Volatile
    var lastPositionWriter: PlaybackStatusWriter? = null
        private set

    @Volatile
    var lastPlayingWriter: PlaybackStatusWriter? = null
        private set

    fun publishPosition(writer: PlaybackStatusWriter, positionMs: Long) {
        lastPositionWriter = writer
        position.value = positionMs
    }

    fun publishPlaying(writer: PlaybackStatusWriter, isPlaying: Boolean) {
        lastPlayingWriter = writer
        playing.value = isPlaying
    }
}
