package moe.ouom.neriplayer.data.model.lyrics

import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState

/** 逐字对齐的开关和安装情况；下载的状态和失败原因与卡拉 OK 用同一套 */
data class LyricAlignSetup(
    /** 这台设备有没有可用的推理运行库 */
    val supported: Boolean = true,
    val enabled: Boolean = false,
    val install: KaraokeInstallState = KaraokeInstallState.Unknown,
    /** 自带逐字时间的歌词也校准，不用逐首去点 */
    val alwaysCalibrate: Boolean = false
) {
    /** 开着，并且文件都装好了 */
    val ready: Boolean get() = enabled && install == KaraokeInstallState.Installed
}
