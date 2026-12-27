package moe.ouom.neriplayer.core.player.state

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import moe.ouom.neriplayer.data.model.playback.PlaybackCommand
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.PlayerEvent

/** 播放器向界面发出的一次性事件，以及发给一起听同步的本地播放命令 */
internal class PlayerEventChannels {
    private val playerEventFlow = MutableSharedFlow<PlayerEvent>()

    // 命令在主线程同步发出，用缓冲区吸收短时间的连续操作，满了直接丢弃而不是挂起调用方
    private val playbackCommandFlow = MutableSharedFlow<PlaybackCommand>(extraBufferCapacity = 32)

    val playerEvents: SharedFlow<PlayerEvent> = playerEventFlow.asSharedFlow()
    val playbackCommands: SharedFlow<PlaybackCommand> = playbackCommandFlow.asSharedFlow()

    private val controlVersion = MutableStateFlow(0L)
    val localControlVersion = controlVersion.asStateFlow()

    // 自动切歌也会发出 NEXT，只在用户操作进入门面时同步标记，避免等待中的播放抢先提交。
    // 车机和语音选歌不经过界面，换队列的入口也要算进来
    inline fun transportControl(source: PlaybackCommandSource = PlaybackCommandSource.LOCAL, action: () -> Unit) {
        if (source == PlaybackCommandSource.LOCAL) controlVersion.value++
        action()
    }

    suspend fun emitPlayerEvent(event: PlayerEvent) {
        playerEventFlow.emit(event)
    }

    fun tryEmitPlaybackCommand(command: PlaybackCommand): Boolean =
        playbackCommandFlow.tryEmit(command)
}
