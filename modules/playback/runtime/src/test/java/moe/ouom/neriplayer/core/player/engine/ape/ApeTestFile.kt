package moe.ouom.neriplayer.core.player.engine.ape

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 只有文件结构是真的，压缩数据是记号：每帧第一个字节是帧号加一 */
internal class ApeTestFile(
    private val frameSizes: List<Int>,
    private val version: Int = 3990,
    private val blocksPerFrame: Int = 10_000,
    private val finalFrameBlocks: Int = 5_000,
    private val channels: Int = 1,
    private val bits: Int = 16,
    private val legacyFlags: Int = 0,
    private val tail: Int = 100
) {
    private val wavHeader = ByteArray(44) { 0x55 }
    private val data = ByteArray(frameSizes.sum()).also { bytes ->
        var start = 0
        frameSizes.forEachIndexed { frame, size ->
            for (i in 0 until size) bytes[start + i] = if (i == 0) (frame + 1).toByte() else (frame * 31 + i).toByte()
            start += size
        }
    }

    fun frame(index: Int): ByteArray {
        val start = frameSizes.take(index).sum()
        return data.copyOfRange(start, start + frameSizes[index])
    }

    fun bytes(): ByteArray = if (version >= 3980) current() else legacy()

    private fun current(): ByteArray = little(76 + 4 * frameSizes.size + wavHeader.size + data.size + tail) {
        magic()
        putShort(0)
        putInt(DESCRIPTOR_BYTES)
        putInt(HEADER_BYTES)
        putInt(4 * frameSizes.size)
        putInt(wavHeader.size)
        putInt(data.size)
        putInt(0)
        putInt(tail)
        put(ByteArray(16))
        putShort(2000)
        putShort(0)
        putInt(blocksPerFrame)
        putInt(finalFrameBlocks)
        putInt(frameSizes.size)
        putShort(bits.toShort())
        putShort(channels.toShort())
        putInt(SAMPLE_RATE)
        table(position() + 4 * frameSizes.size + wavHeader.size)
        put(wavHeader)
        put(data)
    }

    private fun legacy(): ByteArray {
        val peak = legacyFlags and 4 != 0
        val tableSize = legacyFlags and 16 != 0
        val storesWavHeader = legacyFlags and 32 == 0
        val header = 32 + (if (peak) 4 else 0) + (if (tableSize) 4 else 0) + (if (storesWavHeader) wavHeader.size else 0)
        return little(header + 4 * frameSizes.size + data.size + tail) {
            magic()
            putShort(2000)
            putShort(legacyFlags.toShort())
            putShort(channels.toShort())
            putInt(SAMPLE_RATE)
            putInt(if (storesWavHeader) wavHeader.size else 0)
            putInt(tail)
            putInt(frameSizes.size)
            putInt(finalFrameBlocks)
            if (peak) putInt(1)
            if (tableSize) putInt(frameSizes.size)
            if (storesWavHeader) put(wavHeader)
            table(position() + 4 * frameSizes.size)
            put(data)
        }
    }

    private fun ByteBuffer.magic() {
        put("MAC ".toByteArray())
        putShort(version.toShort())
    }

    private fun ByteBuffer.table(first: Int) = frameSizes.runningFold(first, Int::plus).dropLast(1).forEach(::putInt)

    companion object {
        const val SAMPLE_RATE = 10_000
        const val DESCRIPTOR_BYTES = 52
        const val HEADER_BYTES = 24

        fun little(size: Int, write: ByteBuffer.() -> Unit): ByteArray =
            ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply(write).array()
    }
}
