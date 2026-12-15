package moe.ouom.neriplayer.data.local.media.tags

import moe.ouom.neriplayer.data.local.media.BOM_CHAR
import moe.ouom.neriplayer.data.local.media.LOCAL_METADATA_PLACEHOLDERS
import moe.ouom.neriplayer.data.local.media.MAX_CONTAINER_METADATA_BYTES
import moe.ouom.neriplayer.data.local.media.MAX_LOCAL_LYRIC_BYTES
import moe.ouom.neriplayer.data.local.media.NUL_CHAR
import moe.ouom.neriplayer.data.local.media.REPLACEMENT_CHAR
import moe.ouom.neriplayer.data.local.media.decodeLegacyChineseContainer
import moe.ouom.neriplayer.data.local.media.decodeLocalMetadataUtf8
import moe.ouom.neriplayer.data.local.media.document.LOCAL_MEDIA_TAG
import moe.ouom.neriplayer.data.local.media.inspection.parseIndexedMetadata
import moe.ouom.neriplayer.data.local.media.repairLocalMetadataText
import android.content.Context
import androidx.core.net.toUri
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.Charset
import java.util.Locale
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.util.EnumMap
import moe.ouom.neriplayer.common.logging.NPLogger

internal fun ContainerMetadata.hasAnyValue(): Boolean {
    return listOf(title, artist, album, albumArtist, composer, genre).any(::hasText) ||
        listOfNotNull(year, trackNumber, discNumber).isNotEmpty()
}

private fun hasText(value: String?): Boolean = !value.isNullOrBlank()

internal fun RandomAccessFile.readFourCc(): String? {
    val bytes = ByteArray(4)
    val read = read(bytes)
    if (read != 4) return null
    return bytes.toString(StandardCharsets.US_ASCII)
}

internal fun RandomAccessFile.readLittleEndianUInt32(): Long {
    val b0 = read()
    val b1 = read()
    val b2 = read()
    val b3 = read()
    if (b3 == -1) return -1L
    return (b0.toLong() and 0xFF) or
        ((b1.toLong() and 0xFF) shl 8) or
        ((b2.toLong() and 0xFF) shl 16) or
        ((b3.toLong() and 0xFF) shl 24)
}

internal fun RandomAccessFile.readChunkBytes(chunkSize: Long, fileLimit: Long): ByteArray? {
    if (chunkSize <= 0L) return ByteArray(0)
    val readableSize = minOf(chunkSize, fileLimit - filePointer, MAX_CONTAINER_METADATA_BYTES)
    if (readableSize <= 0L) return null
    val data = ByteArray(readableSize.toInt())
    val read = read(data)
    return if (read <= 0) null else data.copyOf(read)
}

internal fun ByteArray.readAscii(offset: Int, length: Int): String? {
    if (offset < 0 || length <= 0 || offset + length > size) return null
    return copyOfRange(offset, offset + length).toString(StandardCharsets.US_ASCII)
}

internal fun ByteArray.readFourCc(offset: Int): String? {
    if (offset < 0 || offset + 4 > size) return null
    return copyOfRange(offset, offset + 4).toString(StandardCharsets.US_ASCII)
}

internal fun ByteArray.readLittleEndianUInt32(offset: Int): Long {
    if (offset < 0 || offset + 4 > size) return 0L
    return (this[offset].toLong() and 0xFF) or
        ((this[offset + 1].toLong() and 0xFF) shl 8) or
        ((this[offset + 2].toLong() and 0xFF) shl 16) or
        ((this[offset + 3].toLong() and 0xFF) shl 24)
}

internal fun ByteArray.readBigEndianInt(offset: Int): Int {
    if (offset < 0 || offset + 4 > size) return 0
    return ((this[offset].toInt() and 0xFF) shl 24) or
        ((this[offset + 1].toInt() and 0xFF) shl 16) or
        ((this[offset + 2].toInt() and 0xFF) shl 8) or
        (this[offset + 3].toInt() and 0xFF)
}

