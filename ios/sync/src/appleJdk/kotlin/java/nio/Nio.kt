@file:Suppress("PackageDirectoryMismatch")
@file:OptIn(kotlin.experimental.ExperimentalNativeApi::class)

package java.nio

import java.io.bigEndian
import java.io.putBigEndian

/** 只覆盖共用代码用到的字节缓冲，都在堆内 */
enum class ByteOrder { BIG_ENDIAN, LITTLE_ENDIAN }

class ByteBuffer private constructor(private val bytes: ByteArray) {
    private var isBig = true
    private var position = 0
    private var limit = bytes.size

    val long: Long get() = whole(advance(8), 8)
    val int: Int get() = getInt(advance(4))

    fun order(): ByteOrder = if (isBig) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN
    fun order(value: ByteOrder): ByteBuffer = apply { isBig = value == ByteOrder.BIG_ENDIAN }

    // 苹果的处理器都是低位在前，读声音这种一秒几万次的不必一个字节一个字节地拼
    fun get(index: Int): Byte = bytes[index]
    fun getShort(index: Int): Short = bytes.getShortAt(index).let { if (isBig) swapped(it) else it }
    fun getInt(index: Int): Int = bytes.getIntAt(index).let { if (isBig) swapped(it) else it }
    fun getFloat(index: Int): Float = Float.fromBits(getInt(index))

    private fun swapped(value: Short) = ((value.toInt() and 0xFF shl 8) or (value.toInt() shr 8 and 0xFF)).toShort()
    private fun swapped(value: Int) =
        (value shl 24) or (value and 0xFF00 shl 8) or (value ushr 8 and 0xFF00) or (value ushr 24)

    private fun whole(at: Int, count: Int): Long =
        if (isBig) bytes.bigEndian(at, count) else bytes.copyOfRange(at, at + count).apply { reverse() }.bigEndian(0, count)

    private fun write(value: Long, count: Int) = apply {
        val at = advance(count)
        bytes.putBigEndian(at, value, count)
        if (!isBig) bytes.reverse(at, at + count)
    }

    /** 同一份内容，位置和顺序各走各的。顺序和 JDK 一样回到高位在前 */
    fun duplicate(): ByteBuffer = ByteBuffer(bytes).also {
        it.position = position
        it.limit = limit
    }

    fun array(): ByteArray = bytes
    fun hasRemaining(): Boolean = position < limit
    fun remaining(): Int = limit - position
    fun position(): Int = position
    fun putLong(value: Long): ByteBuffer = write(value, 8)
    fun putInt(value: Int): ByteBuffer = write(value.toLong(), 4)
    fun putFloat(value: Float): ByteBuffer = putInt(value.toRawBits())
    fun putShort(value: Short): ByteBuffer = write(value.toLong(), 2)
    fun put(value: Byte): ByteBuffer = apply { bytes[advance(1)] = value }
    fun put(source: ByteArray): ByteBuffer = apply { source.copyInto(bytes, advance(source.size)) }
    fun flip(): ByteBuffer = apply { limit = position; position = 0 }
    fun clear(): ByteBuffer = apply { limit = bytes.size; position = 0 }

    internal fun advance(count: Int): Int {
        if (count > remaining()) throw IndexOutOfBoundsException("buffer is exhausted")
        return position.also { position += count }
    }

    companion object {
        fun wrap(bytes: ByteArray): ByteBuffer = ByteBuffer(bytes)
        fun wrap(bytes: ByteArray, offset: Int, length: Int): ByteBuffer = ByteBuffer(bytes).also {
            it.position = offset
            it.limit = offset + length
        }

        fun allocate(size: Int): ByteBuffer = ByteBuffer(ByteArray(size))
        fun allocateDirect(size: Int): ByteBuffer = allocate(size)
    }
}
