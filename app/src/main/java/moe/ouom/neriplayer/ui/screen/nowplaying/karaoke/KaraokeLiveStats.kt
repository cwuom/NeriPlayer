package moe.ouom.neriplayer.ui.screen.nowplaying.karaoke

import android.os.Process
import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeRuntimeStats
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeUiState
import kotlin.math.roundToInt
import moe.ouom.neriplayer.common.R as CoreCommonR

private const val NOTHING = "—"
private const val CPU_SAMPLE_MS = 2_000L
/** 每隔几秒才算一段，看得太短数字会忽高忽低 */
private const val CPU_WINDOW_MS = 16_000L

/** 最近一段时间整个应用占用的 CPU，100% 表示所有核心都满载 */
internal class AppCpuUsage(private val processors: Int) {
    private class Sample(val wallMs: Long, val cpuMs: Long)

    private val samples = ArrayDeque<Sample>()

    /** 只有一次读数时还算不出来，返回 null */
    fun add(wallMs: Long, cpuMs: Long): Int? {
        samples.addLast(Sample(wallMs, cpuMs))
        while (samples.size > 2 && wallMs - samples[1].wallMs >= CPU_WINDOW_MS) samples.removeFirst()
        val elapsed = wallMs - samples.first().wallMs
        if (elapsed <= 0L) return null
        val share = (cpuMs - samples.first().cpuMs) * 100.0 / (elapsed * processors)
        return share.roundToInt().coerceIn(0, 100)
    }
}

/** 只在界面上显示时才采样 */
@Composable
private fun appCpuPercent(): Int? {
    val percent by produceState<Int?>(null) {
        val usage = AppCpuUsage(Runtime.getRuntime().availableProcessors().coerceAtLeast(1))
        while (true) {
            value = usage.add(SystemClock.elapsedRealtime(), Process.getElapsedCpuTime())
            delay(CPU_SAMPLE_MS)
        }
    }
    return percent
}

/** 占用状态：正在用哪个处理器、它有多忙、占多少内存，以及跑得够不够快 */
@Composable
internal fun KaraokeLiveStats(state: KaraokeUiState) {
    val runtime = state.runtime
    val measured = state.enabled && runtime.speedFactor > 0f
    // 空闲卸载后模型已经不在内存里，留下的速度只是上次的记录，不代表现在的处理器配置
    val computing = measured && !runtime.reused && runtime.activeModelId.isNotEmpty()
    val reused = state.enabled && runtime.reused
    // 直接用了保存的结果，没有计算可言
    val idle = if (reused) NOTHING else stringResource(CoreCommonR.string.karaoke_stat_none)
    val cpu = appCpuPercent()
    Column(
        modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 4.dp, bottom = 16.dp).testTag("karaokeLiveStats"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        KaraokeStatRow(
            stringResource(CoreCommonR.string.karaoke_stat_processor) to when {
                reused -> stringResource(CoreCommonR.string.karaoke_stat_reused)
                computing -> processorText(state)
                else -> idle
            },
            stringResource(CoreCommonR.string.karaoke_stat_busy) to
                if (computing) stringResource(CoreCommonR.string.karaoke_stat_percent, runtime.busyPercent) else idle
        )
        KaraokeStatRow(
            stringResource(CoreCommonR.string.karaoke_stat_memory) to
                if (state.enabled && runtime.memoryMb > 0) stringResource(CoreCommonR.string.karaoke_stat_memory_value, runtime.memoryMb) else idle,
            stringResource(CoreCommonR.string.karaoke_stat_app_cpu) to
                if (state.enabled && cpu != null) stringResource(CoreCommonR.string.karaoke_stat_percent, cpu) else idle
        )
        KaraokeStatRow(
            stringResource(CoreCommonR.string.karaoke_stat_speed) to
                if (computing) speedText(runtime) else idle,
            stringResource(CoreCommonR.string.karaoke_stat_buffer) to
                if (measured || reused) bufferText(runtime) else idle
        )
    }
}

@Composable
private fun processorText(state: KaraokeUiState): String = when {
    state.runtime.accelerator != state.activeAccelerator -> stringResource(CoreCommonR.string.karaoke_stat_processor_switching)
    else -> state.activeAccelerator?.let { stringResource(it.texts.label) }
        ?: stringResource(CoreCommonR.string.karaoke_stat_processor_cpu, state.runtime.threads)
}

@Composable
private fun speedText(runtime: KaraokeRuntimeStats): String =
    stringResource(CoreCommonR.string.karaoke_stat_speed_value, formatKaraokeDecimal(runtime.speedFactor))

@Composable
private fun bufferText(runtime: KaraokeRuntimeStats): String =
    stringResource(CoreCommonR.string.karaoke_stat_buffer_value, formatKaraokeDecimal(runtime.bufferedSeconds))

@Composable
private fun KaraokeStatRow(vararg stats: Pair<String, String>) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        stats.forEach { (label, value) -> KaraokeStat(label, value, Modifier.weight(1f)) }
    }
}

@Composable
private fun KaraokeStat(label: String, value: String, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.SemiBold
        )
    }
}