internal fun ByteArray.readBigEndianInt24(offset: Int): Int {
    if (offset < 0 || offset + 3 > size) return 0
    return ((this[offset].toInt() and 0xFF) shl 16) or
        ((this[offset + 1].toInt() and 0xFF) shl 8) or
        (this[offset + 2].toInt() and 0xFF)
}

internal fun ByteArray.readSynchsafeInt(offset: Int): Int {
    if (offset < 0 || offset + 4 > size) return 0
    return ((this[offset].toInt() and 0x7F) shl 21) or
        ((this[offset + 1].toInt() and 0x7F) shl 14) or
        ((this[offset + 2].toInt() and 0x7F) shl 7) or
        (this[offset + 3].toInt() and 0x7F)
}

internal fun decodeId3TextFrame(frameData: ByteArray): String? {
    if (frameData.isEmpty()) return null
    val content = frameData.copyOfRange(1, frameData.size)
    val charset = when (frameData[0].toInt() and 0xFF) {
        1 -> StandardCharsets.UTF_16
        2 -> StandardCharsets.UTF_16BE
        3 -> StandardCharsets.UTF_8
        else -> StandardCharsets.ISO_8859_1
    }
    return content.toString(charset)
        .normalizeDecodedText()
        .trim(NUL_CHAR, ' ')
        .let(::repairLocalMetadataText)
        .takeIf { it.isNotBlank() }
}

internal fun parseId3FileMetadataImpl(file: File): ContainerMetadata? {
    if (!file.exists() || !file.isFile) return null
    return runCatching {
        RandomAccessFile(file, "r").use { raf ->
            mergeContainerMetadata(
                primary = readId3v2FileMetadata(raf),
                fallback = readId3v1FileMetadata(raf)
            )
        }
    }.getOrElse {
        NPLogger.w(LOCAL_MEDIA_TAG, "parseId3FileMetadata failed for ${file.absolutePath}: ${it.message}")
        null
    }
}

internal fun parseWaveMetadataImpl(file: File): ContainerMetadata? {
    return runCatching {
        RandomAccessFile(file, "r").use { raf ->
            if (raf.length() < 12L) return@use null
            val riffId = raf.readFourCc() ?: return@use null
            val riffSize = raf.readLittleEndianUInt32()
            val waveId = raf.readFourCc() ?: return@use null
            if (riffId != "RIFF" || waveId != "WAVE") return@use null

            val fileLimit = minOf(raf.length(), riffSize + 8L)
            var infoMetadata: ContainerMetadata? = null
            var id3Metadata: ContainerMetadata? = null

            while (raf.filePointer + 8L <= fileLimit) {
                val chunkId = raf.readFourCc() ?: break
                val chunkSize = raf.readLittleEndianUInt32()
                val chunkDataStart = raf.filePointer
                when {
                    chunkId == "LIST" && chunkSize >= 4L -> {
                        val listType = raf.readFourCc()
                        if (listType == "INFO") {
                            val infoBytes = raf.readChunkBytes(chunkSize - 4L, fileLimit)
                            infoMetadata = mergeContainerMetadata(
                                primary = infoMetadata,
                                fallback = infoBytes?.let(::parseWaveInfoMetadata)
                            )
                        }
                    }

                    chunkId.trimEnd(' ') == "ID3" -> {
                        val id3Bytes = raf.readChunkBytes(chunkSize, fileLimit)
                        id3Metadata = mergeContainerMetadata(
                            primary = id3Metadata,
                            fallback = id3Bytes?.let(::parseId3Metadata)
                        )
                    }
                }

                val nextChunkPosition = chunkDataStart + chunkSize + (chunkSize and 1L)
                if (nextChunkPosition <= raf.filePointer) break
                raf.seek(minOf(nextChunkPosition, fileLimit))
            }

            mergeContainerMetadata(id3Metadata, infoMetadata)
        }
    }.getOrElse {
        NPLogger.w(LOCAL_MEDIA_TAG, "parseWaveMetadata failed for ${file.absolutePath}: ${it.message}")
        null
    }
}

