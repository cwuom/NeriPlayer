@file:Suppress("PackageDirectoryMismatch")

package java.nio

import java.io.bigEndian
import java.io.putBigEndian

/** 只覆盖共用代码用到的字节缓冲：大端、堆内 */
enum class ByteOrder { BIG_ENDIAN, LITTLE_ENDIAN }

class ByteBuffer private constructor(private val bytes: ByteArray) {
    private var order = ByteOrder.BIG_ENDIAN
    private var position = 0
    private var limit = bytes.size

    val long: Long get() = bytes.bigEndian(advance(8), 8)
    val int: Int get() = bytes.bigEndian(advance(4), 4).toInt()

    /** 只影响按位置读的 [getInt] */
    fun order(value: ByteOrder): ByteBuffer = apply { order = value }

    fun getInt(index: Int): Int {
        val picked = bytes.copyOfRange(index, index + 4)
        if (order == ByteOrder.LITTLE_ENDIAN) picked.reverse()
        return picked.bigEndian(0, 4).toInt()
    }

    fun array(): ByteArray = bytes
    fun hasRemaining(): Boolean = position < limit
    fun remaining(): Int = limit - position
    fun position(): Int = position
    fun putLong(value: Long): ByteBuffer = apply { bytes.putBigEndian(advance(8), value, 8) }
    fun putInt(value: Int): ByteBuffer = apply { bytes.putBigEndian(advance(4), value.toLong(), 4) }
    fun put(source: ByteArray): ByteBuffer = apply { source.copyInto(bytes, advance(source.size)) }
    fun flip(): ByteBuffer = apply { limit = position; position = 0 }

    internal fun advance(count: Int): Int {
        if (count > remaining()) throw IndexOutOfBoundsException("buffer is exhausted")
        return position.also { position += count }
    }

    companion object {
        fun wrap(bytes: ByteArray): ByteBuffer = ByteBuffer(bytes)
        fun allocate(size: Int): ByteBuffer = ByteBuffer(ByteArray(size))
    }
}
