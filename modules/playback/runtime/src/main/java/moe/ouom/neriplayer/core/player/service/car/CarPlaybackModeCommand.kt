package moe.ouom.neriplayer.core.player.service.car

import moe.ouom.neriplayer.core.player.service.PlaybackServicePlayerHost

internal const val CAR_ACTION_TOGGLE_SHUFFLE = "moe.ouom.neriplayer.car.TOGGLE_SHUFFLE"
internal const val CAR_ACTION_CYCLE_REPEAT = "moe.ouom.neriplayer.car.CYCLE_REPEAT"

/** 外部控制器对随机和循环的操作：会话上的自定义按钮只会切换，蓝牙车机会给出明确的目标值 */
internal sealed interface CarPlaybackModeCommand {
    fun applyTo(player: PlaybackServicePlayerHost)

    data object ToggleShuffle : CarPlaybackModeCommand {
        override fun applyTo(player: PlaybackServicePlayerHost) = player.setShuffle(!player.shuffleModeFlow.value)
    }

    data object CycleRepeat : CarPlaybackModeCommand {
        override fun applyTo(player: PlaybackServicePlayerHost) = player.cycleRepeatMode()
    }

    data class SetShuffle(val enabled: Boolean) : CarPlaybackModeCommand {
        override fun applyTo(player: PlaybackServicePlayerHost) = player.setShuffle(enabled)
    }

    /** [repeatMode] 取播放器的循环模式 */
    data class SetRepeat(val repeatMode: Int) : CarPlaybackModeCommand {
        override fun applyTo(player: PlaybackServicePlayerHost) = player.setRepeatMode(repeatMode)
    }

    companion object {
        /** 不是随机或循环按钮的动作返回 null */
        fun fromCustomAction(action: String): CarPlaybackModeCommand? = when (action) {
            CAR_ACTION_TOGGLE_SHUFFLE -> ToggleShuffle
            CAR_ACTION_CYCLE_REPEAT -> CycleRepeat
            else -> null
        }
    }
}
