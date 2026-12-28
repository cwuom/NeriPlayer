package moe.ouom.neriplayer.testutil

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.rules.ExternalResource

/** 带硬件键盘的模拟器默认不弹软键盘，使用本规则的测试总能得到真实键盘 */
internal class SoftwareKeyboardRule : ExternalResource() {
    var originalPreference: String = "not captured"
        private set

    override fun before() {
        originalPreference = SoftwareKeyboardPreference.enableForRun()
    }
}

/**
 * 整轮测试只改写一次软键盘设置，由测试运行器在结束时恢复
 *
 * 输入法监听这个设置，收到变更会拆掉并重建键盘。系统对后台进程推迟约 10 秒才通知，
 * 如果每个测试各自改写再恢复，前一个测试的变更就会在后面某个测试操作键盘的途中生效
 */
internal object SoftwareKeyboardPreference {
    private const val Setting = "show_ime_with_hard_keyboard"
    private const val DeliveryTimeoutMs = 20_000L

    // InputMethodService.SettingsObserver 记住的值，0 表示还没有读过设置
    private const val ImeStateDisabled = "1"
    private const val ImeStateEnabled = "2"
    private val ImeState = Regex("""mShowImeWithHardKeyboard=(\d)""")

    private var original: String? = null

    /** 返回改写之前的原值，供失败诊断使用 */
    @Synchronized
    fun enableForRun(): String {
        val current = read()
        check(current in setOf("null", "0", "1")) { "未知的软键盘设置，不能安全恢复: $current" }
        val previous = original ?: current.also { original = it }
        if (current != "1") {
            // 硬件键盘策略属于模拟器环境，不能决定真实 IME 回归是否执行
            shell("settings put secure $Setting 1")
            assertEquals("软键盘测试前置必须生效，原值=$previous", "1", read())
            awaitInputMethodState(ImeStateEnabled)
        }
        return previous
    }

    @Synchronized
    fun restore() {
        val previous = original ?: return
        original = null
        if (previous == "1") return
        if (previous == "null") shell("settings delete secure $Setting")
        else shell("settings put secure $Setting $previous")
        assertEquals("软键盘设置必须恢复原值", previous, read())
        // 紧接着再跑一轮时，迟到的恢复通知同样会打断下一轮的键盘
        awaitInputMethodState(ImeStateDisabled)
    }

    private fun awaitInputMethodState(expected: String) {
        val deadline = SystemClock.uptimeMillis() + DeliveryTimeoutMs
        var state: String?
        do {
            // 输入法繁忙时可能暂时读不到，不能把读不到当成已经生效
            state = ImeState.find(shell("dumpsys input_method"))?.groupValues?.get(1)
            if (state == expected) return
            SystemClock.sleep(200L)
        } while (SystemClock.uptimeMillis() < deadline)
        // 第三方输入法可能一直不输出这个状态，等待时间已超过系统的推迟时间，可以继续
        Log.w("SoftwareKeyboard", "input method did not confirm the setting: expected=$expected, state=$state")
    }

    private fun read(): String = shell("settings get secure $Setting")

    private fun shell(command: String): String = ParcelFileDescriptor.AutoCloseInputStream(
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
    ).bufferedReader().use { it.readText().trim() }
}
