package moe.ouom.neriplayer.kmp.mod

import java.io.IOException
import moe.ouom.neriplayer.data.model.extension.ModStream
import moe.ouom.neriplayer.kmp.model.AudioQuality
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.ResolvedStream
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.mod.audio.ModAudio

/** 播放和下载从模组拿地址。地址里的模组标识要原样留着，取文件时凭它核对这个模组能去哪里 */
internal class ModSounds(private val audio: ModAudio, private val songs: SongBridge, private val now: () -> Long) {
    /** 模组自己的歌 */
    suspend fun resolve(song: Song, quality: AudioQuality): ResolvedStream = modGuarded { playable(audio.resolve(songs.item(song), quality.forMods)) }

    /** 给平台的歌换源。没有模组能换时只做一次内存判断，换不到就当没问过 */
    suspend fun replacement(song: Song, quality: AudioQuality, unavailable: Boolean): ResolvedStream? {
        val item = songs.item(song)
        if (!audio.canReplace(item, unavailable)) return null
        return try {
            audio.replace(item, quality.forMods, unavailable)?.let(::playable)?.copy(replacement = Platform.MOD)
        } catch (_: IOException) {
            null
        }
    }

    private fun playable(stream: ModStream): ResolvedStream {
        // 播放列表只是一张清单，还不会把它列出的分片接成一首歌
        val file = (listOf(stream.url) + stream.candidateUrls).firstOrNull { it !in stream.playlistUrls }
            ?: throw IOException("segmented audio (m3u8) is not supported on iOS yet")
        return ResolvedStream(
            url = file, mimeType = stream.mimeType, fileExtension = extensionOf(file.substringBefore('#').substringBefore('?'), stream.mimeType),
            // 同一首歌换了来路就不是同一个文件，不能接着用上次的缓存
            cacheKey = "${stream.cacheKey}-${stream.origin}", quality = qualities[stream.quality], resolvedAtMs = now()
        )
    }

    private fun extensionOf(path: String, type: String?): String {
        val written = path.substringAfterLast('/').substringAfterLast('.', "").lowercase()
        if (written in extensions) return written
        return types.entries.firstOrNull { it.key in type.orEmpty().lowercase() }?.value ?: "mp3"
    }

    /** 模组那边沿用网易云的档位键 */
    private val AudioQuality.forMods: String get() = when (this) {
        AudioQuality.LOW, AudioQuality.STANDARD -> "standard"
        AudioQuality.HIGHER, AudioQuality.HIGH -> "exhigh"
        AudioQuality.LOSSLESS -> "lossless"
        else -> "hires"
    }

    private companion object {
        val qualities = mapOf(
            "standard" to AudioQuality.STANDARD, "exhigh" to AudioQuality.HIGH, "lossless" to AudioQuality.LOSSLESS, "hires" to AudioQuality.HIRES
        )
        val extensions = setOf("mp3", "flac", "m4a", "aac", "mp4", "wav", "ogg", "opus")
        val types = mapOf("flac" to "flac", "mp4" to "m4a", "aac" to "aac", "wav" to "wav", "ogg" to "ogg")
    }
}
