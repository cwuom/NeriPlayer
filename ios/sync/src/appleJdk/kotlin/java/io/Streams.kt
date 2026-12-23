@file:Suppress("PackageDirectoryMismatch")

package java.io

typealias IOException = okio.IOException
typealias EOFException = okio.EOFException
typealias FileNotFoundException = okio.FileNotFoundException

private const val COPY_BUFFER = 8 * 1024

fun interface Closeable : AutoCloseable

abstract class InputStream : Closeable {
    abstract fun read(): Int

    open fun read(bytes: ByteArray): Int = read(bytes, 0, bytes.size)

    open fun read(bytes: ByteArray, offset: Int, length: Int): Int {
        checkRange(bytes, offset, length)
        if (length == 0) return 0
        val first = read()
        if (first < 0) return -1
        bytes[offset] = first.toByte()
        var count = 1
        while (count < length) {
            val next = read()
            if (next < 0) break
            bytes[offset + count++] = next.toByte()
        }
        return count
    }

    open fun skip(count: Long): Long {
        val buffer = ByteArray(minOf(count, COPY_BUFFER.toLong()).toInt().coerceAtLeast(1))
        var left = count
        while (left > 0) {
            val read = read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
            if (read < 0) break
            left -= read
        }
        return count - left
    }

    open fun available(): Int = 0

    override fun close() = Unit

    fun copyTo(out: OutputStream, bufferSize: Int = COPY_BUFFER): Long {
        val buffer = ByteArray(bufferSize)
        var total = 0L
        while (true) {
            val count = read(buffer)
            if (count < 0) return total
            out.write(buffer, 0, count)
            total += count
        }
    }

    fun readBytes(): ByteArray = ByteArrayOutputStream(maxOf(COPY_BUFFER, available())).also { copyTo(it) }.toByteArray()

    fun readNBytes(limit: Int): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(COPY_BUFFER)
        while (output.size() < limit) {
            val count = read(buffer, 0, minOf(buffer.size, limit - output.size()))
            if (count < 0) break
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    fun buffered(bufferSize: Int = COPY_BUFFER): BufferedInputStream = this as? BufferedInputStream ?: BufferedInputStream(this, bufferSize)
}

abstract class OutputStream : Closeable {
    abstract fun write(value: Int)

    open fun write(bytes: ByteArray) = write(bytes, 0, bytes.size)

    open fun write(bytes: ByteArray, offset: Int, length: Int) {
        checkRange(bytes, offset, length)
        for (index in offset until offset + length) write(bytes[index].toInt())
    }

    open fun flush() = Unit

    override fun close() = Unit

    fun buffered(bufferSize: Int = COPY_BUFFER): BufferedOutputStream = this as? BufferedOutputStream ?: BufferedOutputStream(this, bufferSize)
}

internal fun checkRange(bytes: ByteArray, offset: Int, length: Int) {
    if (offset < 0 || length < 0 || length > bytes.size - offset) throw IndexOutOfBoundsException()
}

open class FilterInputStream(protected val input: InputStream) : InputStream() {
    override fun read(): Int = input.read()
    override fun read(bytes: ByteArray, offset: Int, length: Int): Int = input.read(bytes, offset, length)
    override fun skip(count: Long): Long = input.skip(count)
    override fun available(): Int = input.available()
    override fun close() = input.close()
}

open class FilterOutputStream(protected val out: OutputStream) : OutputStream() {
    override fun write(value: Int) = out.write(value)
    override fun write(bytes: ByteArray, offset: Int, length: Int) = out.write(bytes, offset, length)
    override fun flush() = out.flush()

    override fun close() {
        try { flush() } finally { out.close() }
    }
}

open class ByteArrayInputStream(private val source: ByteArray, private var position: Int = 0, length: Int = source.size) : InputStream() {
    private val limit = minOf(position + length, source.size)

    override fun read(): Int = if (position < limit) source[position++].toInt() and 0xff else -1

    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
        checkRange(bytes, offset, length)
        if (length == 0) return 0
        if (position >= limit) return -1
        val count = minOf(length, limit - position)
        source.copyInto(bytes, offset, position, position + count)
        position += count
        return count
    }

    override fun skip(count: Long): Long {
        val step = count.coerceIn(0L, (limit - position).toLong()).toInt()
        position += step
        return step.toLong()
    }

    override fun available(): Int = limit - position
}

open class ByteArrayOutputStream(size: Int = 32) : OutputStream() {
    private var buffer = ByteArray(maxOf(size, 16))
    protected var count = 0
        private set

    private fun ensure(extra: Int) {
        if (extra <= buffer.size - count) return
        val needed = count.toLong() + extra
        if (needed > Int.MAX_VALUE) throw IllegalStateException("byte array is too large")
        buffer = buffer.copyOf(maxOf(buffer.size * 2L, needed).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    }

    override fun write(value: Int) {
        ensure(1)
        buffer[count++] = value.toByte()
    }

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        checkRange(bytes, offset, length)
        ensure(length)
        bytes.copyInto(buffer, count, offset, offset + length)
        count += length
    }

