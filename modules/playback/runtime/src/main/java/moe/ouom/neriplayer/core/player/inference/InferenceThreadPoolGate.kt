package moe.ouom.neriplayer.core.player.inference

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 看管 ExecuTorch 全进程共用的线程池
 *
 * 运行库载入模型时会按给定的线程数重建线程池，而先前载入的模型仍然拿着旧线程池的地址，再计算就会崩溃。
 * 线程数不变时不会重建，所以两个模型同时存在时，线程数必须相同。
 *
 * 播放中的人声分离等不得，后台任务要迁就它：分离模型已经载入时用它的线程数；
 * 它要换线程数时，后台任务算完手上的一小段就释放模型，等它载入之后再重新载入自己的
 */
internal class InferenceThreadPoolGate {
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private var playbackThreads = 0
    private var backgroundThreads = 0

    /** 后台同时载入了几个模型：歌词对齐和给别的歌分离人声可能碰在一起 */
    private var backgroundModels = 0

    /** 播放侧正等着换线程数，后台任务应尽快释放模型 */
    @Volatile
    var backgroundShouldYield = false
        private set

    /** 同一时间只能有一个播放侧的模型；[load] 返回 null 或抛异常表示没有载入 */
    fun <T : Any> loadForPlayback(threads: Int, load: () -> T?): T? = lock.withLock {
        try {
            while (backgroundThreads != 0 && backgroundThreads != threads) {
                backgroundShouldYield = true
                changed.awaitUninterruptibly()
            }
        } finally {
            backgroundShouldYield = false
            // 锁要到载入结束才放开，等着的后台任务看到的一定是新的线程数
            changed.signalAll()
        }
        load()?.also { playbackThreads = threads }
    }

    fun releaseForPlayback() = lock.withLock { playbackThreads = 0 }

    /** 播放侧正等着时先让它载入；[load] 收到的是必须使用的线程数，不一定是 [preferredThreads] */
    fun <T : Any> loadForBackground(preferredThreads: Int, load: (threads: Int) -> T?): T? = lock.withLock {
        while (backgroundShouldYield) changed.awaitUninterruptibly()
        val threads = playbackThreads.takeIf { it > 0 } ?: backgroundThreads.takeIf { it > 0 } ?: preferredThreads
        load(threads)?.also {
            backgroundThreads = threads
            backgroundModels++
        }
    }

    fun releaseForBackground() = lock.withLock {
        backgroundModels--
        if (backgroundModels == 0) backgroundThreads = 0
        changed.signalAll()
    }

    companion object {
        /** 运行库的线程池只有一个，所以正式使用的也只有这一个 */
        val shared = InferenceThreadPoolGate()
    }
}
