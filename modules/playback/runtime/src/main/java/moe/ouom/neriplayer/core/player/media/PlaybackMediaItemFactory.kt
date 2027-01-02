@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.media

import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.data.model.extension.SongLabels
import moe.ouom.neriplayer.data.model.extension.isExternalCatalogSong
import moe.ouom.neriplayer.data.model.server.ServerRadioRef
import moe.ouom.neriplayer.data.model.server.ServerSongRef

import moe.ouom.neriplayer.data.identity.stableKey

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import java.security.MessageDigest
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.insight.PlayingAudioLookup
import moe.ouom.neriplayer.core.player.spatial.PlayingRecording
import moe.ouom.neriplayer.core.player.url.stripListenTogetherStreamQualityMetadata
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.SongSourceTags
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.biliPartLookupOrNull
import moe.ouom.neriplayer.platform.youtube.api.transport.extractYouTubeMusicVideoId
import moe.ouom.neriplayer.platform.youtube.media.isYouTubeMusicSong
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels

internal object PlaybackMediaItemFactory {
    const val BILI_SOURCE_TAG = SongSourceTags.BILIBILI
    private const val PART_TAG_BYTES = 8

    fun cacheKey(
        song: SongItem,
        context: Context,
        youtubeQualityOverride: String?,
        youtubePreferM4a: Boolean,
        neteaseFallbackEnabled: () -> Boolean,
        youtubeQuality: () -> String,
        biliQuality: () -> String,
        neteaseQuality: () -> String
    ): String {
        ServerSongRef.from(song)?.let { return it.cacheKey }
        ModSongRef.from(song)?.let { return it.cacheKey(neteaseQuality()) }
        ServerRadioRef.from(song)?.let { return it.cacheKey }
        if (LocalSongSupport.isLocalSong(song, context)) return "local-${song.stableKey().hashCode()}"
        if (isYouTubeSource(song)) {
            return youtubeSongCacheKey(song, youtubeQualityOverride, youtubePreferM4a, youtubeQuality)
        }
        if (isBiliSource(song)) return biliSongCacheKey(song, biliQuality)
        return neteaseCacheKey(song.id, neteaseQuality(), neteaseFallbackEnabled())
    }

    /** [key] 是不是这首歌从自己的平台播放时的缓存，不管哪种音质；换源、一起听转来的地址和服务器歌曲都不是 */
    fun isOwnPlatformKey(song: SongItem, key: String): Boolean {
        val recording = ownRecording(song) ?: return false
        return key.startsWith(recording) || isBiliSource(song) && !isYouTubeSource(song) && key == sharedBiliKey(song, key)
    }

    /** 这首歌在自己平台上的那份录音，不分音质；它的缓存键都以这个开头。换源或来自服务器、模组的歌没有 */
    fun ownRecording(song: SongItem): String? = when {
        song.isExternalCatalogSong() -> null
        isYouTubeSource(song) -> youtubeSongCacheKey(song, "", preferM4a = false) { "" }
        isBiliSource(song) -> biliSongCacheKey(song) { "" }
        else -> "netease-${song.id}-"
    }

    fun isYouTubeSource(song: SongItem): Boolean =
        song.channelId == ListenTogetherChannels.YOUTUBE_MUSIC || isYouTubeMusicSong(song)

    private fun youtubeSongCacheKey(
        song: SongItem,
        qualityOverride: String?,
        preferM4a: Boolean,
        quality: () -> String
    ): String {
        val videoId = song.audioId ?: extractYouTubeMusicVideoId(song.mediaUri).orEmpty()
        return youtubeCacheKey(videoId, qualityOverride ?: quality(), preferM4a)
    }

    fun isBiliSource(song: SongItem): Boolean =
        song.channelId == ListenTogetherChannels.BILIBILI || song.album.startsWith(BILI_SOURCE_TAG)

    private fun biliSongCacheKey(song: SongItem, quality: () -> String): String =
        biliCacheKey(song, biliPartTag(song) ?: savedBiliPart(song), quality())

    private fun biliCacheKey(song: SongItem, part: String?, quality: String): String =
        listOfNotNull("bili", song.audioId ?: song.id.toString(), part, quality).joinToString("-")

