package moe.ouom.neriplayer.core.download.manager.state

import java.util.concurrent.atomic.AtomicBoolean

/** 进程内单飞标记：[tryBegin] 用 CAS 抢占，抢到的一方负责 [finish] */
internal class SingleFlightFlag {
    private val active = AtomicBoolean(false)

    val isActive: Boolean
        get() = active.get()

    fun tryBegin(): Boolean = active.compareAndSet(false, true)

    fun finish() {
        active.set(false)
    }
}