internal fun parseContainerMetadata(file: File): ContainerMetadata? {
    if (!file.exists() || !file.isFile) return null
    return when (file.extension.lowercase()) {
        "wav", "wave" -> parseWaveMetadataImpl(file)
        "mp1", "mp2", "mp3", "aac" -> parseId3FileMetadataImpl(file)
        else -> parseId3FileMetadataImpl(file)
    }
}

internal fun readId3v2FileMetadata(raf: RandomAccessFile): ContainerMetadata? {
    if (raf.length() < 10L) return null
    raf.seek(0)
    val header = ByteArray(10)
    raf.readFully(header)
    if (header.readAscii(0, 3) != "ID3") return null

    val tagSize = header.readSynchsafeInt(6)
    if (tagSize <= 0) {
        return null
    }
    val readableSize = minOf(
        raf.length(),
        10L + tagSize.toLong(),
        MAX_CONTAINER_METADATA_BYTES
    ).toInt()
    if (readableSize <= 10) return null

    raf.seek(0)
    val tagBytes = ByteArray(readableSize)
    raf.readFully(tagBytes)
    return parseId3Metadata(tagBytes)
}

internal fun readId3v1FileMetadata(raf: RandomAccessFile): ContainerMetadata? {
    if (raf.length() < 128L) return null
    raf.seek(raf.length() - 128L)
    val tag = ByteArray(128)
    raf.readFully(tag)
    return parseId3v1Metadata(tag)
}

internal fun parseId3v1Metadata(tag: ByteArray): ContainerMetadata? {
    if (tag.size != 128) return null
    if (tag.readAscii(0, 3) != "TAG") return null

    val metadata = ContainerMetadata(
        title = tag.copyOfRange(3, 33).decodeContainerText(),
        artist = tag.copyOfRange(33, 63).decodeContainerText(),
        album = tag.copyOfRange(63, 93).decodeContainerText(),
        year = tag.copyOfRange(93, 97).decodeContainerText()?.extractYear(),
        trackNumber = id3v1TrackNumber(tag)
    )
    return metadata.takeIf { it.hasAnyValue() }
}

private fun id3v1TrackNumber(tag: ByteArray): Int? {
    if (tag[125] != 0.toByte()) return null
    return (tag[126].toInt() and 0xFF).takeIf { it > 0 }
}

private enum class ContainerTextField(val parse: (String) -> Any?) {
    TITLE({ it }),
    ARTIST({ it }),
    ALBUM({ it }),
    ALBUM_ARTIST({ it }),
    COMPOSER({ it }),
    GENRE({ it }),
    YEAR({ value -> value.extractYear() }),
    TRACK_NUMBER({ value -> parseIndexedMetadata(value) }),
    DISC_NUMBER({ value -> parseIndexedMetadata(value) })
}

private val WAVE_INFO_FIELDS = mapOf(
    "INAM" to ContainerTextField.TITLE,
    "IART" to ContainerTextField.ARTIST,
    "IPRD" to ContainerTextField.ALBUM,
    "IAAR" to ContainerTextField.ALBUM_ARTIST,
    "IENG" to ContainerTextField.COMPOSER,
    "IGNR" to ContainerTextField.GENRE,
    "ICRD" to ContainerTextField.YEAR,
    "ITRK" to ContainerTextField.TRACK_NUMBER,
    "IPRT" to ContainerTextField.DISC_NUMBER
)

private val ID3_FRAME_FIELDS = mapOf(
    "TIT2" to ContainerTextField.TITLE,
    "TT2" to ContainerTextField.TITLE,
    "TPE1" to ContainerTextField.ARTIST,
    "TP1" to ContainerTextField.ARTIST,
    "TALB" to ContainerTextField.ALBUM,
    "TAL" to ContainerTextField.ALBUM,
    "TPE2" to ContainerTextField.ALBUM_ARTIST,
    "TP2" to ContainerTextField.ALBUM_ARTIST,
    "TCOM" to ContainerTextField.COMPOSER,
    "TCM" to ContainerTextField.COMPOSER,
    "TCON" to ContainerTextField.GENRE,
    "TCO" to ContainerTextField.GENRE,
    "TDRC" to ContainerTextField.YEAR,
    "TYER" to ContainerTextField.YEAR,
    "TYE" to ContainerTextField.YEAR,
    "TRCK" to ContainerTextField.TRACK_NUMBER,
    "TRK" to ContainerTextField.TRACK_NUMBER,
    "TPOS" to ContainerTextField.DISC_NUMBER,
    "TPA" to ContainerTextField.DISC_NUMBER
)

