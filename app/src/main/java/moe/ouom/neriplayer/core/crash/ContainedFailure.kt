package moe.ouom.neriplayer.core.crash

import android.database.SQLException
import android.database.sqlite.SQLiteFullException
import java.io.IOException
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootUnavailableException

private const val MAX_CAUSE_DEPTH = 8

/**
 * 存储写满、读写出错、目录权限被收回是设备环境的问题，后台协程撞上时记录下来即可，不必带走整个应用
 * 其余异常说明代码有错，仍按崩溃处理，不能悄悄吞掉
 */
internal fun Throwable.isStorageFailure(): Boolean = causes().any { cause ->
    cause is IOException || cause is SQLException || cause is SecurityException ||
        cause is ManagedDownloadRootUnavailableException
}

internal fun Throwable.isStorageFull(): Boolean = causes().any { cause ->
    cause is SQLiteFullException || cause.message?.contains("ENOSPC") == true ||
        cause.message?.contains("No space left on device") == true
}

/**
 * 协程没人接的异常由所在线程的处理器收尾，处理完线程照常运行；线程自己抛出的异常则会让它退出
 * 后者不能放过：主线程的消息循环已经断开，留下来只是一个卡死的界面
 */
internal fun isCurrentThreadDying(stack: Array<StackTraceElement> = Throwable().stackTrace): Boolean =
    stack.any { it.className == "java.lang.Thread" && it.methodName == "dispatchUncaughtException" }

private fun Throwable.causes(): Sequence<Throwable> = generateSequence(this, Throwable::cause).take(MAX_CAUSE_DEPTH)
