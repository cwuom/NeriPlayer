package moe.ouom.neriplayer.lanltw.media

import kotlinx.serialization.json.Json
import moe.ouom.neriplayer.data.model.lan.LanSharedPresentation

object LanPresentationCodec {
    const val MAX_BYTES = 8L * 1024 * 1024
    private val json = Json { ignoreUnknownKeys = true }
    private fun encodeJson(value: LanSharedPresentation): ByteArray =
        json.encodeToString(LanSharedPresentation.serializer(), value).toByteArray(Charsets.UTF_8)

    fun encode(value: LanSharedPresentation): ByteArray =
        encodeJson(value).also { check(it.size <= MAX_BYTES) { "METADATA_LIMIT" } }

    /** 歌词装不下或有错时先去掉译文和音译，原文还能送到；还不行才整份不送 */
    internal fun encodeForTransfer(value: LanSharedPresentation): ByteArray {
        val plain = value.copy(translations = emptyList(), romanized = emptyList())
        for (choice in listOf(value, plain)) {
            if (!validLyrics(choice)) continue
            val bytes = encodeJson(choice)
            if (bytes.size <= MAX_BYTES) return bytes
        }
        return encode(plain.copy(lyrics = emptyList()))
    }

    fun decode(bytes: ByteArray): LanSharedPresentation {
        check(bytes.size <= MAX_BYTES) { "METADATA_LIMIT" }
        return json.decodeFromString(LanSharedPresentation.serializer(), bytes.toString(Charsets.UTF_8)).also { value ->
            check(value.name.length <= 512 && value.artist.length <= 512 && value.album.length <= 1024) { "SOURCE" }
            check(value.cover?.valid(MAX_BYTES) != false) { "SOURCE" }
            check(validLyrics(value)) { "METADATA_LIMIT" }
        }
    }

    private fun validLyrics(value: LanSharedPresentation): Boolean =
        listOf(value.lyrics, value.translations, value.romanized).all { lines ->
            lines.size <= 30000 && lines.all { line ->
                line.text.length <= 16000 && (line.words?.size ?: 0) <= 16000 &&
                    line.startTimeMs >= 0 && line.endTimeMs >= line.startTimeMs &&
                    line.words.orEmpty().all { it.startTimeMs >= 0 && it.endTimeMs >= it.startTimeMs && it.charCount >= 0 }
            }
        }
}
