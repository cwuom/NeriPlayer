@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.url.cache

import androidx.media3.common.MediaItem
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.media.PlaybackMediaItemFactory
import moe.ouom.neriplayer.core.player.preferences.PlayerPreferencesOwner
import moe.ouom.neriplayer.core.player.quality.TrafficAwarePlaybackQuality
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.core.player.url.PlaybackCacheDescriptors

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
        neteaseFallbackEnabled = {
            val quality = playerPreferences.quality
            quality.neteaseAutoSourceSwitchEnabled || quality.neteaseLocalSourceFallbackEnabled
        },
        youtubeQuality = trafficAwarePlaybackQuality::effectiveYouTubeQuality,
        biliQuality = trafficAwarePlaybackQuality::effectiveBiliQuality,
        neteaseQuality = { trafficAwarePlaybackQuality.effectiveQualityFor(song) }
    )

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

internal const val YOUTUBE_PLAYBACK_PREFER_M4A = false
