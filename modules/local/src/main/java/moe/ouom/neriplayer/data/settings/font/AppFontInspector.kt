package moe.ouom.neriplayer.data.settings.font

import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile

internal const val MAX_CUSTOM_FONT_BYTES: Long = 50L * 1024L * 1024L
private const val MAX_FONT_DISPLAY_NAME_LENGTH = 120
private const val SFNT_OFFSET_TABLE_BYTES = 12
private const val SFNT_TABLE_RECORD_BYTES = 16
private const val MAX_HEADER_INSPECT_BYTES = 16 * 1024
private const val FVAR_HEADER_BYTES = 16
private const val FVAR_MIN_AXIS_RECORD_BYTES = 20
private const val MAX_FVAR_INSPECT_BYTES = 16 * 1024

private const val SFNT_TAG_TRUETYPE = 0x00010000
private const val SFNT_TAG_TRUE = 0x74727565 // "true"
private const val SFNT_TAG_OTTO = 0x4F54544F // "OTTO"
private const val SFNT_TAG_FVAR = 0x66766172 // "fvar"
private const val FVAR_AXIS_WGHT = 0x77676874 // "wght"

private val SUPPORTED_FONT_EXTENSIONS = setOf("ttf", "otf")
private val PLAUSIBLE_EXTENSION_PATTERN = Regex("^[a-z][a-z0-9]{0,7}$")

enum class AppFontFormat(val extension: String) {
    TRUETYPE("ttf"),
    OPENTYPE("otf")
}

data class AppFontInspection(
    val format: AppFontFormat,
    val isVariableFont: Boolean,
    val hasWeightAxis: Boolean = false
)

sealed interface AppFontInspectResult {
    data class Valid(val inspection: AppFontInspection) : AppFontInspectResult
    data object UnsupportedFormat : AppFontInspectResult
    data object InvalidFont : AppFontInspectResult
}

private data class SfntTableRecord(
    val offset: Long,
    val length: Long
)

object AppFontInspector {
    fun isSupportedExtension(extension: String?): Boolean =
        extension?.lowercase() in SUPPORTED_FONT_EXTENSIONS

    fun extensionOfFontName(displayName: String?): String? {
        val candidate = displayName?.substringAfterLast('.', "")?.lowercase()
        return candidate?.takeIf { it in SUPPORTED_FONT_EXTENSIONS }
    }

    /**
     * 仅拦截明显属于其他文件类型的扩展名（以字母开头，如 .ttc/.woff2/.zip），
     * 避免把无扩展名但带版本号点号的名称（如 "Source Han Sans v1.2"）误判为不支持格式。
     */
    fun hasRejectedExtension(displayName: String?): Boolean {
        val leaf = displayName?.replace('\\', '/')?.substringAfterLast('/')?.trim().orEmpty()
        val dotIndex = leaf.lastIndexOf('.')
        if (dotIndex <= 0 || dotIndex == leaf.lastIndex) return false
        val suffix = leaf.substring(dotIndex + 1).lowercase()
        if (suffix in SUPPORTED_FONT_EXTENSIONS) return false
        return PLAUSIBLE_EXTENSION_PATTERN.matches(suffix)
    }

    fun normalizeFontDisplayName(rawName: String?, fallbackExtension: String): String {
        val safeExtension = fallbackExtension.lowercase().takeIf { it in SUPPORTED_FONT_EXTENSIONS } ?: "ttf"
        val leaf = rawName
            ?.replace('\\', '/')
            ?.substringAfterLast('/')
            ?.filterNot { it.isISOControl() }
            ?.trim()
            .orEmpty()
        if (leaf.isBlank()) return "custom.$safeExtension"
        if (leaf.length <= MAX_FONT_DISPLAY_NAME_LENGTH) return leaf
        return leaf.take(MAX_FONT_DISPLAY_NAME_LENGTH).trimEnd().ifBlank { "custom.$safeExtension" }
    }

    fun inspectFontFile(file: File): AppFontInspectResult {
        if (!file.isFile || !file.canRead()) return AppFontInspectResult.InvalidFont
        val fileLength = file.length()
        if (fileLength < SFNT_OFFSET_TABLE_BYTES || fileLength > MAX_CUSTOM_FONT_BYTES) {
            return AppFontInspectResult.InvalidFont
        }
        val header = readHeaderPrefix(file, fileLength) ?: return AppFontInspectResult.InvalidFont
        return inspectSfnt(header, header.size) { record ->
            readFvarHasWeightAxis(file, fileLength, header, record)
        }
    }

    fun inspectFontBytes(bytes: ByteArray, length: Int = bytes.size): AppFontInspectResult {
        if (length < SFNT_OFFSET_TABLE_BYTES || length > bytes.size) {
            return AppFontInspectResult.InvalidFont
        }
        return inspectSfnt(bytes, length) { record ->
            inspectFvarSlice(bytes, length, record)
        }
    }