private class ContainerMetadataCollector {
    private val values = EnumMap<ContainerTextField, Any>(ContainerTextField::class.java)

    fun offer(field: ContainerTextField?, raw: String?) {
        if (field == null || raw == null || field in values) return
        field.parse(raw)?.let { values[field] = it }
    }

    fun build(): ContainerMetadata? = run {
        ContainerMetadata(
            title = values[ContainerTextField.TITLE] as String?,
            artist = values[ContainerTextField.ARTIST] as String?,
            album = values[ContainerTextField.ALBUM] as String?,
            albumArtist = values[ContainerTextField.ALBUM_ARTIST] as String?,
            composer = values[ContainerTextField.COMPOSER] as String?,
            genre = values[ContainerTextField.GENRE] as String?,
            year = values[ContainerTextField.YEAR] as Int?,
            trackNumber = values[ContainerTextField.TRACK_NUMBER] as Int?,
            discNumber = values[ContainerTextField.DISC_NUMBER] as Int?
        ).takeIf { it.hasAnyValue() }
    }
}

internal fun parseWaveInfoMetadata(bytes: ByteArray): ContainerMetadata? {
    val collector = ContainerMetadataCollector()
    var offset = 0
    while (offset + 8 <= bytes.size) {
        val chunkId = bytes.readFourCc(offset) ?: break
        val chunkSize = bytes.readLittleEndianUInt32(offset + 4).coerceAtMost((bytes.size - offset - 8).toLong())
        val valueStart = offset + 8
        val valueEnd = valueStart + chunkSize.toInt()
        collector.offer(WAVE_INFO_FIELDS[chunkId], bytes.copyOfRange(valueStart, valueEnd).decodeContainerText())
        offset = valueEnd + (chunkSize.toInt() and 1)
    }
    return collector.build()
}

private const val ID3_HEADER_SIZE = 10

internal fun parseId3Metadata(bytes: ByteArray): ContainerMetadata? {
    if (!isId3TagHeader(bytes)) return null
    val majorVersion = bytes[3].toInt() and 0xFF
    val limit = minOf(bytes.size, ID3_HEADER_SIZE + bytes.readSynchsafeInt(6))
    var offset = id3FirstFrameOffset(bytes, majorVersion, limit) ?: return null
    val frameHeaderSize = id3FrameHeaderSize(majorVersion)
    val collector = ContainerMetadataCollector()
    while (offset + frameHeaderSize <= limit) {
        val frameId = id3FrameId(bytes, offset, majorVersion) ?: break
        val frameDataStart = offset + frameHeaderSize
        val frameSize = id3FrameSize(bytes, offset, majorVersion)
        if (!id3FrameFits(frameSize, frameDataStart, limit)) break
        val frameDataEnd = frameDataStart + frameSize
        collector.offer(ID3_FRAME_FIELDS[frameId], decodeId3TextFrame(bytes.copyOfRange(frameDataStart, frameDataEnd)))
        offset = frameDataEnd
    }
    return collector.build()
}

private fun isId3TagHeader(bytes: ByteArray): Boolean {
    return bytes.size >= ID3_HEADER_SIZE && bytes.readAscii(0, 3) == "ID3"
}

