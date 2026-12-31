package moe.ouom.neriplayer.data.settings.font

import java.io.File

internal const val MAX_CUSTOM_FONT_BYTES: Long = 50L * 1024L * 1024L
private const val SFNT_OFFSET_TABLE_BYTES = 12
private const val SFNT_TABLE_RECORD_BYTES = 16
private const val MAX_HEADER_INSPECT_BYTES = 16 * 1024

private const val SFNT_TAG_TRUETYPE = 0x00010000
private const val SFNT_TAG_TRUE = 0x74727565 // "true"
private const val SFNT_TAG_OTTO = 0x4F54544F // "OTTO"
private const val SFNT_TAG_FVAR = 0x66766172 // "fvar"

private val SUPPORTED_FONT_EXTENSIONS = setOf("ttf", "otf")

enum class AppFontFormat(val extension: String) {
    TRUETYPE("ttf"),
    OPENTYPE("otf")
}

data class AppFontInspection(
    val format: AppFontFormat,
    val isVariableFont: Boolean
)

sealed interface AppFontInspectResult {
    data class Valid(val inspection: AppFontInspection) : AppFontInspectResult
    data object UnsupportedFormat : AppFontInspectResult
    data object InvalidFont : AppFontInspectResult
}

object AppFontInspector {
    fun isSupportedExtension(extension: String?): Boolean =
        extension?.lowercase() in SUPPORTED_FONT_EXTENSIONS

    fun extensionOfFontName(displayName: String?): String? {
        val candidate = displayName?.substringAfterLast('.', "")?.lowercase()
        return candidate?.takeIf { it in SUPPORTED_FONT_EXTENSIONS }
    }

    fun normalizeFontDisplayName(rawName: String?, fallbackExtension: String): String {
        val safeExtension = fallbackExtension.lowercase().takeIf { it in SUPPORTED_FONT_EXTENSIONS } ?: "ttf"
        val leaf = rawName
            ?.replace('\\', '/')
            ?.substringAfterLast('/')
            ?.filterNot { it.isISOControl() }
            ?.trim()
            .orEmpty()
        return leaf.ifBlank { "custom.$safeExtension" }
    }

    fun inspectFontFile(file: File): AppFontInspectResult {
        if (!file.isFile || !file.canRead()) return AppFontInspectResult.InvalidFont
        val length = file.length()
        if (length < SFNT_OFFSET_TABLE_BYTES || length > MAX_CUSTOM_FONT_BYTES) {
            return AppFontInspectResult.InvalidFont
        }
        val toRead = minOf(length, MAX_HEADER_INSPECT_BYTES.toLong()).toInt()
        val header = ByteArray(toRead)
        val read = runCatching {
            file.inputStream().use { input -> readFully(input, header) }
        }.getOrElse { return AppFontInspectResult.InvalidFont }
        return inspectFontBytes(header, read)
    }

    fun inspectFontBytes(bytes: ByteArray, length: Int = bytes.size): AppFontInspectResult {
        if (length < SFNT_OFFSET_TABLE_BYTES) return AppFontInspectResult.UnsupportedFormat
        val format = parseSfntFormat(readInt32BigEndian(bytes, 0))
            ?: return AppFontInspectResult.UnsupportedFormat
        val numTables = readUInt16BigEndian(bytes, 4)
        if (numTables == 0) return AppFontInspectResult.InvalidFont
        val directoryEnd = SFNT_OFFSET_TABLE_BYTES + numTables * SFNT_TABLE_RECORD_BYTES
        if (length < directoryEnd) return AppFontInspectResult.InvalidFont
        return AppFontInspectResult.Valid(
            AppFontInspection(
                format = format,
                isVariableFont = containsTableTag(bytes, numTables, SFNT_TAG_FVAR)
            )
        )
    }

    private fun parseSfntFormat(tag: Int): AppFontFormat? = when (tag) {
        SFNT_TAG_TRUETYPE, SFNT_TAG_TRUE -> AppFontFormat.TRUETYPE
        SFNT_TAG_OTTO -> AppFontFormat.OPENTYPE
        else -> null
    }

    private fun containsTableTag(bytes: ByteArray, numTables: Int, targetTag: Int): Boolean {
        for (index in 0 until numTables) {
            val offset = SFNT_OFFSET_TABLE_BYTES + index * SFNT_TABLE_RECORD_BYTES
            if (readInt32BigEndian(bytes, offset) == targetTag) return true
        }
        return false
    }

    private fun readFully(input: java.io.InputStream, buffer: ByteArray): Int {
        var total = 0
        while (total < buffer.size) {
            val count = input.read(buffer, total, buffer.size - total)
            if (count <= 0) break
            total += count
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
}
