package moe.ouom.neriplayer.testutil

import android.app.Activity
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Rect as AndroidRect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.PixelCopy
import android.view.View
import android.view.ViewTreeObserver
import android.view.Window
import androidx.annotation.RequiresApi
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.window.DialogWindowProvider
import androidx.test.platform.graphics.HardwareRendererCompat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/** 截取节点所在窗口，弹窗和底部面板里的节点也可用；返回的位图由调用方负责回收 */
@RequiresApi(Build.VERSION_CODES.Q)
internal fun ComposeContentTestRule.captureCommittedFrame(interaction: SemanticsNodeInteraction): Bitmap {
    val node = interaction.fetchSemanticsNode("capture target is missing")
    val hostView = checkNotNull(node.root as? ViewRootForTest) { "capture target has no Android host view" }.view
    return captureCommittedFrame(hostView, node.boundsInRoot)
}

// 成功返回的位图由调用方负责回收
@RequiresApi(Build.VERSION_CODES.Q)
internal fun ComposeContentTestRule.captureCommittedFrame(hostView: View, boundsInRoot: Rect): Bitmap {
    // 窗口刚建立或换缓冲区时可能还没有可复制的画面，重新提交一帧再取，次数与 Compose 自带截图一致
    repeat(MaxCopyAttempts) {
        captureNextFrame(hostView, boundsInRoot)?.let { return it }
    }
    throw AssertionError("capture window had no content after $MaxCopyAttempts committed frames")
}

/** 窗口没有可复制的画面时返回 null */
@RequiresApi(Build.VERSION_CODES.Q)
private fun ComposeContentTestRule.captureNextFrame(hostView: View, boundsInRoot: Rect): Bitmap? {
    check(Looper.myLooper() != Looper.getMainLooper()) { "capture must run outside the UI thread" }
    val boundsInWindow = AndroidRect(
        boundsInRoot.left.roundToInt(), boundsInRoot.top.roundToInt(),
        boundsInRoot.right.roundToInt(), boundsInRoot.bottom.roundToInt()
    )
    require(!boundsInWindow.isEmpty) { "capture bounds must not be empty" }
    val frameCommitted = CountDownLatch(1)
    var registeredObserver: ViewTreeObserver? = null
    var frameCallback: Runnable? = null
    var frameRegisteredAt = 0L
    val wasDrawingEnabled = HardwareRendererCompat.isDrawingEnabled()
    try {
        if (!wasDrawingEnabled) HardwareRendererCompat.setDrawingEnabled(true)
        val window = runOnUiThread {
            check(hostView.isAttachedToWindow) { "capture host is detached" }
            check(hostView.isHardwareAccelerated) { "capture requires hardware rendering" }
            val window = hostView.hostWindow()
            val location = IntArray(2)
            hostView.getLocationInWindow(location)
            boundsInWindow.offset(location[0], location[1])
            val observer = hostView.viewTreeObserver
            val callback = Runnable {
                Log.i(CaptureLogTag, "frame commit elapsedMs=${TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - frameRegisteredAt)}")
                frameCommitted.countDown()
            }
            registeredObserver = observer
            frameCallback = callback
            observer.registerFrameCommitCallback(callback)
            frameRegisteredAt = System.nanoTime()
            hostView.invalidate()
            window
        }
        // 同步注册后再计提交预算，截图不能推进冻结的 Compose 时钟
        val remainingNanos = TimeUnit.MILLISECONDS.toNanos(FrameCommitTimeoutMs) - (System.nanoTime() - frameRegisteredAt)
        if (!frameCommitted.await(remainingNanos.coerceAtLeast(0L), TimeUnit.NANOSECONDS)) {
            throw AssertionError("capture frame did not commit within $FrameCommitTimeoutMs ms")
        }
        return copyCommittedFrame(window, boundsInWindow)
    } finally {
        try {
            runOnUiThread {
                val observer = registeredObserver
                val callback = frameCallback
                if (observer != null && observer.isAlive && callback != null) {
                    observer.unregisterFrameCommitCallback(callback)
                }
            }
        } finally {
            if (!wasDrawingEnabled) HardwareRendererCompat.setDrawingEnabled(false)
        }
    }
}

private fun copyCommittedFrame(window: Window, boundsInWindow: AndroidRect): Bitmap? {
    val bitmap = Bitmap.createBitmap(boundsInWindow.width(), boundsInWindow.height(), Bitmap.Config.ARGB_8888)
    val copyFinished = CountDownLatch(1)
    val ownership = Any()
    var abandoned = false
    var completed = false
    var copyResult = PixelCopy.ERROR_UNKNOWN
    try {
        PixelCopy.request(window, boundsInWindow, bitmap, { result ->
            synchronized(ownership) {
                copyResult = result
                completed = true
                // 超时后仍可能有异步写入，等复制回调再回收目标
                if (abandoned) bitmap.recycle()
            }
            copyFinished.countDown()
        }, Handler(Looper.getMainLooper()))
    } catch (failure: Throwable) {
        bitmap.recycle()
        throw failure
    }
    try {
        if (!copyFinished.await(PixelCopyTimeoutMs, TimeUnit.MILLISECONDS)) {
            throw AssertionError("capture PixelCopy did not complete within $PixelCopyTimeoutMs ms")
        }
        if (copyResult == PixelCopy.ERROR_SOURCE_NO_DATA) {
            bitmap.recycle()
            return null
        }
        if (copyResult != PixelCopy.SUCCESS) throw AssertionError("capture PixelCopy failed: $copyResult")
        return bitmap
    } catch (failure: Throwable) {
        synchronized(ownership) {
            abandoned = true
            if (completed) bitmap.recycle()
        }
        throw failure
    }
}

private fun View.hostWindow(): Window {
    // 弹窗内容画在自己的窗口里，从 Activity 窗口只能截到它后面的画面
    var ancestor: Any? = this
    while (ancestor is View) {
        if (ancestor is DialogWindowProvider) return ancestor.window
        ancestor = ancestor.parent
    }
    var hostContext = context
    while (hostContext is ContextWrapper) {
        if (hostContext is Activity) return hostContext.window
        hostContext = hostContext.baseContext
    }
    error("capture host does not have an Activity window")
}

private const val CaptureLogTag = "CommittedFrameCapture"
private const val FrameCommitTimeoutMs = 5_000L
// 键盘启动时渲染线程一帧可占用三秒以上，复制请求要排在这些帧之后
private const val PixelCopyTimeoutMs = 5_000L
private const val MaxCopyAttempts = 3
