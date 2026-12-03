package moe.ouom.neriplayer.core.player.state

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import moe.ouom.neriplayer.data.model.playback.PlaybackCommand
import moe.ouom.neriplayer.data.model.playback.PlayerEvent

/** 播放器向界面发出的一次性事件，以及发给一起听同步的本地播放命令 */
internal class PlayerEventChannels {
    private val playerEventFlow = MutableSharedFlow<PlayerEvent>()

    // 命令在主线程同步发出，用缓冲区吸收短时间的连续操作，满了直接丢弃而不是挂起调用方
    private val playbackCommandFlow = MutableSharedFlow<PlaybackCommand>(extraBufferCapacity = 32)

    val playerEvents: SharedFlow<PlayerEvent> = playerEventFlow.asSharedFlow()
    val playbackCommands: SharedFlow<PlaybackCommand> = playbackCommandFlow.asSharedFlow()

    suspend fun emitPlayerEvent(event: PlayerEvent) {
        playerEventFlow.emit(event)
    }

    fun tryEmitPlaybackCommand(command: PlaybackCommand): Boolean =
        playbackCommandFlow.tryEmit(command)
}
