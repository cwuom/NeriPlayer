@file:Suppress("PackageDirectoryMismatch")

package moe.ouom.neriplayer.kmp.jdk

import kotlinx.cinterop.autoreleasepool
import platform.Foundation.NSThread

fun interface Runnable {
    fun run()
}

class Thread(@Suppress("UNUSED_PARAMETER") group: Nothing?, private val task: Runnable, private val name: String, private val stackBytes: Long) {
    constructor(task: Runnable, name: String) : this(null, task, name, 0)
    constructor(task: Runnable) : this(task, "neri")

    /** 应用退出时线程不会拖住它，和这个开关打开时一样 */
    var isDaemon = true

    fun start() {
        val native = NSThread { autoreleasepool { task.run() } }
        native.name = name
        if (stackBytes > 0) native.stackSize = stackBytes.toULong()
        native.start()
    }

    companion object {
        fun sleep(ms: Long) = NSThread.sleepForTimeInterval(ms / 1000.0)
    }
}

/** 每条线程各存各的，线程结束时一起放掉 */
class ThreadLocal<T : Any> {
    @Suppress("UNCHECKED_CAST")
    fun get(): T? = slots[this] as T?

    fun set(value: T) { slots[this] = value }
}

@kotlin.native.concurrent.ThreadLocal
private val slots = HashMap<Any, Any>()
