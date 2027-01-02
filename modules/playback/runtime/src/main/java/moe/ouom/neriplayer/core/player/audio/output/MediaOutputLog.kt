package moe.ouom.neriplayer.core.player.audio.output

import android.media.AudioDeviceInfo
import android.media.AudioManager
import moe.ouom.neriplayer.core.player.audio.mediaDeviceType

/**
 * 媒体音量、静音状态和音轨报告的输出设备，写进起播日志
 * 系统不让出声时播放器照常前进，没有这几项就分不出声音丢在哪里（#1413）
 */
internal fun mediaOutputForLog(audioManager: AudioManager, routed: List<AudioDeviceInfo>?): String {
    val volume = runCatching {
        "${audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)}/" +
            "${audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)}, " +
            "muted=${audioManager.isStreamMute(AudioManager.STREAM_MUSIC)}"
    }.getOrDefault("unknown")
    return "mediaVolume=$volume, outputTypes=${routed?.map { it.mediaDeviceType } ?: "unknown"}"
}
