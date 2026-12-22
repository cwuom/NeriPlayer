@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.url.cache

import androidx.media3.common.MediaItem
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.media.PlaybackMediaItemFactory
import moe.ouom.neriplayer.core.player.preferences.PlayerPreferencesOwner
import moe.ouom.neriplayer.core.player.quality.TrafficAwarePlaybackQuality
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.core.player.url.PlaybackCacheDescriptors
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.server.isServerSong

internal class PlaybackMediaItems(
    private val engine: PlayerEngineHandles,
    private val playerPreferences: PlayerPreferencesOwner,
    private val trafficAwarePlaybackQuality: TrafficAwarePlaybackQuality,
    private val playbackCacheDescriptors: PlaybackCacheDescriptors
) {
    internal fun computeCacheKey(
        song: SongItem,
        youtubeQualityOverride: String? = null,
        youtubePreferM4aOverride: Boolean? = null
    ): String = PlaybackMediaItemFactory.cacheKey(
        song = song,
        context = engine.application,
        youtubeQualityOverride = youtubeQualityOverride,
        youtubePreferM4a = youtubePreferM4aOverride ?: YOUTUBE_PLAYBACK_PREFER_M4A,
        neteaseFallbackEnabled = ::isNeteaseFallbackEnabled,
        youtubeQuality = trafficAwarePlaybackQuality::effectiveYouTubeQuality,
        biliQuality = trafficAwarePlaybackQuality::effectiveBiliQuality,
        neteaseQuality = trafficAwarePlaybackQuality::effectiveNeteaseQuality
    )

    /** [primaryKey] 没有完整缓存时，这首歌还能直接放的缓存键，先试的在前 */
    internal fun reusableCacheKeys(song: SongItem, primaryKey: String, offline: Boolean): List<String> {
        if (song.isServerSong() || LocalSongSupport.isLocalSong(song, engine.application)) return emptyList()
        val source = platformSourceOf(song)
        val selected = when (source) {
            PlaybackAudioSource.YOUTUBE_MUSIC -> trafficAwarePlaybackQuality.effectiveYouTubeQuality()
            PlaybackAudioSource.BILIBILI -> trafficAwarePlaybackQuality.effectiveBiliQuality()
            else -> trafficAwarePlaybackQuality.effectiveNeteaseQuality()
        }
        // 换源开关只改网易云的键名，两边存的都是同一份官方音频，开关切换后不必重新下载
        val namespaces = if (source == PlaybackAudioSource.NETEASE) {
            isNeteaseFallbackEnabled().let { listOf(it, !it) }
        } else {
            listOf(false)
        }
        val qualities = listOf(selected) + trafficAwarePlaybackQuality.otherPlayableQualities(source, selected, offline)
        return qualities.flatMap { quality ->
            namespaces.map { fallbackNamespace -> cacheKeyFor(song, quality, fallbackNamespace) }
        }.distinct() - primaryKey
    }

    private fun cacheKeyFor(song: SongItem, quality: String, neteaseFallback: Boolean): String =
        PlaybackMediaItemFactory.cacheKey(
            song = song,
            context = engine.application,
            youtubeQualityOverride = quality,
            youtubePreferM4a = YOUTUBE_PLAYBACK_PREFER_M4A,
            neteaseFallbackEnabled = { neteaseFallback },
            youtubeQuality = { quality },
            biliQuality = { quality },
            neteaseQuality = { quality }
        )

    private fun isNeteaseFallbackEnabled(): Boolean {
        val quality = playerPreferences.quality
        return quality.neteaseAutoSourceSwitchEnabled || quality.neteaseLocalSourceFallbackEnabled
    }

    internal fun buildMediaItem(
        song: SongItem,
        url: String,
        cacheKey: String,
        mimeType: String? = null,
        allowCustomCacheKey: Boolean = true
    ): MediaItem = PlaybackMediaItemFactory.mediaItem(
        song,
        url,
        cacheKey,
        mimeType,
        { if (allowCustomCacheKey) playbackCacheDescriptors.safeCustomPlaybackCacheKey(cacheKey) else null }
    )
}

/** 在线歌曲自己的平台；不区分服务器和本地歌曲，调用方先排除 */
internal fun platformSourceOf(song: SongItem): PlaybackAudioSource = when {
    PlaybackMediaItemFactory.isYouTubeSource(song) -> PlaybackAudioSource.YOUTUBE_MUSIC
    PlaybackMediaItemFactory.isBiliSource(song) -> PlaybackAudioSource.BILIBILI
    else -> PlaybackAudioSource.NETEASE
}

internal const val YOUTUBE_PLAYBACK_PREFER_M4A = false
