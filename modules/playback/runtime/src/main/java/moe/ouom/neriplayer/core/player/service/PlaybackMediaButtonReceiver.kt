package moe.ouom.neriplayer.core.player.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 会话登记的媒体按键接收器。服务停止后系统把耳机按键投递到这里，再转交播放服务重新拉起会话。
 *
 * 不导出：投递方是 system_server，不需要对其他应用开放，避免第三方伪造按键控制播放。
 */
class PlaybackMediaButtonReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MEDIA_BUTTON) return
        AudioPlayerService.dispatchMediaButtonFromReceiver(context, intent)
    }
}
