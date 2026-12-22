package moe.ouom.neriplayer.core.player.karaoke

import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeManifestModel
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeCompute
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeModelTier
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeNpuIssue

/** 总控里与 NPU 有关的状态；同一个模型的 NPU 版和 CPU 版各自安装，装了其中一个就能用 */
internal data class KaraokeNpuStatus(
    val installedIds: Set<String> = emptySet(),
    /** 可以安装 NPU 版的模型，已经装好的也算 */
    val availableIds: Set<String> = emptySet(),
    val install: KaraokeInstallState = KaraokeInstallState.NotInstalled,
    val pendingBytes: Long = 0L,
    /** 试过但用不了，直到用户重新选择之前都用 CPU */
    val issue: KaraokeNpuIssue? = null
) {
    /**
     * 这个模型现在要不要用 NPU 计算；没装好或用不了时用 CPU
     * 选了 CPU 但 CPU 版还没下载时先接着用 NPU，分离不会中断
     */
    fun runs(modelId: String?, compute: KaraokeCompute, cpuIds: Set<String>): Boolean =
        issue == null && modelId in installedIds && (compute != KaraokeCompute.CPU || modelId !in cpuIds)

    /** 装了就能用的模型，包括只有 NPU 版的；NPU 用不了时只剩装了 CPU 版的 */
    fun usableIds(cpuIds: Set<String>): Set<String> = if (issue == null) cpuIds + installedIds else cpuIds

    /** 还没装的模型该下载哪个版本：能用 NPU 就只下载 NPU 版，CPU 版等真正用到时再下载 */
    fun prefersNpu(compute: KaraokeCompute, available: Boolean): Boolean =
        available && issue == null && compute != KaraokeCompute.CPU

    /** 按现在的计算方式，这个模型是不是已经不用再下载 */
    fun covers(modelId: String, compute: KaraokeCompute, cpuIds: Set<String>): Boolean =
        modelId in cpuIds || (compute != KaraokeCompute.CPU && modelId in usableIds(cpuIds))

    /** 发布页换了 NPU 权重时，旧的照样能用，但新的还没下载，所以显示为可以下载 */
    fun refreshed(files: KaraokeInstalledFiles, targetId: String?, keepRunning: Boolean): KaraokeNpuStatus = copy(
        installedIds = files.npuIds,
        availableIds = files.npuAvailableIds,
        pendingBytes = files.npuPendingBytes,
        install = install.refreshed(targetId != null && targetId in files.npuIds && files.npuPendingBytes == 0L, keepRunning)
    )
}

/** 一次读盘的结果：每个模型装了哪些版本、每个档位占多少空间，以及选中的模型还差多少字节 */
internal data class KaraokeInstalledFiles(
    val cpuIds: Set<String> = emptySet(),
    val npuIds: Set<String> = emptySet(),
    val npuAvailableIds: Set<String> = emptySet(),
    /** 档位里新旧版本实际占用的空间 */
    val tierBytes: Map<KaraokeModelTier, Long> = emptyMap(),
    val cpuPendingBytes: Long = 0L,
    val npuPendingBytes: Long = 0L
)

/** 还没装时显示将要下载的那个版本的大小 */
internal fun KaraokeManifestModel.downloadBytes(prefersNpu: Boolean): Long = (npu?.file?.takeIf { prefersNpu } ?: file).sizeBytes

/** 后台任务要跟着的那次下载：两边不会同时下载，单独补下 NPU 版时断了网，也要等它接着下 */
internal fun followedInstall(install: KaraokeInstallState, npu: KaraokeInstallState): KaraokeInstallState = when {
    install.busy -> install
    npu.busy || npu is KaraokeInstallState.Failed -> npu
    else -> install
}

internal fun KaraokeInstallState.withoutFailure(): KaraokeInstallState =
    if (this is KaraokeInstallState.Failed) KaraokeInstallState.NotInstalled else this

/** 按磁盘上的文件刷新；keepRunning 时保留进行中的安装 */
internal fun KaraokeInstallState.refreshed(installed: Boolean, keepRunning: Boolean): KaraokeInstallState = when {
    keepRunning && busy -> this
    installed -> KaraokeInstallState.Installed
    else -> KaraokeInstallState.NotInstalled
}
