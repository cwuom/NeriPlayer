package moe.ouom.neriplayer.core.player.karaoke

import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeManifestModel
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeAccelerator
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeAcceleratorIssue
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeCompute
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeModelTier

/** 这种计算方式要不要主动用 [accelerator]；[automatic] 为 false 的还没在真机上核对过，自动档不用它 */
internal fun KaraokeCompute.wants(accelerator: KaraokeAccelerator, automatic: Boolean): Boolean = when (this) {
    KaraokeCompute.AUTO -> automatic
    KaraokeCompute.NPU -> accelerator == KaraokeAccelerator.NPU
    KaraokeCompute.GPU -> accelerator == KaraokeAccelerator.GPU
    KaraokeCompute.CPU -> false
}

/** 选了 CPU 但 CPU 版还没下载时可以先接着用自动档会用的那个，分离不会中断；其余的只在选了它时才用 */
internal fun KaraokeCompute.permits(accelerator: KaraokeAccelerator, automatic: Boolean): Boolean =
    automatic || wants(accelerator, automatic)

/** 设置可能来自另一台手机的备份，这台没有的芯片按自动处理 */
internal fun KaraokeCompute.on(supported: Set<KaraokeAccelerator>): KaraokeCompute = when {
    this == KaraokeCompute.NPU && KaraokeAccelerator.NPU !in supported -> KaraokeCompute.AUTO
    this == KaraokeCompute.GPU && KaraokeAccelerator.GPU !in supported -> KaraokeCompute.AUTO
    else -> this
}

/** 现在的设置说的是哪个加速处理器：选了 GPU 就是它，其余看 NPU；只有 GPU 能用的设备始终看 GPU */
internal fun KaraokeCompute.accelerator(supported: Set<KaraokeAccelerator>): KaraokeAccelerator = when {
    KaraokeAccelerator.GPU !in supported -> KaraokeAccelerator.NPU
    this == KaraokeCompute.GPU || KaraokeAccelerator.NPU !in supported -> KaraokeAccelerator.GPU
    else -> KaraokeAccelerator.NPU
}

/** 这台设备能选的计算方式；没有加速处理器时没有可选的 */
internal fun computeChoicesFor(supported: Set<KaraokeAccelerator>): List<KaraokeCompute> =
    if (supported.isEmpty()) {
        emptyList()
    } else {
        KaraokeCompute.entries.filter {
            (it != KaraokeCompute.NPU || KaraokeAccelerator.NPU in supported) &&
                (it != KaraokeCompute.GPU || KaraokeAccelerator.GPU in supported)
        }
    }

/** 总控里一个加速处理器的状态；它和 CPU 用的文件各自安装，装了其中一个就能用 */
internal data class KaraokeAcceleratorStatus(
    val accelerator: KaraokeAccelerator = KaraokeAccelerator.NPU,
    /** 自动档会不会用它 */
    val automatic: Boolean = accelerator == KaraokeAccelerator.NPU,
    val installedIds: Set<String> = emptySet(),
    /** 可以安装的模型，已经装好的也算 */
    val availableIds: Set<String> = emptySet(),
    val install: KaraokeInstallState = KaraokeInstallState.NotInstalled,
    val pendingBytes: Long = 0L,
    /** 试过但用不了，直到用户重新选择之前都用 CPU */
    val issue: KaraokeAcceleratorIssue? = null,
    /** 用户让它重试过几次，用来认出重试之前读到的旧结果 */
    val retries: Int = 0
) {
    fun wantedBy(compute: KaraokeCompute): Boolean = compute.wants(accelerator, automatic)

    /** 这个模型现在要不要用它计算；没装好或用不了时用 CPU */
    fun runs(modelId: String?, compute: KaraokeCompute, cpuIds: Set<String>): Boolean =
        isUsable(compute) && modelId in installedIds && (wantedBy(compute) || modelId !in cpuIds)

    /** 装了就能用的模型，包括没有 CPU 版的；加速处理器用不了时只剩装了 CPU 版的 */
    fun usableIds(compute: KaraokeCompute, cpuIds: Set<String>): Set<String> = if (isUsable(compute)) cpuIds + installedIds else cpuIds

    private fun isUsable(compute: KaraokeCompute): Boolean = issue == null && compute.permits(accelerator, automatic)

    /** 还没装的模型该下载哪个版本：能用加速处理器就只下载它要的，CPU 版等真正用到时再下载 */
    fun isPreferred(compute: KaraokeCompute, available: Boolean): Boolean =
        available && issue == null && wantedBy(compute)

    /** 按现在的计算方式，这个模型是不是已经不用再下载 */
    fun covers(modelId: String, compute: KaraokeCompute, cpuIds: Set<String>): Boolean =
        modelId in cpuIds || (wantedBy(compute) && modelId in usableIds(compute, cpuIds))

    /** 发布页换了权重时，旧的照样能用，但新的还没下载，所以显示为可以下载 */
    fun refreshed(files: KaraokeAcceleratorFiles, targetId: String?, keepRunning: Boolean): KaraokeAcceleratorStatus = copy(
        installedIds = files.installedIds,
        availableIds = files.availableIds,
        pendingBytes = files.pendingBytes,
        install = install.refreshed(targetId != null && targetId in files.installedIds && files.pendingBytes == 0L, keepRunning)
    )
}

/** 一个加速处理器装了哪些模型、还能装哪些，以及选中的模型还差多少字节 */
internal data class KaraokeAcceleratorFiles(
    val installedIds: Set<String> = emptySet(),
    val availableIds: Set<String> = emptySet(),
    val pendingBytes: Long = 0L
)

/** 一次读盘的结果：每个模型装了哪些版本、每个档位占多少空间，以及选中的模型还差多少字节 */
internal data class KaraokeInstalledFiles(
    val cpuIds: Set<String> = emptySet(),
    val accelerators: Map<KaraokeAccelerator, KaraokeAcceleratorFiles> = emptyMap(),
    /** 档位里新旧版本实际占用的空间 */
    val tierBytes: Map<KaraokeModelTier, Long> = emptyMap(),
    val cpuPendingBytes: Long = 0L
)

/** 还没装时显示将要下载的那个版本的大小 */
internal fun KaraokeManifestModel.downloadBytes(accelerated: Boolean): Long = (npu?.file?.takeIf { accelerated } ?: file).sizeBytes

internal fun KaraokeInstallState.withoutFailure(): KaraokeInstallState =
    if (this is KaraokeInstallState.Failed) KaraokeInstallState.NotInstalled else this

/** 按磁盘上的文件刷新；keepRunning 时保留进行中的安装 */
internal fun KaraokeInstallState.refreshed(installed: Boolean, keepRunning: Boolean): KaraokeInstallState = when {
    keepRunning && busy -> this
    installed -> KaraokeInstallState.Installed
    else -> KaraokeInstallState.NotInstalled
}
