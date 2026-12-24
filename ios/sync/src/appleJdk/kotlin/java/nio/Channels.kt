@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
@file:Suppress("PackageDirectoryMismatch")

package java.nio.channels

import java.io.Closeable
import java.io.FileHandle
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.file.OpenOption
import java.nio.file.Path
import java.nio.file.openFlags
import platform.posix.EINTR
import platform.posix.EWOULDBLOCK
import platform.posix.LOCK_EX
import platform.posix.LOCK_NB
import platform.posix.LOCK_UN
import platform.posix.errno
import platform.posix.flock

class OverlappingFileLockException : IllegalStateException()

/** 同一个进程里第二次打开同一份文件也会被挡住，正好满足暂存目录只有一个主人 */
class FileLock internal constructor(private val handle: FileHandle) : Closeable {
    private var held = true

    fun release() {
        if (!held) return
        held = false
        flock(handle.fd, LOCK_UN)
    }

    override fun close() = release()
}

class FileChannel internal constructor(private val handle: FileHandle) : SeekableByteChannel {
    override fun size(): Long = handle.size()
    fun position(): Long = handle.position()
    fun position(position: Long): FileChannel = apply { handle.seek(position) }
    fun force(@Suppress("UNUSED_PARAMETER") metaData: Boolean) = handle.sync()

    override fun read(target: ByteBuffer): Int {
        val size = target.remaining()
        val chunk = ByteArray(size)
        val count = handle.read(chunk, 0, size)
        if (count > 0) target.put(chunk.copyOf(count))
        return count
    }

    fun write(source: ByteBuffer): Int {
        val count = source.remaining()
        handle.write(source.array(), source.advance(count), count)
        return count
    }

    fun lock(): FileLock {
        while (flock(handle.fd, LOCK_EX) != 0) if (errno != EINTR) throw IOException("lock failed: $errno")
        return FileLock(handle)
    }

    fun tryLock(): FileLock? {
        while (flock(handle.fd, LOCK_EX or LOCK_NB) != 0) {
            if (errno == EWOULDBLOCK) return null
            if (errno != EINTR) throw IOException("lock failed: $errno")
        }
        return FileLock(handle)
    }

    internal fun input(): InputStream = object : InputStream() {
        private val single = ByteArray(1)
        override fun read(): Int = if (handle.read(single, 0, 1) < 0) -1 else single[0].toInt() and 0xff
        override fun read(bytes: ByteArray, offset: Int, length: Int): Int = handle.read(bytes, offset, length)
        override fun close() = handle.close()
    }

    override fun close() = handle.close()

    companion object {
        fun open(path: Path, vararg options: OpenOption): FileChannel = FileChannel(FileHandle.open(path.toString(), openFlags(options)))
    }
}

interface SeekableByteChannel : Closeable {
    fun size(): Long
    fun read(target: ByteBuffer): Int
}

object Channels {
    fun newInputStream(channel: SeekableByteChannel): InputStream = (channel as FileChannel).input()
}