    fun writeTo(target: OutputStream) = target.write(buffer, 0, count)
    fun reset() { count = 0 }
    fun size(): Int = count
    fun toByteArray(): ByteArray = buffer.copyOf(count)
    override fun toString(): String = buffer.decodeToString(0, count)
}

open class BufferedInputStream(private val source: InputStream, size: Int = COPY_BUFFER) : InputStream() {
    private val buffer = ByteArray(size)
    private var position = 0
    private var limit = 0

    private fun fill(): Boolean {
        position = 0
        limit = source.read(buffer, 0, buffer.size).coerceAtLeast(0)
        return limit > 0
    }

    override fun read(): Int = if (position < limit || fill()) buffer[position++].toInt() and 0xff else -1

    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
        checkRange(bytes, offset, length)
        if (length == 0) return 0
        if (position >= limit) {
            if (length >= buffer.size) return source.read(bytes, offset, length)
            if (!fill()) return -1
        }
        val count = minOf(length, limit - position)
        buffer.copyInto(bytes, offset, position, position + count)
        position += count
        return count
    }

    override fun available(): Int = limit - position + source.available()
    override fun close() = source.close()
}

open class BufferedOutputStream(private val target: OutputStream, size: Int = COPY_BUFFER) : OutputStream() {
    private val buffer = ByteArray(size)
    private var count = 0

    private fun drain() {
        if (count > 0) target.write(buffer, 0, count)
        count = 0
    }

    override fun write(value: Int) {
        if (count == buffer.size) drain()
        buffer[count++] = value.toByte()
    }

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        checkRange(bytes, offset, length)
        if (length > buffer.size - count) drain()
        if (length >= buffer.size) {
            target.write(bytes, offset, length)
        } else {
            bytes.copyInto(buffer, count, offset, offset + length)
            count += length
        }
    }

    override fun flush() {
        drain()
        target.flush()
    }

    override fun close() {
        try { flush() } finally { target.close() }
    }
}

interface DataInput {
    fun readFully(bytes: ByteArray)
    fun readFully(bytes: ByteArray, offset: Int, length: Int)
    fun readUnsignedByte(): Int
    fun readByte(): Byte
    fun readInt(): Int
    fun readLong(): Long
}

/** 大端整数，和 JDK 写出来的字节完全一样 */
open class DataInputStream(input: InputStream) : FilterInputStream(input), DataInput {
    private val scratch = ByteArray(8)

    override fun readFully(bytes: ByteArray) = readFully(bytes, 0, bytes.size)

    override fun readFully(bytes: ByteArray, offset: Int, length: Int) {
        checkRange(bytes, offset, length)
        var done = 0
        while (done < length) {
            val count = input.read(bytes, offset + done, length - done)
            if (count < 0) throw EOFException()
            done += count
        }
    }

    fun skipBytes(count: Int): Int = input.skip(count.toLong()).toInt()
    override fun readUnsignedByte(): Int = input.read().also { if (it < 0) throw EOFException() }
    override fun readByte(): Byte = readUnsignedByte().toByte()
    fun readBoolean(): Boolean = readUnsignedByte() != 0
    fun readUnsignedShort(): Int = readNumber(2).toInt()
    fun readShort(): Short = readNumber(2).toShort()
    override fun readInt(): Int = readNumber(4).toInt()
    override fun readLong(): Long = readNumber(8)

    private fun readNumber(size: Int): Long {
        readFully(scratch, 0, size)
        return scratch.bigEndian(0, size)
    }
}

open class DataOutputStream(out: OutputStream) : FilterOutputStream(out) {
    private val scratch = ByteArray(8)
    private var written = 0

    override fun write(value: Int) {
        out.write(value)
        written++
    }

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        out.write(bytes, offset, length)
        written += length
    }

    fun size(): Int = written
    fun writeBoolean(value: Boolean) = write(if (value) 1 else 0)
    fun writeByte(value: Int) = write(value)
    fun writeShort(value: Int) = writeNumber(value.toLong(), 2)
    fun writeInt(value: Int) = writeNumber(value.toLong(), 4)
    fun writeLong(value: Long) = writeNumber(value, 8)

    private fun writeNumber(value: Long, size: Int) {
        scratch.putBigEndian(0, value, size)
        write(scratch, 0, size)
    }
}

internal fun ByteArray.bigEndian(offset: Int, size: Int): Long {
    var value = 0L
    for (index in offset until offset + size) value = (value shl 8) or (this[index].toLong() and 0xff)
    return value
}

internal fun ByteArray.putBigEndian(offset: Int, value: Long, size: Int) {
    for (index in 0 until size) this[offset + index] = (value ushr (8 * (size - 1 - index))).toByte()
}
