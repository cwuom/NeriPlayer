package moe.ouom.neriplayer.ui.screen.nowplaying.karaoke

import androidx.annotation.StringRes
import moe.ouom.neriplayer.data.model.playback.karaoke.KARAOKE_LEVEL_MAX
import moe.ouom.neriplayer.data.model.playback.karaoke.KARAOKE_LEVEL_MIN
import moe.ouom.neriplayer.data.model.playback.karaoke.KARAOKE_LEVEL_UNITY
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeAccelerator
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeAcceleratorIssue
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeAcceleratorState
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeBlocker
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeCompute
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeEngineStatus
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeFallback
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallFailure
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeMixPreset
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeModelTier
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokePerformanceMode
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeUiState
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import moe.ouom.neriplayer.common.R as CoreCommonR

private const val UNITY_SNAP_DISTANCE = 0.025f
private const val LEVEL_STEP = 0.01f

/** 拖动时在原始响度附近吸附，其余位置取整到 1% */
internal fun snapKaraokeLevel(raw: Float): Float {
    val bounded = raw.coerceIn(KARAOKE_LEVEL_MIN, KARAOKE_LEVEL_MAX)
    if (abs(bounded - KARAOKE_LEVEL_UNITY) <= UNITY_SNAP_DISTANCE) return KARAOKE_LEVEL_UNITY
    return (bounded / LEVEL_STEP).roundToInt() * LEVEL_STEP
}

internal fun formatKaraokeLevel(level: Float): String = "${(level * 100).roundToInt()}%"

/** 到达静音、原始响度和上限时给一次触感反馈 */
internal fun isKaraokeLevelDetent(level: Float): Boolean =
    level == KARAOKE_LEVEL_MIN || level == KARAOKE_LEVEL_UNITY || level == KARAOKE_LEVEL_MAX

internal fun formatKaraokeDecimal(value: Float): String = String.format(Locale.getDefault(), "%.1f", value)

internal fun formatKaraokeMemory(megabytes: Int): String = "${(megabytes / 1024f).roundToInt()} GB"

@StringRes
internal fun karaokeStatusText(state: KaraokeUiState): Int = when (state.runtime.status.takeIf { state.enabled }) {
    KaraokeEngineStatus.PREPARING -> CoreCommonR.string.karaoke_status_preparing
    KaraokeEngineStatus.CATCHING_UP -> CoreCommonR.string.karaoke_status_catching_up
    KaraokeEngineStatus.BLOCKED -> karaokeBlockerText(state.runtime.blocker)
    KaraokeEngineStatus.ACTIVE ->
        if (state.settings.isOriginalMix) CoreCommonR.string.karaoke_status_original
        else CoreCommonR.string.karaoke_status_mix
    KaraokeEngineStatus.OFF, null -> karaokeIdleText(state)
}

private fun karaokeIdleText(state: KaraokeUiState): Int = when {
    state.advice?.supported == false -> CoreCommonR.string.karaoke_blocked_device
    !state.ready -> CoreCommonR.string.karaoke_blocked_not_installed
    else -> CoreCommonR.string.karaoke_status_off
}

@StringRes
internal fun karaokeBlockerText(blocker: KaraokeBlocker?): Int = when (blocker) {
    KaraokeBlocker.UNSUPPORTED_DEVICE -> CoreCommonR.string.karaoke_blocked_device
    KaraokeBlocker.UNSUPPORTED_FORMAT -> CoreCommonR.string.karaoke_blocked_format
    KaraokeBlocker.LOAD_FAILED -> CoreCommonR.string.karaoke_blocked_load_failed
    KaraokeBlocker.LOW_MEMORY -> CoreCommonR.string.karaoke_blocked_memory
    KaraokeBlocker.THERMAL -> CoreCommonR.string.karaoke_blocked_thermal
    KaraokeBlocker.NOT_INSTALLED, null -> CoreCommonR.string.karaoke_blocked_not_installed
}