internal fun id3FirstFrameOffset(bytes: ByteArray, majorVersion: Int, limit: Int): Int? {
    if (!id3HasExtendedHeader(bytes, majorVersion)) return ID3_HEADER_SIZE
    if (ID3_HEADER_SIZE + 4 > limit) return null
    val extendedSize = id3ExtendedHeaderSize(bytes, majorVersion)
    if (extendedSize < id3MinimumExtendedHeaderSize(majorVersion) || extendedSize > limit - ID3_HEADER_SIZE) {
        return null
    }
    return ID3_HEADER_SIZE + extendedSize.toInt()
}

internal fun id3HasExtendedHeader(bytes: ByteArray, majorVersion: Int): Boolean {
    return majorVersion > 2 && (bytes[5].toInt() and 0x40) != 0
}

private fun id3ExtendedHeaderSize(bytes: ByteArray, majorVersion: Int): Long {
    return if (majorVersion >= 4) {
        bytes.readSynchsafeInt(ID3_HEADER_SIZE).toLong()
    } else {
        // v2.3 的长度不含 size 字段本身，v2.4 则包含
        bytes.readBigEndianInt(ID3_HEADER_SIZE).toLong() + 4L
    }
}

private fun id3MinimumExtendedHeaderSize(majorVersion: Int): Long = if (majorVersion >= 4) 6L else 10L

internal fun id3FrameHeaderSize(majorVersion: Int): Int = if (majorVersion == 2) 6 else 10

internal fun id3FrameId(bytes: ByteArray, offset: Int, majorVersion: Int): String? {
    val frameId = if (majorVersion == 2) {
        bytes.readAscii(offset, 3)
    } else {
        bytes.readFourCc(offset)?.trimEnd(NUL_CHAR, ' ')
    }
    return frameId?.takeIf(String::isNotBlank)
}

internal fun id3FrameSize(bytes: ByteArray, offset: Int, majorVersion: Int): Int {
    return when {
        majorVersion >= 4 -> bytes.readSynchsafeInt(offset + 4)
        majorVersion == 2 -> bytes.readBigEndianInt24(offset + 3)
        else -> bytes.readBigEndianInt(offset + 4)
    }
}

private fun id3FrameFits(frameSize: Int, frameDataStart: Int, limit: Int): Boolean {
    return frameSize > 0 && frameSize <= limit - frameDataStart
}

internal fun mergeContainerMetadata(
    primary: ContainerMetadata?,
    fallback: ContainerMetadata?
): ContainerMetadata? {
    if (primary == null) return fallback
    if (fallback == null) return primary
    return primary.withMissingValuesFrom(fallback)
}

private fun ContainerMetadata.withMissingValuesFrom(fallback: ContainerMetadata): ContainerMetadata {
    return ContainerMetadata(
        title = firstPresent(title, fallback.title),
        artist = firstPresent(artist, fallback.artist),
        album = firstPresent(album, fallback.album),
        albumArtist = firstPresent(albumArtist, fallback.albumArtist),
        composer = firstPresent(composer, fallback.composer),
        genre = firstPresent(genre, fallback.genre),
        year = firstPresent(year, fallback.year),
        trackNumber = firstPresent(trackNumber, fallback.trackNumber),
        discNumber = firstPresent(discNumber, fallback.discNumber)
    )
}

private fun <T : Any> firstPresent(primary: T?, fallback: T?): T? = primary ?: fallback

internal fun String?.takeMeaningfulLocalMetadata(): String? {
    val value = this?.trim()?.let(::repairLocalMetadataText).orEmpty()
    if (value.isBlank()) return null
    return value.takeUnless {
        it.lowercase(Locale.ROOT) in LOCAL_METADATA_PLACEHOLDERS
    }
}

internal fun ByteArray.decodeContainerText(): String? {
    val trimmed = withoutContainerPadding()
    if (trimmed.isEmpty()) return null
    val decoded = detectBomCharset(trimmed)
        ?.let { (charset, offset) -> trimmed.copyOfRange(offset, trimmed.size).decodeContainerBytes(charset) }
        ?: decodeContainerBytesWithBestScore(trimmed)
    return decoded?.takeIf { it.isNotBlank() }
}

