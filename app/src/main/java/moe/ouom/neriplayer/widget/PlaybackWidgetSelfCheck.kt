package moe.ouom.neriplayer.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.ContextWrapper
import android.view.View
import android.widget.FrameLayout
import android.widget.RemoteViews
import androidx.annotation.LayoutRes
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.presentation.widget.PlaybackWidgetState

/**
 * 桌面加载小部件失败时只写自己进程的日志，应用收不到，荣耀上的报错因此一直查不到原因。
 * 荣耀上放置小部件后，在应用里照桌面的方式加载一遍，把失败的布局和异常记进应用日志。
 * 只用来排查：在后台做，用固定的示例内容，不影响发给桌面的更新；这里成功也不代表桌面一定成功。
 */
internal object PlaybackWidgetSelfCheck {
    private const val TAG = "NERI-Widget"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))

    fun start(context: Context, appWidgetId: Int, @LayoutRes layoutRes: Int, transparent: Boolean) {
        if (!PlaybackWidgetHostCompat.usesSingleRemoteViews) return
        val appContext = context.applicationContext
        scope.launch { check(appContext, appWidgetId, layoutRes, transparent) }
    }

    /** 全部加载成功才返回 true，自己出错也只记日志。 */
    internal fun check(context: Context, appWidgetId: Int, @LayoutRes layoutRes: Int, transparent: Boolean): Boolean =
        runCatching {
            val appWidgetManager = AppWidgetManager.getInstance(context)
            val size = playbackWidgetSizeFromOptions(
                options = appWidgetManager.getAppWidgetOptions(appWidgetId),
                hasProgress = layoutRes == R.layout.widget_playback_4x2,
                isStrip = layoutRes == R.layout.widget_playback_4x1,
            )
            // 依次是桌面的首帧、普通布局（对照用）、真正发给桌面的更新
            val initialLayout = appWidgetManager.getAppWidgetInfo(appWidgetId)?.initialLayout ?: layoutRes
            val plain = listOf(initialLayout, layoutRes).distinct().map { layout ->
                loads(context, name(context, layout), size) { RemoteViews(context.packageName, layout) }
            }
            val update = PlaybackWidgetUpdater.buildRemoteViewsForSizes(context, layoutRes,
                PlaybackWidgetState.idle(context), buildPlaybackWidgetVisuals(null), listOf(size),
                transparent = transparent)
            loads(context, "update with ${name(context, update.layoutId)}, transparent=$transparent", size) { update } &&
                plain.all { it }
        }.onFailure { error ->
            NPLogger.w(TAG, "Widget self-check could not run", error)
        }.getOrDefault(false)

    internal fun loads(context: Context, name: String, size: PlaybackWidgetSize, views: () -> RemoteViews): Boolean {
        val label = "$name, size=${size.widthDp}x${size.heightDp}"
        return runCatching {
            val launcher = OtherAppContext(context)
            val density = context.resources.displayMetrics.density
            val width = (size.widthDp * density).roundToInt()
            val height = (size.heightDp * density).roundToInt()
            views().apply(launcher, FrameLayout(launcher)).apply {
                measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                layout(0, 0, width, height)
            }
        }.onSuccess {
            NPLogger.i(TAG, "Widget self-check passed: $label")
        }.onFailure { error ->
            NPLogger.w(TAG, "Widget self-check failed: $label", error)
        }.isSuccess
    }

    private fun name(context: Context, @LayoutRes layout: Int): String = context.resources.getResourceEntryName(layout)

    /** 包名和播放器不一样时，RemoteViews 才会像在桌面里那样重新打开播放器的资源来加载布局。 */
    private class OtherAppContext(base: Context) : ContextWrapper(base) {
        override fun getPackageName(): String = "android"
    }
}
