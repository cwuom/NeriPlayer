package moe.ouom.neriplayer.core.player.debug

import android.app.Application
import android.content.pm.ApplicationInfo
import android.os.Looper
import moe.ouom.neriplayer.common.logging.NPLogger

/**
 * PlayerManager 的状态默认只在主线程修改，以前只靠约定；可调试构建发现越界时记录带栈错误，
 * release 构建不检查也不会因此崩溃，测试可把 [onViolation] 换成直接抛出
 */
internal object PlayerMainThreadContract {
    @Volatile
    var enabled = false

    @Volatile
    var isMainThread: () -> Boolean = { Looper.myLooper() == Looper.getMainLooper() }

    @Volatile
    var onViolation: (IllegalStateException) -> Unit = { violation ->
        NPLogger.e("NERI-PlayerThread", violation.message.orEmpty(), violation)
    }

    fun enableFor(app: Application) {
        enabled = (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }

    fun check(entry: String) {
        if (!enabled || isMainThread()) return
        onViolation(
            IllegalStateException(
                "PlayerManager.$entry must run on the main thread, but ran on ${Thread.currentThread().name}"
            )
        )
    }
}
