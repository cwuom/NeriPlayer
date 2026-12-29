package moe.ouom.neriplayer.ui.effect.glass.adaptive

import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.view.FrameMetrics
import android.view.ViewTreeObserver
import android.view.Window
import androidx.activity.compose.LocalActivity
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlin.math.max
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.collectLatest

/** 模糊露在外面时看看 GPU 跟不跟得上，等界面看不见了再换成合适的画质 */
@Composable
internal fun AdaptiveBlurEffect(
    adaptive: AdaptiveBlurQuality,
    conditions: BlurConditions,
    blurOnScreen: () -> Boolean
) {
    val activity = LocalActivity.current ?: return
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        // 旋转和换语言也会走到停止，但新界面马上就出现
        if (!activity.isChangingConfigurations) adaptive.switchWhileHidden()
    }
    LaunchedEffect(adaptive, conditions.chosenByUser) {
        adaptive.awaitRestored()
        if (conditions.chosenByUser == true) adaptive.forget()
    }
    // 整屏模糊从安卓 13 开始才有
    if (conditions.measurable && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        MeasureBlurEffect(adaptive, activity.window, conditions.enhanced, blurOnScreen)
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Composable
private fun MeasureBlurEffect(
    adaptive: AdaptiveBlurQuality,
    window: Window,
    enhanced: Boolean,
    blurOnScreen: () -> Boolean
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latestBlurOnScreen by rememberUpdatedState(blurOnScreen)
    LaunchedEffect(adaptive, window, enhanced, lifecycle) {
        adaptive.awaitRestored()
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            snapshotFlow { latestBlurOnScreen() }.collectLatest { onScreen ->
                if (!onScreen) return@collectLatest
                adaptive.keepMeasuring(
                    load = BlurLoad(maxRefreshRate(window), enhanced),
                    nextScroll = { provenHz -> awaitScrollAbove(window, provenHz) },
                    watch = { judge -> watchGpu(window, judge) }
                )
            }
        }
    }
}

/** 模式列表是空的或者漏了正在用的那一档时，至少要量到正在用的刷新率，不然就成了哪一档都不用量 */
private fun maxRefreshRate(window: Window): Float {
    val display = window.decorView.display ?: return 0f
    return max(display.refreshRate, display.supportedModes.maxOfOrNull { it.refreshRate } ?: 0f)
}

/** Compose 滚动时也会通知窗口的滚动监听；不滚的时候这里什么开销都没有 */
private suspend fun awaitScrollAbove(window: Window, provenHz: Float) {
    val decor = window.decorView
    val scrolled = CompletableDeferred<Unit>()
    val listener = ViewTreeObserver.OnScrollChangedListener {
        val refreshRateHz = decor.display?.refreshRate ?: 0f
        if (refreshRateHz > provenHz + SAME_RATE_TOLERANCE_HZ) scrolled.complete(Unit)
    }
    decor.viewTreeObserver.addOnScrollChangedListener(listener)
    try {
        scrolled.await()
    } finally {
        decor.viewTreeObserver.removeOnScrollChangedListener(listener)
    }
}

/** 把窗口画出来的每一帧交给 [judge]，有结论就摘掉监听 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private suspend fun watchGpu(window: Window, judge: GpuFrameJudge): GpuVerdict {
    val display = window.decorView.display ?: return GpuVerdict.Unknown
    val verdict = CompletableDeferred<GpuVerdict>()
    val listener = Window.OnFrameMetricsAvailableListener { _, frame, _ ->
        // 窗口刚摆好的第一帧总是慢的，不代表平时
        if (frame.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 0L) {
            judge.onFrame(
                vsyncNanos = frame.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP),
                gpuNanos = frame.getMetric(FrameMetrics.GPU_DURATION),
                refreshRateHz = display.refreshRate
            )?.let(verdict::complete)
        }
    }
    val thread = HandlerThread("blur-gpu-watch", Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
    return try {
        window.addOnFrameMetricsAvailableListener(listener, Handler(thread.looper))
        verdict.await()
    } finally {
        // 窗口没有硬件加速时其实没有挂上，摘的时候会抛异常
        runCatching { window.removeOnFrameMetricsAvailableListener(listener) }
        thread.quitSafely()
    }
}