@StringRes
internal fun karaokeInstallFailureText(failure: KaraokeInstallFailure): Int = when (failure) {
    KaraokeInstallFailure.NETWORK -> CoreCommonR.string.karaoke_install_failed_network
    KaraokeInstallFailure.NOT_PUBLISHED -> CoreCommonR.string.karaoke_install_failed_not_published
    KaraokeInstallFailure.CORRUPTED -> CoreCommonR.string.karaoke_install_failed_corrupted
    KaraokeInstallFailure.APP_TOO_OLD -> CoreCommonR.string.karaoke_install_failed_app_too_old
    KaraokeInstallFailure.STORAGE -> CoreCommonR.string.karaoke_install_failed_storage
    KaraokeInstallFailure.UNRECOGNIZED_FILE -> CoreCommonR.string.karaoke_install_failed_unrecognized
    KaraokeInstallFailure.INCOMPLETE_FILES -> CoreCommonR.string.karaoke_install_failed_incomplete
}

/** 选错导入文件时按钮仍然是“下载”，写成“重试”会让人以为是重新导入 */
internal fun karaokeCanRetryDownload(install: KaraokeInstallState): Boolean =
    install is KaraokeInstallState.Failed && install.reason != KaraokeInstallFailure.UNRECOGNIZED_FILE

@StringRes
internal fun karaokeModeLabel(mode: KaraokePerformanceMode): Int = when (mode) {
    KaraokePerformanceMode.AUTO -> CoreCommonR.string.karaoke_mode_auto
    KaraokePerformanceMode.EFFICIENT -> CoreCommonR.string.karaoke_mode_efficient
    KaraokePerformanceMode.BALANCED -> CoreCommonR.string.karaoke_mode_balanced
    KaraokePerformanceMode.QUALITY -> CoreCommonR.string.karaoke_mode_quality
    KaraokePerformanceMode.CUSTOM -> CoreCommonR.string.karaoke_mode_custom
}

@StringRes
internal fun karaokeModeDescription(mode: KaraokePerformanceMode): Int = when (mode) {
    KaraokePerformanceMode.AUTO -> CoreCommonR.string.karaoke_mode_auto_desc
    KaraokePerformanceMode.EFFICIENT -> CoreCommonR.string.karaoke_mode_efficient_desc
    KaraokePerformanceMode.BALANCED -> CoreCommonR.string.karaoke_mode_balanced_desc
    KaraokePerformanceMode.QUALITY -> CoreCommonR.string.karaoke_mode_quality_desc
    KaraokePerformanceMode.CUSTOM -> CoreCommonR.string.karaoke_mode_custom_desc
}

@StringRes
internal fun karaokeComputeLabel(compute: KaraokeCompute): Int = when (compute) {
    KaraokeCompute.AUTO -> CoreCommonR.string.karaoke_mode_auto
    KaraokeCompute.NPU -> KaraokeAccelerator.NPU.texts.label
    KaraokeCompute.GPU -> KaraokeAccelerator.GPU.texts.label
    KaraokeCompute.CPU -> CoreCommonR.string.karaoke_compute_cpu
}

/** 选中的芯片是什么、好在哪里；还没下载模型时靠它做决定 */
@StringRes
internal fun karaokeComputeDescription(state: KaraokeUiState): Int {
    // 只有 GPU 可选的手机上，自动档用的是 CPU，也不能拿 AI 芯片来作比较
    val hasNpu = KaraokeCompute.NPU in state.computeChoices
    return when (state.settings.compute) {
        KaraokeCompute.GPU -> KaraokeAccelerator.GPU.texts.description
        KaraokeCompute.CPU -> if (hasNpu) CoreCommonR.string.karaoke_compute_cpu_desc else CoreCommonR.string.karaoke_compute_cpu_plain_desc
        KaraokeCompute.AUTO, KaraokeCompute.NPU -> when {
            !hasNpu -> CoreCommonR.string.karaoke_compute_auto_cpu_desc
            state.settings.compute == KaraokeCompute.AUTO ->
                if (state.hasTrialNpu) CoreCommonR.string.karaoke_compute_auto_trial_npu_desc else CoreCommonR.string.karaoke_compute_auto_desc
            else -> if (state.hasTrialNpu) CoreCommonR.string.karaoke_compute_trial_npu_desc else KaraokeAccelerator.NPU.texts.description
        }
    }
}

