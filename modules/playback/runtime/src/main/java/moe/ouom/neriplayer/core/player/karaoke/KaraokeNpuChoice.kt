package moe.ouom.neriplayer.core.player.karaoke

import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeCompute
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeNpuIssue

/** 总控里与 NPU 有关的状态；与模型本身的安装分开，装 NPU 版时 CPU 版照常能用 */
internal data class KaraokeNpuStatus(
    val installedIds: Set<String> = emptySet(),
    val install: KaraokeInstallState = KaraokeInstallState.NotInstalled,
    val pendingBytes: Long = 0L,
    /** 试过但用不了，直到用户重新选择之前都用 CPU */
    val issue: KaraokeNpuIssue? = null
) {
    /** 这个模型现在要不要用 NPU 计算；没装好或用不了时一律用 CPU，分离不会中断 */
    fun runs(modelId: String?, compute: KaraokeCompute): Boolean =
        compute != KaraokeCompute.CPU && issue == null && modelId in installedIds

    /** 发布页换了 NPU 权重时，旧的照样能用，但新的还没下载，所以显示为可以下载 */
    fun refreshed(installedIds: Set<String>, targetId: String?, pendingBytes: Long, keepRunning: Boolean): KaraokeNpuStatus = copy(
        installedIds = installedIds,
        pendingBytes = pendingBytes,
        install = install.refreshed(targetId != null && targetId in installedIds && pendingBytes == 0L, keepRunning)
    )
}

/** 按磁盘上的文件刷新；keepRunning 时保留进行中的安装 */
internal fun KaraokeInstallState.refreshed(installed: Boolean, keepRunning: Boolean): KaraokeInstallState = when {
    keepRunning && busy -> this
    installed -> KaraokeInstallState.Installed
    else -> KaraokeInstallState.NotInstalled
}
