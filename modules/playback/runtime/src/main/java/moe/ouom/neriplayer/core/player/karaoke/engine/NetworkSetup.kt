package moe.ouom.neriplayer.core.player.karaoke.engine

import moe.ouom.neriplayer.core.player.karaoke.KaraokeModelSpec

/**
 * 在自己的线程上准备一个要先在手机上编译的网络
 * 编译可能要几分钟，又没法中途停下；推理线程一起等的话，用户等不及换回 CPU 也没有用
 * 不要了的网络编译完就放掉，编译结果留在磁盘上，下次很快就能用
 */
internal class NetworkSetup(
    val model: KaraokeModelSpec,
    private val create: () -> VocalSeparator?,
    private val onFinished: () -> Unit
) {
    private val lock = Any()
    private var result: Result<VocalSeparator?>? = null
    private var dropped = false

    val finished: Boolean get() = synchronized(lock) { result != null }

    fun start() = apply {
        Thread(::run, "NeriKaraokeSetup").apply {
            isDaemon = true
            start()
        }
    }

    private fun run() {
        // 一次只准备一个：编译写的是同一个文件，尝试次数也要按先后来记
        val made = synchronized(Turn) { if (synchronized(lock) { dropped }) null else runCatching(create) } ?: return
        val unwanted = synchronized(lock) {
            if (!dropped) result = made
            dropped
        }
        if (unwanted) release(made) else onFinished()
    }

    /** 取走准备好的网络，从此由调用方关闭；准备时出的错在这里抛出 */
    fun take(): VocalSeparator? = checkNotNull(synchronized(lock) { result }).getOrThrow()

    /** 不要了：已经准备好的马上关掉，还在准备的等它做完再关 */
    fun drop() = synchronized(lock) {
        dropped = true
        result
    }?.let(::release)

    private fun release(made: Result<VocalSeparator?>) {
        made.getOrNull()?.let { releaseVocalResource(it::close) }
    }

    private object Turn
}
