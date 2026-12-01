package moe.ouom.neriplayer.lanltw.media

import java.io.Closeable
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class LanMediaFileLease internal constructor(val file: File, val byteLength: Long, private val release: () -> Unit) : Closeable {
    private val closed = AtomicBoolean()
    override fun close() { if (closed.compareAndSet(false, true)) release() }
}
