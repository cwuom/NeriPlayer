package moe.ouom.neriplayer.testutil

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.rules.TestWatcher
import org.junit.runner.Description

/** 标在测试方法上，这个测试用系统设置里的大字体跑 */
@Target(AnnotationTarget.FUNCTION)
internal annotation class SystemFontScale(val value: Float)

/**
 * 弹窗是另外的窗口，页面里改的 LocalDensity 传不进去，大字体只能从系统设置来
 *
 * 要排在启动 Activity 的规则前面，免得 Activity 开着时因为换字体重建
 */
internal class SystemFontScaleRule : TestWatcher() {
    private var original: String? = null
    private var effective = 1f
    private val resources get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext.resources

    override fun starting(description: Description) {
        val scale = description.getAnnotation(SystemFontScale::class.java)?.value ?: return
        val previous = shell("settings get system font_scale")
        check(previous == "null" || previous.toFloatOrNull()?.let { it > 0f } == true) { "未知的字体大小，不能安全恢复: $previous" }
        original = previous
        // 没存过这个设置的设备，默认字体不一定是 1 倍
        effective = resources.configuration.fontScale
        shell("settings put system font_scale $scale")
        awaitFontScale(scale)
    }

    override fun finished(description: Description) {
        val previous = original ?: return
        if (previous == "null") shell("settings delete system font_scale")
        else shell("settings put system font_scale $previous")
        assertEquals("系统字体设置必须恢复原值", previous, shell("settings get system font_scale"))
        awaitFontScale(effective)
        original = null
    }

    private fun awaitFontScale(expected: Float) {
        val deadline = SystemClock.uptimeMillis() + 10_000L
        while (resources.configuration.fontScale != expected && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(50L)
        assertEquals("系统字体大小没有生效", expected, resources.configuration.fontScale, 0.001f)
    }

    private fun shell(command: String): String = ParcelFileDescriptor.AutoCloseInputStream(
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
    ).bufferedReader().use { it.readText().trim() }
}
