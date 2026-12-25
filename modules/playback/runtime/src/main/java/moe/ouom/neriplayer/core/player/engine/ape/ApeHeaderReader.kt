@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.engine.ape

import androidx.media3.common.C
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.extractor.ExtractorInput
import moe.ouom.neriplayer.core.player.engine.ape.ApeHeader.Companion.malformed

/** 只移动预读位置：读到一半网络断开时，会从原处重新读一遍 */
internal class ApeHeaderReader(private val input: ExtractorInput) {

    fun read(): ApeHeader {
        input.resetPeekPosition()
        val begin = peekPastTags(input)
        val start = input.peekPosition - BEGIN_BYTES
        if (begin.readLittleEndianInt() != MAGIC) throw malformed("not an APE file")
        val version = begin.readLittleEndianUnsignedShort()
        if (version !in SUPPORTED_VERSIONS) throw unsupported("version $version")
        return if (version >= FIRST_WITH_DESCRIPTOR) readCurrent(start, version) else readLegacy(start, version)
    }

    private fun readCurrent(start: Long, version: Int): ApeHeader {
        val descriptor = peek(start + 8, DESCRIPTOR_BYTES - 8)
        val descriptorBytes = descriptor.readLittleEndianUnsignedInt()
        val headerBytes = descriptor.readLittleEndianUnsignedInt()
        val tableBytes = descriptor.readLittleEndianUnsignedInt()
        val wavHeaderBytes = descriptor.readLittleEndianUnsignedInt()
        val dataBytes = descriptor.readLittleEndianLong()

        val header = peek(start + descriptorBytes, HEADER_BYTES)
        val level = header.readLittleEndianUnsignedShort()
        val flags = header.readLittleEndianUnsignedShort()
        val blocksPerFrame = header.readLittleEndianInt()
        val finalFrameBlocks = header.readLittleEndianInt()
        val frames = header.readLittleEndianInt()
        val bits = header.readLittleEndianUnsignedShort()
        val channels = header.readLittleEndianUnsignedShort()
        val format = supported(ApeFormat(version, level, flags, bits, channels, header.readLittleEndianInt()))

        val table = start + descriptorBytes + headerBytes
        val first = table + tableBytes + wavHeaderBytes
        val dataEnd = if (dataBytes > 0) first + dataBytes else UNKNOWN
        return ApeHeader(format, blocksPerFrame, finalFrameBlocks, readTable(start, table, first, frames), dataEnd)
    }

    private fun readLegacy(start: Long, version: Int): ApeHeader {
        val header = peek(start + 6, LEGACY_HEADER_BYTES - 6)
        val level = header.readLittleEndianUnsignedShort()
        val flags = header.readLittleEndianUnsignedShort()
        val channels = header.readLittleEndianUnsignedShort()
        val sampleRate = header.readLittleEndianInt()
        val wavHeaderBytes = header.readLittleEndianUnsignedInt()
        val wavTailBytes = header.readLittleEndianUnsignedInt()
        val frames = header.readLittleEndianInt()
        val finalFrameBlocks = header.readLittleEndianInt()
        val format = supported(ApeFormat(version, level, flags, legacyBits(flags), channels, sampleRate))

        var next = start + LEGACY_HEADER_BYTES
        if (flags and FLAG_PEAK_LEVEL != 0) next += 4
        val entries = if (flags and FLAG_TABLE_SIZE != 0) peek(next, 4).readLittleEndianInt().also { next += 4 } else frames
        // 旧版把原 WAV 的文件头放在位置表前面
        val table = if (flags and FLAG_NO_WAV_HEADER == 0) next + wavHeaderBytes else next
        val first = next + wavHeaderBytes + 4L * entries
        val dataEnd = if (input.length > 0) input.length - wavTailBytes else UNKNOWN
        return ApeHeader(format, legacyBlocksPerFrame(version, level), finalFrameBlocks, readTable(start, table, first, frames), dataEnd)
    }

    private fun legacyBits(flags: Int): Int = when {
        flags and FLAG_8_BIT != 0 -> 8
        flags and FLAG_24_BIT != 0 -> 24
        else -> 16
    }

