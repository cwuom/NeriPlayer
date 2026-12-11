package moe.ouom.neriplayer.core.player.service

import android.content.Intent

/** 播放器运行时就绪前收到的启动命令，就绪后按原顺序重放 */
internal data class PendingStartCommand(
    val intent: Intent?,
    val flags: Int,
    val startId: Int,
) {
    companion object {
        /** 前台启动和媒体按键在收到时已经处理，重放时不能再执行一次 */
        fun withoutHandledExtras(intent: Intent?, flags: Int, startId: Int) = PendingStartCommand(
            intent = intent?.let {
                Intent(it).apply {
                    removeExtra(AudioPlayerService.EXTRA_FOREGROUND_START_REQUESTED)
                    removeExtra(Intent.EXTRA_KEY_EVENT)
                }
            },
            flags = flags,
            startId = startId,
        )
    }
}
