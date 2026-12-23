package moe.ouom.neriplayer.kmp.library

import kotlin.concurrent.Volatile
import kotlinx.serialization.Serializable
import moe.ouom.neriplayer.kmp.model.AudioQuality
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.ResolvedStream
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.LenientJson
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.netease.runCatchingApi

/** 流缓存，由应用那边管 */
interface AudioFiles {
    /** 从头到尾都存下来了，不联网也能放 */
    fun isComplete(cacheKey: String): Boolean
}

/**
 * 听过的歌在本机缓存了哪几份。
 *
 * 选的音质已经有完整的一份时直接放，不用再问平台要地址；连不上平台时，有哪份就放哪份
 */
class KeptAudio internal constructor(private val database: Database, private val now: () -> Long) {
    @Volatile
    var files: AudioFiles? = null

    /** [asksFirst] 为真时先问平台，问不到才用本机的 */
    internal suspend fun orResolve(song: Song, quality: AudioQuality, asksFirst: Boolean, resolve: suspend () -> ResolvedStream): ResolvedStream {
        if (!asksFirst) find(song, quality)?.let { return it }
        val stream = try {
            resolve()
        } catch (error: NeriException) {
            return find(song) ?: throw error
        }
        // 会员到期以后平台只给试听，以前存下来的整首还能放
        if (stream.isPreview) return find(song) ?: stream
        remember(song, stream)
        return stream
    }

    /** 不写 [quality] 时有哪份算哪份：先用歌曲自己平台的，再挑音质高的 */
    private suspend fun find(song: Song, quality: AudioQuality? = null): ResolvedStream? = runCatchingApi {
        val files = files ?: return@runCatchingApi null
        val copies = database.use {
            query("SELECT cache_key, payload FROM kept_audio WHERE song_key = ?", song.key) { it.getText(0) to it.getText(1) }
        }.mapNotNull { (key, payload) -> runCatching { LenientJson.decodeFromString(Copy.serializer(), payload) }.getOrNull()?.let { key to it } }
        val (key, copy) = copies
            .filter { (_, copy) -> quality == null || copy.serves(quality.fit(song.platform)) }
            .sortedWith(compareBy<Pair<String, Copy>> { it.second.replacement != null }.thenByDescending { it.second.quality })
            .firstOrNull { (key, _) -> files.isComplete(key) } ?: return@runCatchingApi null
        database.use { execute("UPDATE kept_audio SET used_at = ? WHERE song_key = ? AND cache_key = ?", now(), song.key, key) }
        copy.restore(key, now())
    }

    private suspend fun remember(song: Song, stream: ResolvedStream) {
        if (stream.isOnDevice) return
        runCatchingApi {
            val payload = LenientJson.encodeToString(Copy.serializer(), Copy(stream))
            database.transaction {
                execute("INSERT OR REPLACE INTO kept_audio VALUES (?, ?, ?, ?)", song.key, stream.cacheKey, payload, now())
                execute("DELETE FROM kept_audio WHERE used_at < (SELECT used_at FROM kept_audio ORDER BY used_at DESC LIMIT 1 OFFSET ?)", LIMIT - 1)
            }
        }
    }

    /** 不存地址：它很快过期，自建服务器的地址里还带着登录信息 */
    @Serializable
    private class Copy(
        val quality: AudioQuality? = null,
        val mimeType: String? = null,
        val fileExtension: String,
        val contentLength: Long = 0,
        val bitrateKbps: Int = 0,
        val videoId: String? = null,
        val videoPart: Long = 0,
        val replacement: Platform? = null
    ) {
        constructor(stream: ResolvedStream) : this(
            stream.quality, stream.mimeType, stream.fileExtension, stream.contentLength, stream.bitrateKbps, stream.videoId, stream.videoPart, stream.replacement
        )

        /** 比选的更好也行，更省流量。环绕声、杜比这些听感不同，只在正好选了它时才算 */
        fun serves(wanted: AudioQuality): Boolean =
            replacement == null && quality != null && (quality == wanted || quality > wanted && quality <= AudioQuality.HIRES)

        fun restore(key: String, now: Long) = ResolvedStream(
            url = "$SCHEME:audio", mimeType = mimeType, fileExtension = fileExtension, contentLength = contentLength, bitrateKbps = bitrateKbps,
            cacheKey = key, isKept = true, quality = quality, resolvedAtMs = now, videoId = videoId, videoPart = videoPart, replacement = replacement
        )
    }

    private companion object {
        /** 正要放时文件被清掉了，这个地址打不开，播放器会按出错重新要一次 */
        const val SCHEME = "neri-kept"
        const val LIMIT = 2_000
    }
}
