package moe.ouom.neriplayer.data.model.extension

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.server.isServerSong

private const val MOD_MEDIA_PREFIX = "neri-mod://"
private const val MOD_AUDIO_PREFIX = "v1:"
private const val MAX_ID_BYTES = 6 * 1024
private const val MAX_ENCODED_ID_CHARS = MAX_ID_BYTES / 3 * 4

/**
 * 模组音源里一首歌的身份，可以从歌曲字段还原
 *
 * [songId] 由模组自己定义，应用只负责原样保存和交还，因此歌单、历史和同步都不需要理解它。
 * 卸载再装回同一个模组后，原来存下的歌仍然认得出
 */
data class ModSongRef(val modId: String, val songId: String) {
    val audioId: String get() = "$MOD_AUDIO_PREFIX$modId:${encode(songId)}"
    val mediaUri: String get() = "$MOD_MEDIA_PREFIX$modId/song/${encode(songId)}"

    /** 只用来填 SongItem 的数字字段，去重和请求都用完整身份 */
    val numericId: Long get() = ByteBuffer.wrap(digest()).long or Long.MIN_VALUE

    /** 模组自定义的编号可能很长，缓存键只取摘要 */
    fun cacheKey(quality: String): String =
        "mod-" + digest().take(CACHE_DIGEST_BYTES).joinToString("") { "%02x".format(it) } + "-$quality"

    private fun digest(): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(audioId.toByteArray(Charsets.UTF_8))

    companion object {
        const val CHANNEL = "mod"
        private const val CACHE_DIGEST_BYTES = 16

        /** 太长的编号存得下却还原不出来，收下歌曲之前就要拒绝 */
        fun isUsableId(songId: String): Boolean = songId.isNotEmpty() && songId.toByteArray(Charsets.UTF_8).size <= MAX_ID_BYTES

        private val modIdentifier = Regex("[a-z0-9][a-z0-9_-]*(\\.[a-z0-9_-]+)+")

        fun from(song: SongItem): ModSongRef? {
            if (song.channelId == CHANNEL) fromAudioId(song.audioId)?.let { return it }
            return fromMediaUri(song.mediaUri)
        }

        fun fromAudioId(raw: String?): ModSongRef? {
            if (raw?.startsWith(MOD_AUDIO_PREFIX) != true) return null
            return reference(raw.substring(MOD_AUDIO_PREFIX.length), ":")
        }

        fun fromMediaUri(raw: String?): ModSongRef? {
            // 生成队列身份时每首歌都会经过这里，先用前缀排除
            if (raw?.startsWith(MOD_MEDIA_PREFIX) != true) return null
            return reference(raw.substring(MOD_MEDIA_PREFIX.length), "/song/")
        }

        private fun reference(raw: String, separator: String): ModSongRef? {
            val modId = raw.substringBefore(separator, "")
            val encoded = raw.substringAfter(separator, "")
            if (!modIdentifier.matches(modId) || encoded.length !in 1..MAX_ENCODED_ID_CHARS) return null
            val songId = try {
                String(Base64.getUrlDecoder().decode(encoded), Charsets.UTF_8)
            } catch (_: IllegalArgumentException) {
                return null
            }
            return ModSongRef(modId, songId).takeIf { songId.isNotEmpty() && encode(songId) == encoded }
        }

        private fun encode(raw: String): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(raw.toByteArray(Charsets.UTF_8))
    }
}

fun SongItem.isModSong(): Boolean =
    channelId == ModSongRef.CHANNEL || mediaUri?.startsWith(MOD_MEDIA_PREFIX) == true

/** 来自自建服务器或模组：不属于任何内置平台，取流、歌词和标识都由各自的来源负责 */
fun SongItem.isExternalCatalogSong(): Boolean = isServerSong() || isModSong()