    private fun inspectSfnt(
        bytes: ByteArray,
        length: Int,
        resolveWeightAxis: (SfntTableRecord) -> Boolean
    ): AppFontInspectResult {
        val format = parseSfntFormat(readInt32BigEndian(bytes, 0))
            ?: return AppFontInspectResult.UnsupportedFormat
        val numTables = readUInt16BigEndian(bytes, 4)
        if (numTables == 0) return AppFontInspectResult.InvalidFont
        val directoryEnd = SFNT_OFFSET_TABLE_BYTES + numTables * SFNT_TABLE_RECORD_BYTES
        if (length < directoryEnd) return AppFontInspectResult.InvalidFont
        val fvarRecord = findTableRecord(bytes, numTables, SFNT_TAG_FVAR)
        val hasWeightAxis = fvarRecord?.let(resolveWeightAxis) == true
        return AppFontInspectResult.Valid(
            AppFontInspection(
                format = format,
                isVariableFont = fvarRecord != null,
                hasWeightAxis = hasWeightAxis
            )
        )
    }

    private fun readHeaderPrefix(file: File, fileLength: Long): ByteArray? {
        val toRead = minOf(fileLength, MAX_HEADER_INSPECT_BYTES.toLong()).toInt()
        val header = ByteArray(toRead)
        val read = runCatching {
            file.inputStream().use { input -> readFully(input, header) }
        }.getOrElse { return null }
        return if (read == header.size) header else header.copyOf(read)
    }

    private fun readFvarHasWeightAxis(
        file: File,
        fileLength: Long,
        header: ByteArray,
        record: SfntTableRecord
    ): Boolean {
        if (record.length < FVAR_HEADER_BYTES || record.offset < 0L) return false
        val endOffset = record.offset + record.length
        if (endOffset > fileLength) return false
        if (endOffset <= header.size.toLong()) {
            return inspectFvarSlice(header, header.size, record)
        }
        val toRead = minOf(record.length, MAX_FVAR_INSPECT_BYTES.toLong()).toInt()
        val slice = ByteArray(toRead)
        val read = runCatching {
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(record.offset)
                var total = 0
                while (total < slice.size) {
                    val count = raf.read(slice, total, slice.size - total)
                    if (count < 0) break
                    total += count
                }
                total
            }
        }.getOrElse { return false }
        return fvarBytesContainWeightAxis(slice, 0, read)
    }

    private fun inspectFvarSlice(bytes: ByteArray, length: Int, record: SfntTableRecord): Boolean {
        if (record.length < FVAR_HEADER_BYTES || record.offset < 0L) return false
        val endOffset = record.offset + record.length
        if (endOffset > length.toLong()) return false
        return fvarBytesContainWeightAxis(bytes, record.offset.toInt(), record.length.toInt())
    }

    private fun fvarBytesContainWeightAxis(bytes: ByteArray, start: Int, available: Int): Boolean {
        if (available < FVAR_HEADER_BYTES || start < 0 || start + available > bytes.size) return false
        val majorVersion = readUInt16BigEndian(bytes, start)
        if (majorVersion != 1) return false
        val axesOffset = readUInt16BigEndian(bytes, start + 4)
        val axisCount = readUInt16BigEndian(bytes, start + 8)
        val axisSize = readUInt16BigEndian(bytes, start + 10)
        if (axisCount == 0 || axisSize < FVAR_MIN_AXIS_RECORD_BYTES) return false
        for (index in 0 until axisCount) {
            val axisPos = axesOffset + index * axisSize
            if (axisPos + 4 > available) return false
            if (readInt32BigEndian(bytes, start + axisPos) == FVAR_AXIS_WGHT) return true
        }
        return false
    }

    private fun parseSfntFormat(tag: Int): AppFontFormat? = when (tag) {
        SFNT_TAG_TRUETYPE, SFNT_TAG_TRUE -> AppFontFormat.TRUETYPE
        SFNT_TAG_OTTO -> AppFontFormat.OPENTYPE
        else -> null
    }

    private fun findTableRecord(bytes: ByteArray, numTables: Int, targetTag: Int): SfntTableRecord? {
        for (index in 0 until numTables) {
            val offset = SFNT_OFFSET_TABLE_BYTES + index * SFNT_TABLE_RECORD_BYTES
            if (readInt32BigEndian(bytes, offset) == targetTag) {
                return SfntTableRecord(
                    offset = readUInt32BigEndian(bytes, offset + 8),
                    length = readUInt32BigEndian(bytes, offset + 12)
                )
            }
        }
        return null
    }

    internal fun readFully(input: InputStream, buffer: ByteArray): Int {
        var total = 0
        while (total < buffer.size) {
            val count = input.read(buffer, total, buffer.size - total)
            if (count < 0) break
            if (count == 0) {
                val single = input.read()
                if (single < 0) break
                buffer[total++] = single.toByte()
            } else {
                total += count
            }
        }
        return total
    }

    private fun readUInt16BigEndian(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)

    private fun readInt32BigEndian(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)

    private fun readUInt32BigEndian(bytes: ByteArray, offset: Int): Long =
        readInt32BigEndian(bytes, offset).toLong() and 0xFFFFFFFFL
}
