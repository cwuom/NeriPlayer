package moe.ouom.neriplayer.core.update.delta

import java.io.DataInputStream
import java.io.File
import java.io.IOException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** 补丁不可用或与本机安装包不匹配；调用方据此回退到完整安装包 */
internal class ApkDeltaException(message: String, cause: Throwable? = null) : IOException(message, cause)

internal data class InflateRange(val offset: Long, val compressedSize: Long, val uncompressedSize: Long)

internal data class DeflateRange(
    val blobOffset: Long,
    val uncompressedSize: Long,
    val compressedSize: Long,
    val level: Int
) {
    val end: Long get() = blobOffset + uncompressedSize
}

internal data class ApkDeltaTarget(val size: Long, val sha256: String)

/** NPDELTA1 布局：magic + u32 头长度 + JSON 头 + control/diff/extra 三段 raw deflate 流 */
internal class ApkDeltaPatchFile private constructor(
    val base: ApkDeltaTarget,
    val target: ApkDeltaTarget,
    val oldInflate: List<InflateRange>,
    val newDeflate: List<DeflateRange>,
    val newBlobSize: Long,
    val controlOffset: Long,
    val controlLength: Long,
    val diffLength: Long,
    val extraLength: Long
) {
    val diffOffset: Long get() = controlOffset + controlLength
    val extraOffset: Long get() = diffOffset + diffLength

    /** 合成时要先把旧安装包展开成临时文件，这是它的大小 */
    val expandedBaseSize: Long get() = base.size + oldInflate.sumOf { it.uncompressedSize - it.compressedSize }

    companion object {
        private val MAGIC = "NPDELTA1".toByteArray(Charsets.US_ASCII)
        private const val FORMAT_VERSION = 1
        private const val MAX_HEADER_BYTES = 4 shl 20
        // 远超任何 APK 的上限，防止畸形补丁让合成过程申请离谱的磁盘空间
        internal const val MAX_FILE_BYTES = 1L shl 30
        private val json = Json { ignoreUnknownKeys = true }

        fun read(patch: File): ApkDeltaPatchFile {
            val header = DataInputStream(patch.inputStream().buffered()).use { input ->
                val magic = ByteArray(MAGIC.size)
                input.readFully(magic)
                if (!magic.contentEquals(MAGIC)) throw ApkDeltaException("Not an NPDELTA1 patch")
                val headerLength = Integer.reverseBytes(input.readInt())
                if (headerLength !in 1..MAX_HEADER_BYTES) throw ApkDeltaException("Patch header size is invalid")
                ByteArray(headerLength).also(input::readFully)
            }
            val dataOffset = MAGIC.size + Int.SIZE_BYTES + header.size.toLong()
            return parse(header.decodeToString(), dataOffset, patch.length())
        }

        private fun parse(header: String, dataOffset: Long, patchLength: Long): ApkDeltaPatchFile {
            val raw = try {
                json.decodeFromString(RawHeader.serializer(), header)
            } catch (error: SerializationException) {
                throw ApkDeltaException("Patch header is not valid JSON", error)
            } catch (error: IllegalArgumentException) {
                throw ApkDeltaException("Patch header is not valid JSON", error)
            }
            if (raw.format != FORMAT_VERSION) throw ApkDeltaException("Unsupported patch format ${raw.format}")
            val streams = raw.streams
            requireSize(raw.newBlobSize)
            listOf(streams.control, streams.diff, streams.extra).forEach(::requireSize)
            if (dataOffset + streams.control + streams.diff + streams.extra != patchLength) {
                throw ApkDeltaException("Patch streams do not fill the file")
            }
            return ApkDeltaPatchFile(
                base = raw.old.toTarget(),
                target = raw.new.toTarget(),
                oldInflate = inflateRanges(raw.oldInflate, raw.old.size),
                newDeflate = deflateRanges(raw.newDeflate, raw.newBlobSize),
                newBlobSize = raw.newBlobSize,
                controlOffset = dataOffset,
                controlLength = streams.control,
                diffLength = streams.diff,
                extraLength = streams.extra
            )
        }

        private fun inflateRanges(values: List<List<Long>>, fileSize: Long): List<InflateRange> {
            var position = 0L
            return values.map { value ->
                if (value.size != 3) throw ApkDeltaException("Inflate plan entry is malformed")
                val range = InflateRange(value[0], value[1], value[2])
                requireSize(range.compressedSize)
                requireSize(range.uncompressedSize)
                // 先确认起点在文件内再用减法比较长度，避免 Long 加法回绕绕过检查
                if (range.offset !in position..fileSize || range.compressedSize > fileSize - range.offset) {
                    throw ApkDeltaException("Inflate plan is out of order")
                }
                position = range.offset + range.compressedSize
                range
            }
        }

        private fun deflateRanges(values: List<List<Long>>, blobSize: Long): List<DeflateRange> {
            var position = 0L
            return values.map { value ->
                if (value.size != 4 || value[3] !in 0L..9L) throw ApkDeltaException("Deflate plan entry is malformed")
                val range = DeflateRange(value[0], value[1], value[2], value[3].toInt())
                requireSize(range.uncompressedSize)
                requireSize(range.compressedSize)
                if (range.blobOffset !in position..blobSize || range.uncompressedSize > blobSize - range.blobOffset) {
                    throw ApkDeltaException("Deflate plan is out of order")
                }
                position = range.end
                range
            }
        }

        private fun requireSize(value: Long) {
            if (value !in 0..MAX_FILE_BYTES) throw ApkDeltaException("Patch declares an impossible size")
        }

        private fun RawTarget.toTarget(): ApkDeltaTarget {
            requireSize(size)
            if (!SHA256_PATTERN.matches(sha256)) throw ApkDeltaException("Patch checksum is malformed")
            return ApkDeltaTarget(size, sha256)
        }

        private val SHA256_PATTERN = Regex("[0-9a-f]{64}")
    }

    @Serializable
    private data class RawHeader(
        val format: Int,
        val old: RawTarget,
        val new: RawTarget,
        @SerialName("old_inflate") val oldInflate: List<List<Long>>,
        @SerialName("new_deflate") val newDeflate: List<List<Long>>,
        @SerialName("new_blob_size") val newBlobSize: Long,
        val streams: RawStreams
    )

    @Serializable
    private data class RawTarget(val size: Long, val sha256: String)

    @Serializable
    private data class RawStreams(val control: Long, val diff: Long, val extra: Long)
}