private val containerTextCharsets: List<Charset> by lazy {
    listOfNotNull(
        StandardCharsets.UTF_8,
        StandardCharsets.UTF_16LE,
        StandardCharsets.UTF_16BE,
        supportedCharsetOrNull("GB18030"),
        supportedCharsetOrNull("GBK"),
        supportedCharsetOrNull("windows-1252"),
        StandardCharsets.ISO_8859_1
    ).distinct()
}

private fun ByteArray.withoutContainerPadding(): ByteArray {
    return dropLastWhile { it == 0.toByte() || it == 32.toByte() }.toByteArray()
}

private fun ByteArray.decodeContainerBytes(charset: Charset): String {
    return toString(charset).normalizeDecodedText().trim(NUL_CHAR, ' ')
}

private fun decodeContainerBytesWithBestScore(bytes: ByteArray): String? {
    decodeLocalMetadataUtf8(bytes)?.let { decoded ->
        val utf8 = decoded.normalizeDecodedText().trim(NUL_CHAR, ' ')
        // 未声明编码的 UTF8 符号可能也是 GB18030，保留可逆中文候选的评分
        return decodeLegacyChineseContainer(bytes, utf8)
            ?.takeIf { scoreDecodedText(it) > scoreDecodedText(utf8) }
            ?: utf8
    }
    val latin1 = bytes.decodeContainerBytes(StandardCharsets.ISO_8859_1)
    val repaired = repairLocalMetadataText(latin1)
    if (repaired != latin1) return repaired
    decodeLegacyChineseContainer(bytes)?.let { return it }
    return containerTextCharsets
        .filter { charset -> charset.isContainerFallbackCharset(bytes) }
        .maxByOrNull { charset -> scoreDecodedText(bytes.decodeContainerBytes(charset)) }
        ?.let { charset -> bytes.decodeContainerBytes(charset) }
}

private fun Charset.isContainerFallbackCharset(bytes: ByteArray): Boolean {
    return this == StandardCharsets.ISO_8859_1 || name() == "windows-1252" ||
        (bytes.any { it == 0.toByte() } && (this == StandardCharsets.UTF_16LE || this == StandardCharsets.UTF_16BE))
}

internal fun String.extractYear(): Int? {
    val match = Regex("(19|20)\\d{2}").find(this) ?: return null
    return match.value.toIntOrNull()
}

internal fun String.normalizeDecodedText(): String = replace(BOM_CHAR.toString(), "")

internal fun Char.isAsciiLetterOrDigit(): Boolean = code < 0x80 && isLetterOrDigit()

private val CJK_UNIFIED_IDEOGRAPH_RANGES = listOf(0x3400..0x4DBF, 0x4E00..0x9FFF, 0xF900..0xFAFF)

internal fun Char.isCjkUnifiedIdeograph(): Boolean = CJK_UNIFIED_IDEOGRAPH_RANGES.any { code in it }

private val TEXT_BYTE_ORDER_MARKS = listOf(
    byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) to StandardCharsets.UTF_8,
    byteArrayOf(0xFF.toByte(), 0xFE.toByte()) to StandardCharsets.UTF_16LE,
    byteArrayOf(0xFE.toByte(), 0xFF.toByte()) to StandardCharsets.UTF_16BE
)

internal fun detectBomCharset(bytes: ByteArray): Pair<Charset, Int>? {
    val (mark, charset) = TEXT_BYTE_ORDER_MARKS.firstOrNull { (mark, _) -> bytes.startsWithBytes(mark) } ?: return null
    return charset to mark.size
}

private fun ByteArray.startsWithBytes(prefix: ByteArray): Boolean {
    return size >= prefix.size && prefix.indices.all { index -> this[index] == prefix[index] }
}

internal fun scoreDecodedText(text: String): Int {
    val blankPenalty = if (text.isBlank()) 200 else 0
    val lyricBonus = if (text.contains('[') && text.contains(']')) 20 else 0
    return 1000 + text.sumOf(::decodedCharScore) - blankPenalty + lyricBonus
}

