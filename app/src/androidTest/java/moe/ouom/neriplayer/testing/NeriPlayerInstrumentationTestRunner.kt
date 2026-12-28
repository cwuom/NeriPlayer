package moe.ouom.neriplayer.testing

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import androidx.test.runner.AndroidJUnitRunner
import moe.ouom.neriplayer.core.startup.app.InstrumentationTestRuntime
import moe.ouom.neriplayer.testutil.SoftwareKeyboardPreference

class NeriPlayerInstrumentationTestRunner : AndroidJUnitRunner() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(withAdditionalExcludedTestClass(arguments))
    }

    override fun newApplication(
        cl: ClassLoader,
        className: String,
        context: Context
    ): Application {
        InstrumentationTestRuntime.markActive()
        return super.newApplication(cl, className, context)
    }

    override fun finish(resultCode: Int, results: Bundle?) {
        val report = results ?: Bundle()
        val failure = runCatching { SoftwareKeyboardPreference.restore() }.exceptionOrNull()
        // 恢复失败也要照常上报已有的测试结果，再把整轮标记为失败
        if (failure != null) report.putString("shortMsg", "软键盘设置没有恢复: $failure")
        super.finish(if (failure == null) resultCode else Activity.RESULT_CANCELED, report)
    }
}

internal fun withAdditionalExcludedTestClass(arguments: Bundle?): Bundle {
    val merged = arguments?.let(::Bundle) ?: Bundle()
    val additional = listOf("neriplayerAdditionalExcludedClass", "neriplayerAdditionalExcludedClass2")
        .map { key ->
            val value = merged.getString(key).orEmpty().trim()
            merged.remove(key)
            value
        }.filter(String::isNotEmpty)
    if (additional.isNotEmpty()) {
        // AGP 会按逗号拆分参数，在设备端合并才能保留完整排除列表
        val excluded = merged.getString("notClass").orEmpty().split(',')
            .map(String::trim)
            .filter(String::isNotEmpty)
        merged.putString("notClass", (excluded + additional).distinct().joinToString(","))
    }
    return merged
}