/** 选中的计算方式现在实际会怎样 */
@StringRes
internal fun karaokeComputeNote(state: KaraokeUiState): Int {
    val chosen = state.accelerated
    val texts = chosen.accelerator.texts
    return when {
        !state.wantsAccelerator -> if (chosen.active) CoreCommonR.string.karaoke_compute_cpu_missing else karaokeComputeDescription(state)
        chosen.issue == KaraokeAcceleratorIssue.FAILED -> texts.failed
        chosen.issue == KaraokeAcceleratorIssue.LOW_MEMORY -> texts.lowMemory
        chosen.waitsForDownload() -> texts.missing
        chosen.offered -> karaokeComputeDescription(state)
        else -> texts.notOffered
    }
}

/** 选中的计算方式是不是要用加速处理器；只有 GPU 可选的手机上，自动档用的是 CPU */
private val KaraokeUiState.wantsAccelerator: Boolean
    get() = when (settings.compute) {
        KaraokeCompute.CPU -> false
        KaraokeCompute.GPU -> accelerated.accelerator == KaraokeAccelerator.GPU
        KaraokeCompute.NPU -> accelerated.accelerator == KaraokeAccelerator.NPU
        KaraokeCompute.AUTO -> accelerated.accelerator == KaraokeAccelerator.NPU && !accelerated.trial
    }

/** 这台手机的 NPU 还在试验阶段 */
private val KaraokeUiState.hasTrialNpu: Boolean
    get() = accelerated.accelerator == KaraokeAccelerator.NPU && accelerated.trial

/** 同一句话对两种加速处理器的说法 */
internal class KaraokeAcceleratorTexts(
    @StringRes val label: Int,
    @StringRes val description: Int,
    @StringRes val missing: Int,
    @StringRes val notOffered: Int,
    @StringRes val failed: Int,
    @StringRes val lowMemory: Int,
    @StringRes val download: Int,
    @StringRes val retry: Int,
    @StringRes val setupFailed: Int,
    @StringRes val tuningSummary: Int,
    @StringRes val build: Int
)

internal val KaraokeAccelerator.texts: KaraokeAcceleratorTexts
    get() = when (this) {
        KaraokeAccelerator.NPU -> NpuTexts
        KaraokeAccelerator.GPU -> GpuTexts
    }

private val NpuTexts = KaraokeAcceleratorTexts(
    label = CoreCommonR.string.karaoke_compute_npu,
    description = CoreCommonR.string.karaoke_compute_npu_desc,
    missing = CoreCommonR.string.karaoke_compute_npu_missing,
    notOffered = CoreCommonR.string.karaoke_compute_npu_not_offered,
    failed = CoreCommonR.string.karaoke_compute_npu_failed,
    lowMemory = CoreCommonR.string.karaoke_compute_npu_memory,
    download = CoreCommonR.string.karaoke_compute_npu_download,
    retry = CoreCommonR.string.karaoke_compute_npu_retry,
    setupFailed = CoreCommonR.string.karaoke_setup_npu_failed,
    tuningSummary = CoreCommonR.string.karaoke_tuning_summary_npu,
    build = CoreCommonR.string.karaoke_model_npu_build
)

private val GpuTexts = KaraokeAcceleratorTexts(
    label = CoreCommonR.string.karaoke_compute_gpu,
    description = CoreCommonR.string.karaoke_compute_gpu_desc,
    missing = CoreCommonR.string.karaoke_compute_gpu_missing,
    notOffered = CoreCommonR.string.karaoke_compute_gpu_not_offered,
    failed = CoreCommonR.string.karaoke_compute_gpu_failed,
    lowMemory = CoreCommonR.string.karaoke_compute_gpu_memory,
    download = CoreCommonR.string.karaoke_compute_gpu_download,
    retry = CoreCommonR.string.karaoke_compute_gpu_retry,
    setupFailed = CoreCommonR.string.karaoke_setup_gpu_failed,
    tuningSummary = CoreCommonR.string.karaoke_tuning_summary_gpu,
    build = CoreCommonR.string.karaoke_model_gpu_build
)

// 发布页换了权重时旧的仍在用，只是可以下载新的，不算没下载
private fun KaraokeAcceleratorState.waitsForDownload(): Boolean = offered && install != KaraokeInstallState.Installed && !active

internal fun karaokeAcceleratorIssueShown(state: KaraokeUiState): Boolean =
    state.wantsAccelerator && state.accelerated.issue != null

