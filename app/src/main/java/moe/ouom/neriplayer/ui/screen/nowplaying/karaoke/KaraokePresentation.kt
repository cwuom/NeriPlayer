package moe.ouom.neriplayer.ui.screen.nowplaying.karaoke

import androidx.annotation.StringRes
import moe.ouom.neriplayer.data.model.playback.karaoke.KARAOKE_LEVEL_MAX
import moe.ouom.neriplayer.data.model.playback.karaoke.KARAOKE_LEVEL_MIN
import moe.ouom.neriplayer.data.model.playback.karaoke.KARAOKE_LEVEL_UNITY
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeBlocker
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeCompute
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeEngineStatus
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeFallback
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallFailure
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeMixPreset
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeModelTier
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeNpuIssue
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeNpuState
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
    KaraokeCompute.NPU -> CoreCommonR.string.karaoke_compute_npu
    KaraokeCompute.CPU -> CoreCommonR.string.karaoke_compute_cpu
}

/** 选中的芯片是什么、好在哪里；还没下载模型时靠它做决定 */
@StringRes
internal fun karaokeComputeDescription(compute: KaraokeCompute): Int = when (compute) {
    KaraokeCompute.AUTO -> CoreCommonR.string.karaoke_compute_auto_desc
    KaraokeCompute.NPU -> CoreCommonR.string.karaoke_compute_npu_desc
    KaraokeCompute.CPU -> CoreCommonR.string.karaoke_compute_cpu_desc
}

/** 选中的计算方式现在实际会怎样 */
@StringRes
internal fun karaokeComputeNote(state: KaraokeUiState): Int {
    val compute = state.settings.compute
    val npu = state.npu
    return when {
        compute == KaraokeCompute.CPU && npu.active -> CoreCommonR.string.karaoke_compute_cpu_missing
        compute == KaraokeCompute.CPU -> karaokeComputeDescription(compute)
        npu.issue == KaraokeNpuIssue.FAILED -> CoreCommonR.string.karaoke_compute_npu_failed
        npu.issue == KaraokeNpuIssue.LOW_MEMORY -> CoreCommonR.string.karaoke_compute_npu_memory
        npu.waitsForDownload() -> CoreCommonR.string.karaoke_compute_npu_missing
        npu.offered -> karaokeComputeDescription(compute)
        else -> CoreCommonR.string.karaoke_compute_npu_not_offered
    }
}

// 发布页换了 NPU 权重时旧的仍在用，只是可以下载新的，不算没下载
private fun KaraokeNpuState.waitsForDownload(): Boolean = offered && install != KaraokeInstallState.Installed && !active

internal fun karaokeNpuIssueShown(state: KaraokeUiState): Boolean =
    state.settings.compute != KaraokeCompute.CPU && state.npu.issue != null

/**
 * 没有可用模型时给不给重试 NPU
 * 选了 CPU 而本机只有 NPU 版时用的也是 NPU，它出错后同样要能重试，否则只能先去下载 CPU 版
 */
internal fun karaokeSetupOffersNpuRetry(state: KaraokeUiState): Boolean =
    karaokeNpuIssueShown(state) || (state.npu.issue != null && state.models.any { it.installed })

/**
 * 还没有可用模型时能不能选处理器：默认只下载 NPU 版，它装不上时要能改为下载 CPU 版
 * NPU 已经出过错时下载的就是 CPU 版，只需要重试按钮
 */
internal fun karaokeSetupOffersCompute(state: KaraokeUiState): Boolean =
    state.npu.offered && state.npu.issue == null && !state.install.busy

/** 选中的模型还没装时，“模型”里的下载按钮下载的就是 NPU 版，这里不再放第二个 */
internal fun karaokeOffersNpuDownload(state: KaraokeUiState): Boolean =
    state.settings.compute != KaraokeCompute.CPU && state.npu.offered &&
        state.install == KaraokeInstallState.Installed && state.npu.install != KaraokeInstallState.Installed

/** 还没有可用模型时的说明 */
@StringRes
internal fun karaokeSetupText(state: KaraokeUiState): Int = when {
    state.advice?.supported == false -> CoreCommonR.string.karaoke_blocked_device
    karaokeSetupOffersNpuRetry(state) -> CoreCommonR.string.karaoke_setup_npu_failed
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
