package moe.ouom.neriplayer.ui.screen.mod.snack

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.PixelFormat
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.findViewTreeViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.findViewTreeSavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import moe.ouom.neriplayer.ui.feedback.SnackbarRoom

/**
 * 贴在屏幕底部、盖在弹窗上面的一条。它不接键盘，外面的地方照样点得到下面的弹窗
 *
 * [lift] 是离底边多远。这里不能用 `Popup`，它会在弹窗的内容里多占一个位置，带间距的一行会跟着动一下
 */
@Composable
internal fun SnackbarWindow(lift: () -> Int, room: SnackbarRoom, content: @Composable () -> Unit) {
    val owner = LocalView.current
    val parent = rememberCompositionContext()
    val latest by rememberUpdatedState(content)
    val window = remember(owner, parent) { owner.context.findActivity()?.let { FloatingStrip(it, owner, parent) { latest() } } } ?: return
    DisposableEffect(window) {
        window.show(lift() - room.belowWindow())
        onDispose(window::close)
    }
    LaunchedEffect(window) { snapshotFlow { lift() - room.belowWindow() }.collect(window::raise) }
}

/** 老系统会先把窗口放在导航栏和键盘的上面，这一段不用再让一次 */
private fun SnackbarRoom.belowWindow(): Int = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) system else 0

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private class FloatingStrip(activity: Activity, owner: View, parent: CompositionContext, content: @Composable () -> Unit) {
    private val manager = activity.windowManager
    private val view = ComposeView(owner.context).apply {
        setViewTreeLifecycleOwner(owner.findViewTreeLifecycleOwner())
        setViewTreeViewModelStoreOwner(owner.findViewTreeViewModelStoreOwner())
        setViewTreeSavedStateRegistryOwner(owner.findViewTreeSavedStateRegistryOwner())
        setParentCompositionContext(parent)
        setContent(content)
    }
    private val place = WindowManager.LayoutParams(
        widthOn(activity), ViewGroup.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.TYPE_APPLICATION,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) fitInsetsTypes = 0
    }

    /** 平板上只要中间那一段，两边留给下面的弹窗 */
    private fun widthOn(activity: Activity): Int {
        val widest = (SnackbarMaxWidth.value * activity.resources.displayMetrics.density).toInt()
        return if (activity.window.decorView.width > widest) widest else ViewGroup.LayoutParams.MATCH_PARENT
    }

    fun show(lift: Int) {
        place.y = lift.coerceAtLeast(0)
        try {
            manager.addView(view, place)
        } catch (_: WindowManager.BadTokenException) {
            // 界面正好在关，没有地方可以放了
        }
    }

    fun raise(lift: Int) {
        if (!view.isAttachedToWindow || place.y == lift) return
        place.y = lift.coerceAtLeast(0)
        manager.updateViewLayout(view, place)
    }

    fun close() {
        view.disposeComposition()
        if (view.parent != null || view.isAttachedToWindow) manager.removeViewImmediate(view)
    }
}