private fun decodedCharScore(char: Char): Int {
    return when {
        char == REPLACEMENT_CHAR -> -UNDECODABLE_CHAR_PENALTY
        char == NUL_CHAR -> -(UNDECODABLE_CHAR_PENALTY + CONTROL_CHAR_PENALTY)
        char.isUnexpectedControlChar() -> -CONTROL_CHAR_PENALTY
        char.isAsciiLetterOrDigit() -> 2
        char.isCjkUnifiedIdeograph() -> 4
        else -> 0
    }
}

private const val UNDECODABLE_CHAR_PENALTY = 200

private const val CONTROL_CHAR_PENALTY = 40

private val EXPECTED_TEXT_CONTROL_CHARS = setOf('\n', '\r', '\t')

private fun Char.isUnexpectedControlChar(): Boolean = this < ' ' && this !in EXPECTED_TEXT_CONTROL_CHARS

internal fun readTextContentImpl(context: Context, reference: String): String? {
    val bytes = when {
        reference.startsWith("/") -> try {
            readLimitedTextFile(File(reference))
        } catch (error: CancellationException) {
            throw error
        } catch (error: SecurityException) {
            throw error
        } catch (error: Exception) {
            NPLogger.w(LOCAL_MEDIA_TAG, "read bytes failed for $reference: ${error.message}")
            null
        }
        else -> try {
            context.contentResolver.openInputStream(reference.toUri())
                ?.use(::readLimitedTextStream)
        } catch (error: CancellationException) {
            throw error
        } catch (error: SecurityException) {
            throw error
        } catch (error: Exception) {
            NPLogger.w(LOCAL_MEDIA_TAG, "read stream failed for $reference: ${error.message}")
            null
        }
    } ?: return null

    return decodeTextBytes(bytes)
}

internal fun readTextFileImpl(file: File): String? {
    val bytes = runCatching { readLimitedTextFile(file) }
        .onFailure { NPLogger.w(LOCAL_MEDIA_TAG, "read bytes failed for ${file.absolutePath}: ${it.message}") }
        .getOrNull()
        ?: return null

    return decodeTextBytes(bytes)
}

internal fun readLimitedTextFile(file: File): ByteArray {
    val length = file.length()
    require(length <= MAX_LOCAL_LYRIC_BYTES) { "text file is too large: $length bytes" }
    return file.inputStream().use(::readLimitedTextStream)
}

internal fun readLimitedTextStream(input: InputStream): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var total = 0L
    while (true) {
        val read = input.read(buffer)
        if (read == -1) break
        total += read
        require(total <= MAX_LOCAL_LYRIC_BYTES) { "text stream is too large: $total bytes" }
        output.write(buffer, 0, read)
    }
    return output.toByteArray()
}

internal fun decodeTextBytes(bytes: ByteArray): String? {
    if (bytes.isEmpty()) return ""

    detectBomCharset(bytes)?.let { (charset, offset) ->
        return bytes.copyOfRange(offset, bytes.size).toString(charset).normalizeDecodedText()
    }

    val utf8Text = bytes.toString(StandardCharsets.UTF_8).normalizeDecodedText()
    if (!utf8Text.contains('\uFFFD')) {
        return utf8Text
    }
    return decodeTextWithBestScoringCharset(bytes)
}

private val TEXT_DECODING_CHARSETS: List<Charset> by lazy {
    listOfNotNull(
        StandardCharsets.UTF_8,
        StandardCharsets.UTF_16LE,
        StandardCharsets.UTF_16BE,
        supportedCharsetOrNull("GB18030"),
        supportedCharsetOrNull("GBK")
    ).distinct()
}

internal fun supportedCharsetOrNull(name: String): Charset? = runCatching { Charset.forName(name) }.getOrNull()

private fun decodeTextWithBestScoringCharset(bytes: ByteArray): String? {
    return TEXT_DECODING_CHARSETS
        .maxByOrNull { charset -> scoreDecodedText(bytes.toString(charset).normalizeDecodedText()) }
        ?.let { bytes.toString(it).normalizeDecodedText() }
}
