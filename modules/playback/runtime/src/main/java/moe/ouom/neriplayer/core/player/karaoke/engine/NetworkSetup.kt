package moe.ouom.neriplayer.core.player.karaoke.engine

import moe.ouom.neriplayer.core.player.karaoke.KaraokeModelSpec
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * 在自己的线程上准备一个要先在手机上编译的网络
 * 编译可能要几分钟，又没法中途停下；推理线程一起等的话，用户等不及换回 CPU 也没有用
 * 不要了的网络编译完就放掉，编译结果留在磁盘上，下次很快就能用
 */
internal class NetworkSetup(
    val model: KaraokeModelSpec,
    private val create: () -> VocalSeparator?,
    /** 不管成没成、还要不要都会在准备线程上调用 */
    private val onFinished: () -> Unit
) {
    private val lock = Any()
    private var result: Result<VocalSeparator?>? = null
    private var dropped = false
    private var running = false
    private val work = Runnable(::run)

    val finished: Boolean get() = synchronized(lock) { result != null }

    /** 正在准备，或者不要了但还没放掉；它这时还占着内存和尝试记录 */
    val busy: Boolean get() = synchronized(lock) { running }

    fun start() = apply { Worker.execute(work) }

    private fun run() {
        synchronized(lock) {
            if (dropped) return
            running = true
        }
        val made = runCatching(create)
        val unwanted = synchronized(lock) {
            if (!dropped) result = made
            dropped
        }
        // 没人要的也在这个线程上放掉，做完才轮到下一个：它们共用一份尝试记录
        if (unwanted) release(made)
        synchronized(lock) { running = false }
        onFinished()
    }

    /** 取走准备好的网络，从此由调用方关闭；准备时出的错在这里抛出 */
    fun take(): VocalSeparator? = checkNotNull(synchronized(lock) { result }).getOrThrow()

    /** 不要了：已经准备好的马上关掉，还在准备的等它做完再关 */
    fun drop() {
        // 还在排队的直接撤掉，否则驱动卡住时会越积越多
        Worker.remove(work)
        synchronized(lock) {
            dropped = true
            result
        }?.let(::release)
    }

    private fun release(made: Result<VocalSeparator?>) {
        made.getOrNull()?.let { releaseVocalResource(it::close) }
    }

    private companion object {
        /** 一次只准备一个：编译写的是同一个文件，尝试次数也要按先后来记 */
        val Worker = ThreadPoolExecutor(1, 1, 30L, TimeUnit.SECONDS, LinkedBlockingQueue()) { task ->
            Thread(task, "NeriKaraokeSetup").apply { isDaemon = true }
        }.apply { allowCoreThreadTimeOut(true) }
    }
}