/**
 * 没有可用模型时给不给重试加速处理器
 * 选了 CPU 而本机没有 CPU 版时用的也是它，它出错后同样要能重试，否则只能先去下载 CPU 版
 */
internal fun karaokeSetupOffersRetry(state: KaraokeUiState): Boolean =
    karaokeAcceleratorIssueShown(state) || (state.accelerated.issue != null && state.models.any { it.installed })

/**
 * 还没有可用模型时能不能选处理器：默认只下载加速处理器用的那一版，它装不上时要能改为下载 CPU 版
 * 它已经出过错时下载的就是 CPU 版，只需要重试按钮；有两种加速处理器时，还要能换到另一种
 */
internal fun karaokeSetupOffersCompute(state: KaraokeUiState): Boolean =
    state.accelerated.offered && !state.install.busy && (state.accelerated.issue == null || state.hasTwoAccelerators)

private val KaraokeUiState.hasTwoAccelerators: Boolean
    get() = KaraokeCompute.NPU in computeChoices && KaraokeCompute.GPU in computeChoices

/** 选中的模型还没装时，“模型”里的下载按钮下载的就是加速处理器用的那一版，这里不再放第二个 */
internal fun karaokeOffersAcceleratorDownload(state: KaraokeUiState): Boolean =
    state.wantsAccelerator && state.accelerated.offered &&
        state.install == KaraokeInstallState.Installed && state.accelerated.install != KaraokeInstallState.Installed

/** 还没有可用模型时的说明 */
@StringRes
internal fun karaokeSetupText(state: KaraokeUiState): Int = when {
    state.advice?.supported == false -> CoreCommonR.string.karaoke_blocked_device
    karaokeSetupOffersRetry(state) -> state.accelerated.accelerator.texts.setupFailed
    else -> CoreCommonR.string.karaoke_setup_description
}

@StringRes
internal fun karaokePresetLabel(preset: KaraokeMixPreset): Int = when (preset) {
    KaraokeMixPreset.ACCOMPANIMENT -> CoreCommonR.string.karaoke_preset_accompaniment
    KaraokeMixPreset.GUIDE_VOCAL -> CoreCommonR.string.karaoke_preset_guide
    KaraokeMixPreset.VOCALS_ONLY -> CoreCommonR.string.karaoke_preset_vocals
}

@StringRes
internal fun karaokeTierLabel(tier: KaraokeModelTier): Int = when (tier) {
    KaraokeModelTier.STANDARD -> CoreCommonR.string.karaoke_model_standard
    KaraokeModelTier.ULTRA -> CoreCommonR.string.karaoke_model_ultra
}

@StringRes
internal fun karaokeTierDescription(tier: KaraokeModelTier): Int = when (tier) {
    KaraokeModelTier.STANDARD -> CoreCommonR.string.karaoke_model_standard_desc
    KaraokeModelTier.ULTRA -> CoreCommonR.string.karaoke_model_ultra_desc
}

@StringRes
internal fun karaokeFallbackText(fallback: KaraokeFallback): Int = when (fallback) {
    KaraokeFallback.BATTERY_SAVER -> CoreCommonR.string.karaoke_fallback_battery
    KaraokeFallback.WARM -> CoreCommonR.string.karaoke_fallback_warm
    KaraokeFallback.TOO_SLOW -> CoreCommonR.string.karaoke_fallback_slow
    KaraokeFallback.LOW_MEMORY -> CoreCommonR.string.karaoke_fallback_memory
}

/** 工具栏按钮的外观 */
internal enum class KaraokeButtonTone { OFF, BUSY, ON, BLOCKED }

internal fun karaokeButtonTone(state: KaraokeUiState): KaraokeButtonTone = when {
    !state.enabled -> KaraokeButtonTone.OFF
    state.runtime.status == KaraokeEngineStatus.BLOCKED -> KaraokeButtonTone.BLOCKED
    state.runtime.status == KaraokeEngineStatus.PREPARING -> KaraokeButtonTone.BUSY
    state.runtime.status == KaraokeEngineStatus.CATCHING_UP -> KaraokeButtonTone.BUSY
    else -> KaraokeButtonTone.ON
}
