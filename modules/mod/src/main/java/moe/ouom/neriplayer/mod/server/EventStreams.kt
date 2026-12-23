package moe.ouom.neriplayer.mod.server

import java.io.InputStream
import java.io.InterruptedIOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * 留着没有关的连接，模组推送的内容按频道发给它们，格式是浏览器认识的 server-sent events
 *
 * [alive] 在每次准备好发下一段时调用，太久没有调用说明对方不收了
 */
internal class EventStreams(private val limit: Int, private val alive: () -> Unit) {
    private val open = CopyOnWriteArrayList<Stream>()

    @Volatile
    private var closed = false

    /**
     * [first] 是接上以后马上发出去的一条。连接太多时返回空
     *
     * [recheck] 不会和 [drop] 同时进行：要么这里先发现授权已经失效，要么接上以后被 [drop] 断开
     */
    @Synchronized
    fun join(channel: String, first: String?, recheck: () -> Unit = {}): InputStream? {
        if (closed || open.size >= limit) return null
        recheck()
        return Stream(channel, first?.let(::format) ?: BEAT).also(open::add)
    }

    /** 返回有多少个连接在听 */
    fun push(channel: String, data: String): Int {
        val message = format(data)
        return open.count { it.channel == channel && it.offer(message) }
    }

    /** 断开正在听的，之后还可以再接上 */
    @Synchronized
    fun drop() = open.forEach(Stream::end)

    @Synchronized
    fun close() {
        closed = true
        drop()
    }

    private fun format(data: String) = data.lineSequence().joinToString("\n", postfix = "\n\n") { "data: $it" }.toByteArray()

    private inner class Stream(val channel: String, first: ByteArray) : InputStream() {
        private val waiting = LinkedBlockingQueue<ByteArray>(MAX_WAITING).apply { add(first) }
        private var current = NOTHING
        private var position = 0

        @Volatile
        private var ended = false

        /** 对方收得太慢就断开，浏览器会自己重新连上 */
        fun offer(message: ByteArray): Boolean = !ended && waiting.offer(message).also { if (!it) end() }

        fun end() {
            ended = true
            waiting.clear()
            waiting.offer(NOTHING)
        }

        override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 0xFF }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (position == current.size) {
                alive()
                // 隔一阵发一个空行，对方悄悄断开了才发现得了
                current = next() ?: BEAT
                position = 0
                if (current === NOTHING) return -1
            }
            val count = minOf(length, current.size - position)
            current.copyInto(buffer, offset, position, position + count)
            position += count
            return count
        }

        private fun next(): ByteArray? = try {
            waiting.poll(BEAT_SECONDS, TimeUnit.SECONDS)
        } catch (error: InterruptedException) {
            throw InterruptedIOException("the port was closed").apply { initCause(error) }
        }

        override fun close() {
            open -= this
        }
    }

    private companion object {
        const val MAX_WAITING = 64
        const val BEAT_SECONDS = 20L
        val BEAT = ":\n\n".toByteArray()
        val NOTHING = ByteArray(0)
    }
}