    /**
     * 没写明分 P 的 B 站歌曲按歌名选分 P，同一视频的两首歌可能不是同一段音频，要靠这个分开存。
     * 模组改了显示的歌名也还是原来那段；歌曲自己写明了分 P 时为空
     */
    fun biliPartTag(song: SongItem): String? {
        val lookup = SongLabels.original(song).biliPartLookupOrNull() ?: return null
        val chosenBy = with(lookup) { listOf(avid, avidIsSource, bvid.orEmpty(), name) }.joinToString("\n")
        val digest = MessageDigest.getInstance("SHA-256").digest(chosenBy.toByteArray(Charsets.UTF_8))
        // 开头的字母让它不会和数字的 cid 混淆
        return "n" + digest.take(PART_TAG_BYTES).joinToString("") { "%02x".format(it) }
    }

    /** 没写明有效分 P 的歌以前不看歌名就存，[key] 这一档音质当时用的键；其他歌曲为空 */
    fun sharedBiliKey(song: SongItem, key: String): String? =
        if (key.startsWith("bili-") && biliPartTag(song) != null) biliCacheKey(song, savedBiliPart(song), key.substringAfterLast('-')) else null

    /** 歌曲里存着的分 P，不一定有效 */
    private fun savedBiliPart(song: SongItem): String? = song.subAudioId ?: biliCidFromAlbum(song.album)

    private fun biliCidFromAlbum(album: String): String? = album
        .substringAfter('|', "")
        .substringBefore('|')
        .takeIf { it.isNotBlank() }

    fun neteaseCacheKey(songId: Long, preferredQuality: String, useFallbackNamespace: Boolean): String {
        val quality = preferredQuality.trim().lowercase().ifBlank { "exhigh" }
        return if (useFallbackNamespace) {
            "netease-$songId-$quality-fallback-v1"
        } else {
            "netease-$songId-$quality"
        }
    }

    fun neteasePreviewCacheKey(songId: Long, preferredQuality: String): String {
        val quality = preferredQuality.trim().lowercase().ifBlank { "exhigh" }
        return "netease-preview-v1-$songId-$quality"
    }

    fun youtubeCacheKey(videoId: String, preferredQuality: String, preferM4a: Boolean): String =
        if (preferM4a) {
            "ytmusic-$videoId-$preferredQuality-stable-m4a"
        } else {
            "ytmusic-$videoId-$preferredQuality"
        }

    fun mediaItem(
        song: SongItem,
        url: String,
        cacheKey: String,
        mimeType: String?,
        safeCustomCacheKey: () -> String?
    ): MediaItem {
        val mediaUrl = stripListenTogetherStreamQualityMetadata(url)
        val mediaUri = mediaUrl.toUri()
        logFlacMediaItem(song, mediaUri, mimeType, cacheKey)
        return MediaItem.Builder()
            .setMediaId("${song.id}|${song.album}|${song.mediaUri.orEmpty()}")
            .setUri(mediaUri)
            .setTag(playingRecording(song, mediaUrl, cacheKey))
            .apply {
                applyMimeType(mimeType)
                applyCacheKey(mediaUrl, safeCustomCacheKey)
            }
            .build()
    }

    private fun playingRecording(song: SongItem, url: String, cacheKey: String) = when {
        isLocalMediaUrl(url) -> PlayingRecording(localUrl = url, song = song.stableKey())
        else -> streamedRecording(song, cacheKey)
    }

    /** 缓存键是 [cacheKey] 的那份录音 */
    fun streamedRecording(song: SongItem, cacheKey: String): PlayingRecording = when {
        isOwnPlatformKey(song, cacheKey) -> PlayingRecording(stream = ownRecording(song), song = song.stableKey())
        PlayingAudioLookup.isPreviewCacheKey(cacheKey) -> PlayingRecording()
        else -> PlayingRecording(stream = cacheKey, song = song.stableKey())
    }

    private fun MediaItem.Builder.applyMimeType(mimeType: String?) {
        if (!mimeType.isNullOrBlank()) setMimeType(mimeType)
    }

    private fun MediaItem.Builder.applyCacheKey(url: String, safeCustomCacheKey: () -> String?) {
        if (!isLocalMediaUrl(url)) safeCustomCacheKey()?.let(::setCustomCacheKey)
    }

    private fun isLocalMediaUrl(url: String): Boolean = url.startsWith("file://") ||
        url.startsWith("content://") ||
        url.startsWith("android.resource://") ||
        url.startsWith("/")

    private fun logFlacMediaItem(
        song: SongItem,
        uri: Uri,
        mimeType: String?,
        cacheKey: String
    ) {
        if (uri.path?.endsWith(".flac", ignoreCase = true) != true) return
        NPLogger.d(
            "NERI-PlayerManager",
            "build FLAC media item: songId=${song.id}, host=${uri.host ?: "local"}, " +
                "declaredMimeType=${mimeType ?: "missing"}, cacheKey=$cacheKey"
        )
    }
}
