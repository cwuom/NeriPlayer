package moe.ouom.neriplayer.testutil

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.Settings
import android.view.Choreographer
import android.view.View
import android.view.accessibility.AccessibilityWindowInfo
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.RootMatchers.withDecorView
import androidx.test.espresso.matcher.ViewMatchers.isRoot
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicInteger
import org.hamcrest.Matchers.allOf
import org.hamcrest.Matchers.sameInstance

private const val KeyboardShownTimeoutMs = 10_000L
private const val KeyboardClosedTimeoutMs = 15_000L

// 键盘离开后浮窗还要重新排版，慢模拟器的一帧就可能超过固定时间，所以时间、采样次数和真实帧数都要满足
private const val StableDurationMs = 150L
private const val StableSteps = 3

// 输入法自己输出的状态：键盘窗口是否显示；有硬件键盘时是否仍然显示，0 表示还没有读过设置，2 表示显示
private val InputMethodWindow = Regex("""mWindowVisible=(true|false)""")
private val ShowWithHardKeyboard = Regex("""mShowImeWithHardKeyboard=(\d)""")

/**
 * 收起节点所在弹窗的键盘，等输入法处理完、键盘窗口离开屏幕、节点也停下之后再返回
 *
 * Espresso 的 closeSoftKeyboard 收到答复后只再等 300 毫秒，慢模拟器上键盘窗口这时可能还在屏幕上，
 * 紧接着的触摸会落到键盘上，返回键也可能被输入法接走
 *
 * 输入框一直保持着焦点时，重新填写不会再请求显示键盘，[keyboardRequested] 传 false 可以省去等键盘出现的时间
 */
internal fun ComposeTestRule.closeKeyboardAndSettle(node: SemanticsNodeInteraction, keyboardRequested: Boolean = true) {
    val window = checkNotNull(node.fetchSemanticsNode().root as? ViewRootForTest) { "收起键盘需要 Android Compose 宿主" }
        .view.rootView
    // 键盘还没显示就要求收起时，输入法之后仍会补做显示的步骤并接管返回键，窗口却始终看不到
    // 等到最后也没有出现就照常收起，键盘如果更晚才来，触摸或返回键会落空，测试自己的检查会失败，不会误通过
    if (keyboardRequested && softwareKeyboardExpected()) awaitInputMethodWindow(visible = true, KeyboardShownTimeoutMs)
    // 明确指定节点自己的弹窗，默认规则会在弹窗拿到焦点之前选中背后的 Activity
    onView(isRoot()).inRoot(allOf(isDialog(), withDecorView(sameInstance(window)))).perform(closeSoftKeyboard())
    if (!awaitInputMethodWindow(visible = false, KeyboardClosedTimeoutMs)) throw AssertionError("输入法没有完成收起")
    awaitKeyboardClosed(node, window)
}

/** 模拟器带硬件键盘时，输入法按自己读到的设置决定是否显示，设置变更可能晚十秒才通知到它 */
private fun softwareKeyboardExpected(): Boolean {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val configuration = context.resources.configuration
    if (configuration.keyboard == Configuration.KEYBOARD_NOKEYS ||
        configuration.hardKeyboardHidden == Configuration.HARDKEYBOARDHIDDEN_YES) return true
    return when (ShowWithHardKeyboard.find(dumpInputMethod())?.groupValues?.get(1)) {
        "1" -> false
        "2" -> true
        else -> Settings.Secure.getInt(context.contentResolver, "show_ime_with_hard_keyboard", 0) == 1
    }
}

private fun ComposeTestRule.awaitInputMethodWindow(visible: Boolean, timeoutMs: Long): Boolean = try {
    waitUntil(conditionDescription = "Input method window visible=$visible", timeoutMillis = timeoutMs) {
        // 输入法繁忙时可能暂时读不到，不能把读不到当成已经收起
        InputMethodWindow.find(dumpInputMethod())?.groupValues?.get(1) == visible.toString()
    }
    true
} catch (_: ComposeTimeoutException) {
    false
}

private fun dumpInputMethod(): String = ParcelFileDescriptor.AutoCloseInputStream(
    InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("dumpsys input_method")
).bufferedReader().use { it.readText() }

private fun ComposeTestRule.awaitKeyboardClosed(node: SemanticsNodeInteraction, window: View) {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val automation = instrumentation.uiAutomation
    val originalFlags = automation.serviceInfo.flags
    var previous: Rect? = null
    var stableSince = 0L
    var stableSinceFrame = 0
    var stableSamples = 0
    var lastState = "尚未取得窗口坐标"
    val frames = AtomicInteger()
    val frameCounter = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            frames.incrementAndGet()
            Choreographer.getInstance().postFrameCallback(this)
        }
    }
    try {
        instrumentation.runOnMainSync { Choreographer.getInstance().postFrameCallback(frameCounter) }
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        waitUntil(conditionDescription = "Keyboard closed and node settled", timeoutMillis = KeyboardClosedTimeoutMs) {
            val current = node.fetchSemanticsNode()
            // 坐标和键盘状态在主线程一次读完，避免和正在进行的排版拼成半帧结果
            val (bounds, keyboardInsets) = runOnUiThread {
                val view = (current.root as ViewRootForTest).view
                // 每次取节点都会重新查找，窗口换了就不能沿用原来的结论
                check(view.rootView === window) { "收起键盘时节点换到了另一个窗口" }
                val x = current.positionOnScreen.x.toInt()
                val y = current.positionOnScreen.y.toInt()
                // Android 10 及以下的 IME 可见性是推算值，只看实际的输入法窗口
                Rect(x, y, x + current.size.width, y + current.size.height) to
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                        ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == true)
            }
            val keyboardWindow = automation.windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            val closed = !keyboardWindow && !keyboardInsets
            val now = SystemClock.uptimeMillis()
            val frame = frames.get()
            if (previous == bounds) {
                stableSamples++
            } else {
                stableSince = now
                stableSinceFrame = frame
                stableSamples = 0
            }
            // 键盘离开之前的坐标不能算进稳定时间，浮窗在键盘离开之后才移动
            previous = bounds.takeIf { closed }
            lastState = "screen=$bounds keyboardWindow=$keyboardWindow keyboardInsets=$keyboardInsets " +
                "stableMs=${now - stableSince} stableFrames=${frame - stableSinceFrame} stableSamples=$stableSamples"
            closed && now - stableSince >= StableDurationMs && stableSamples >= StableSteps &&
                frame - stableSinceFrame >= StableSteps
        }
    } catch (e: ComposeTimeoutException) {
        throw AssertionError("键盘没有收起或浮窗没有停下 ($lastState)", e)
    } finally {
        instrumentation.runOnMainSync { Choreographer.getInstance().removeFrameCallback(frameCounter) }
        automation.serviceInfo = automation.serviceInfo.apply { flags = originalFlags }
    }
}
