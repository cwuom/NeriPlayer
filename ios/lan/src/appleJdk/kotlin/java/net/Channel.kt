@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
@file:Suppress("PackageDirectoryMismatch")

package java.net

import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import moe.ouom.neriplayer.kmp.jdk.synchronized
import platform.darwin.DISPATCH_SOURCE_TYPE_READ
import platform.darwin.DISPATCH_SOURCE_TYPE_WRITE
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.NSEC_PER_MSEC
import platform.darwin.dispatch_after
import platform.darwin.dispatch_async
import platform.darwin.dispatch_queue_t
import platform.darwin.dispatch_resume
import platform.darwin.dispatch_source_cancel
import platform.darwin.dispatch_source_create
import platform.darwin.dispatch_source_set_cancel_handler
import platform.darwin.dispatch_source_set_event_handler
import platform.darwin.dispatch_source_t
import platform.darwin.dispatch_time
import platform.posix.EAGAIN
import platform.posix.EINTR
import platform.posix.IPPROTO_TCP
import platform.posix.SHUT_WR
import platform.posix.SOL_SOCKET
import platform.posix.SO_NOSIGPIPE
import platform.posix.TCP_NODELAY
import platform.posix.errno

private const val READ_BYTES = 32 * 1024
private const val LINGER_MS = 1_000L

internal fun dispatch_queue_t.after(milliseconds: Long, action: () -> Unit) =
    dispatch_after(dispatch_time(DISPATCH_TIME_NOW, milliseconds * NSEC_PER_MSEC.toLong()), this, action)

/**
 * 不阻塞的连接，空闲时不占线程。
 *
 * 收到数据和对方断开都在 [queue] 上通知；写可以在任何线程，对方收得慢时先攒着
 */
internal class Channel(private val fd: Int, private val queue: dispatch_queue_t, private val received: (ByteArray, Int) -> Unit, private val ended: () -> Unit) {
    private val pending = ArrayDeque<ByteArray>()
    /** 队首那一块已经发出去多少 */
    private var sent = 0
    private var reader: dispatch_source_t = null
    private var writer: dispatch_source_t = null
    private var closed = false
    private var whenDrained: (() -> Unit)? = null
    private val scratch = ByteArray(READ_BYTES)

    val hasPending: Boolean get() = synchronized(this) { pending.isNotEmpty() }

    fun open() {
        setOption(fd, SOL_SOCKET, SO_NOSIGPIPE)
        setOption(fd, IPPROTO_TCP, TCP_NODELAY)
        setBlocking(fd, false)
        val source = dispatch_source_create(DISPATCH_SOURCE_TYPE_READ, fd.convert(), 0u, queue)
        reader = source
        dispatch_source_set_event_handler(source) { read() }
        dispatch_source_set_cancel_handler(source) { platform.posix.close(fd) }
        dispatch_resume(source)
    }

    private fun read() {
        val count = scratch.usePinned { platform.posix.read(fd, it.addressOf(0), READ_BYTES.convert()) }.toInt()
        if (count < 0 && (errno == EAGAIN || errno == EINTR)) return
        if (synchronized(this) { closed }) { if (count <= 0) release() } else if (count > 0) received(scratch, count) else ended()
    }

    fun write(bytes: ByteArray) = synchronized(this) {
        if (!closed) {
            pending += bytes
            if (writer == null) flush()
        }
    }

    private fun flush() {
        while (true) {
            val next = pending.firstOrNull() ?: break
            val count = next.usePinned { platform.posix.write(fd, it.addressOf(sent), (next.size - sent).convert()) }.toInt()
            if (count < 0) {
                if (errno == EINTR) continue
                if (errno == EAGAIN) return waitUntilWritable()
                // 对方已经走了，读的那边马上会知道
                pending.clear()
                sent = 0
                break
            }
            sent += count
            if (sent == next.size) { pending.removeFirst(); sent = 0 }
        }
        writer?.let(::dispatch_source_cancel)
        writer = null
        whenDrained?.let { dispatch_async(queue, it) }
        whenDrained = null
    }

    private fun waitUntilWritable() {
        if (writer != null) return
        val source = dispatch_source_create(DISPATCH_SOURCE_TYPE_WRITE, fd.convert(), 0u, queue)
        writer = source
        dispatch_source_set_event_handler(source) { synchronized(this) { if (!closed && writer === source) flush() } }
        dispatch_resume(source)
    }

    /** 攒着的都交给系统之后在 [queue] 上通知一次 */
    fun drain(then: () -> Unit) = synchronized(this) { if (pending.isEmpty()) dispatch_async(queue, then) else whenDrained = then }

    /** 之后不再有任何通知。都发完了的话等对方也关上再断，不然最后那条消息可能丢在路上 */
    fun close() {
        synchronized(this) {
            if (closed) return
            closed = true
            whenDrained = null
            writer?.let(::dispatch_source_cancel)
            writer = null
            val sentAll = pending.isEmpty()
            pending.clear()
            if (!sentAll) return release()
        }
        platform.posix.shutdown(fd, SHUT_WR)
        queue.after(LINGER_MS) { release() }
    }

    private fun release() = synchronized(this) {
        reader?.let(::dispatch_source_cancel)
        reader = null
    }
}
