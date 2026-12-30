package moe.ouom.neriplayer.core.player.karaoke.engine

import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val MAX_INPUT_TAIL_BYTES = 1 shl 20

// 预读接近满载时用额外的八分之一摊薄整段搬移，每个数组最多多占 1 MiB，不计入可接收的音频
private fun storageBytes(capacity: Int): Int =
    capacity + minOf(capacity / 8, MAX_INPUT_TAIL_BYTES, Int.MAX_VALUE - capacity)

/**
 * 只在尾部追加、从头部丢弃的缓冲，容量只在 [resize] 时变化
 * 数据始终连续存放，空间不够时把剩余内容挪回开头，读取方不用处理回绕
 */
internal class SlidingBytes(private var capacity: Int) {
    private var array = ByteArray(storageBytes(capacity))
    private var head = 0

    /** 小端序视图，下标是 [offsetOf] 返回的数组位置；[resize] 之后要重新取 */
    var view: ByteBuffer = littleEndianView()
        private set

    var size = 0
        private set

    val free: Int get() = capacity - size

    /** 第 position 个字节在 [view] 和底层数组里的位置 */
    fun offsetOf(position: Int): Int = head + position

    /** 从 source 的当前位置读入 count 个字节 */
    fun append(source: ByteBuffer, count: Int) {
        require(count <= free) { "buffer overflow" }
        makeRoom(count)
        source.get(array, head + size, count)
        size += count
    }

    fun drop(count: Int) {
        require(count in 0..size) { "cannot drop more than stored" }
        head += count
        size -= count
        if (size == 0) head = 0
    }

    fun copyTo(position: Int, target: ByteArray, targetOffset: Int, count: Int) {
        System.arraycopy(array, head + position, target, targetOffset, count)
    }

    fun copyTo(position: Int, target: ByteBuffer, count: Int) {
        target.put(array, head + position, count)
    }

    /** 换成另一个容量，已有内容保留 */
    fun resize(capacity: Int) {
        require(capacity >= size) { "stored data does not fit" }
        if (capacity == this.capacity) return
        array = array.copyInto(ByteArray(storageBytes(capacity)), 0, head, head + size)
        this.capacity = capacity
        head = 0
        view = littleEndianView()
    }

    fun clear() {
        head = 0
        size = 0
    }

    private fun littleEndianView(): ByteBuffer = ByteBuffer.wrap(array).order(ByteOrder.LITTLE_ENDIAN)

    private fun makeRoom(count: Int) {
        if (head + size + count <= array.size) return
        System.arraycopy(array, head, array, 0, size)
        head = 0
    }
}

/** [SlidingBytes] 的 float 版本，用来存放分离出的人声 */
internal class SlidingFloats(capacity: Int) {
    var array = FloatArray(capacity)
        private set
    private var head = 0

    var size = 0
        private set

    val free: Int get() = array.size - size

    fun offsetOf(position: Int): Int = head + position

    fun append(source: FloatArray, sourceOffset: Int, count: Int) {
        require(count <= free) { "buffer overflow" }
        if (head + size + count > array.size) {
            System.arraycopy(array, head, array, 0, size)
            head = 0
        }
        System.arraycopy(source, sourceOffset, array, head + size, count)
        size += count
    }

    fun drop(count: Int) {
        require(count in 0..size) { "cannot drop more than stored" }
        head += count
        size -= count
        if (size == 0) head = 0
    }

    fun dropLast(count: Int) {
        require(count in 0..size) { "cannot drop more than stored" }
        size -= count
        if (size == 0) head = 0
    }

    /** 换成另一个容量，已有内容保留 */
    fun resize(capacity: Int) {
        require(capacity >= size) { "stored data does not fit" }
        if (capacity == array.size) return
        array = array.copyInto(FloatArray(capacity), 0, head, head + size)
        head = 0
    }

    fun clear() {
        head = 0
        size = 0
    }
}