    private fun legacyBlocksPerFrame(version: Int, level: Int): Int = when {
        version >= 3950 -> 73_728 * 4
        version >= 3900 || level >= EXTRA_HIGH -> 73_728
        else -> 9_216
    }

    /** 表里只有低 32 位，超过 4 GB 的文件要按先后顺序补上高位 */
    private fun readTable(start: Long, position: Long, first: Long, frames: Int): LongArray {
        if (frames !in 1..MAX_FRAMES || position + 4L * frames > first) throw malformed("$frames frames do not fit the table")
        val table = peek(position, frames * 4)
        table.skipBytes(4)
        val starts = LongArray(frames)
        starts[0] = first
        var high = start
        for (frame in 1 until frames) {
            val low = table.readLittleEndianUnsignedInt()
            if (high + low <= starts[frame - 1]) high += 1L shl 32
            if (high + low <= starts[frame - 1]) throw malformed("frame $frame starts before the previous one")
            starts[frame] = high + low
        }
        return starts
    }

    private fun supported(format: ApeFormat): ApeFormat = format.takeIf { it.channelCount in 1..2 && it.bitsPerSample in SUPPORTED_BITS }
        ?: throw unsupported("${format.channelCount} channels with ${format.bitsPerSample} bit")

    private fun peek(position: Long, size: Int): ParsableByteArray {
        val ahead = position - input.position
        if (ahead !in 0..MAX_HEADER_BYTES) throw malformed("header part at $position")
        input.resetPeekPosition()
        input.advancePeekPosition(ahead.toInt())
        return ParsableByteArray(size).also { input.peekFully(it.data, 0, size) }
    }

    companion object {
        private const val MAGIC = 0x2043414D // "MAC "
        private const val ID3 = 0x494433
        private const val BEGIN_BYTES = 10
        private const val DESCRIPTOR_BYTES = 52
        private const val HEADER_BYTES = 24
        private const val LEGACY_HEADER_BYTES = 32
        private const val EXTRA_HIGH = 4000
        private const val UNKNOWN = C.LENGTH_UNSET.toLong()

        private const val FLAG_8_BIT = 1
        private const val FLAG_PEAK_LEVEL = 4
        private const val FLAG_24_BIT = 8
        private const val FLAG_TABLE_SIZE = 16
        private const val FLAG_NO_WAV_HEADER = 32

        /** 位置表一帧 4 字节；最短的帧也有 0.05 秒，一百万帧足够十几个小时 */
        private const val MAX_FRAMES = 1_000_000

        /** 前面可能有带封面的标签，表后面还可能有原 WAV 的文件头 */
        private const val MAX_HEADER_BYTES = 64L * 1024 * 1024

        /** 3.81 以前的帧不按字节对齐，那些 2000 年的文件不支持 */
        private val SUPPORTED_VERSIONS = 3810..3990
        private const val FIRST_WITH_DESCRIPTOR = 3980
        private val SUPPORTED_BITS = setOf(8, 16, 24)

        fun recognizes(input: ExtractorInput): Boolean = peekPastTags(input).readLittleEndianInt() == MAGIC

        /** 有些文件前面加了 ID3 标签，返回标签之后的 [BEGIN_BYTES] 字节 */
        private fun peekPastTags(input: ExtractorInput): ParsableByteArray {
            val bytes = ParsableByteArray(BEGIN_BYTES)
            input.peekFully(bytes.data, 0, BEGIN_BYTES)
            while (bytes.readUnsignedInt24() == ID3) {
                bytes.skipBytes(3)
                val tagBytes = bytes.readSynchSafeInt()
                // 预读的内容都留在内存里，标签大得离谱时不再找下去
                if (input.peekPosition - input.position + tagBytes > MAX_HEADER_BYTES) break
                input.advancePeekPosition(tagBytes)
                input.peekFully(bytes.data, 0, BEGIN_BYTES)
                bytes.position = 0
            }
            bytes.position = 0
            return bytes
        }

        private fun unsupported(what: String): ParserException =
            ParserException.createForUnsupportedContainerFeature("Monkey's Audio: $what is not supported")
    }
}
