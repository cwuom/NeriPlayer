@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.url.cache

import androidx.media3.common.MediaItem
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.media.PlaybackMediaItemFactory
import moe.ouom.neriplayer.core.player.preferences.PlayerPreferencesOwner
import moe.ouom.neriplayer.core.player.quality.TrafficAwarePlaybackQuality
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.core.player.url.PlaybackCacheDescriptors
import moe.ouom.neriplayer.core.player.url.playbackQualityRank
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.server.isServerSong
import moe.ouom.neriplayer.data.model.extension.isModSong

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
    internal fun reusableCacheKeys(song: SongItem, primaryKey: String, lowerToo: Boolean): List<String> {
        if (song.isServerSong() || LocalSongSupport.isLocalSong(song, engine.application)) return emptyList()
        val source = platformSourceOf(song)
        val selected = when (source) {
            PlaybackAudioSource.YOUTUBE_MUSIC -> trafficAwarePlaybackQuality.effectiveYouTubeQuality()
            PlaybackAudioSource.BILIBILI -> trafficAwarePlaybackQuality.effectiveBiliQuality()
            // 模组的歌按网易云的音质设置取
            else -> trafficAwarePlaybackQuality.effectiveNeteaseQuality()
        }
        val qualities = listOf(selected) + trafficAwarePlaybackQuality.otherPlayableQualities(source, selected, lowerToo)
        return qualities.flatMap { quality -> cacheKeysFor(song, source, quality) }.distinct() - primaryKey
    }

    /** 模组常给不到要的音质：键名写着高一档，存下的可能反而更低。平台的歌有后台复查，不在这里比 */
    internal fun reachesSelectedQuality(audio: PlaybackAudioInfo?): Boolean {
        if (audio?.source != PlaybackAudioSource.MOD) return true
        val selected = playbackQualityRank(audio.source, trafficAwarePlaybackQuality.effectiveNeteaseQuality()) ?: return true
        val actual = playbackQualityRank(audio.source, audio.qualityKey) ?: return true
        return actual >= selected
    }

    /** 同一首歌、同一档音质会因开关或取流方式存在不同键名下，先试现在用的那个 */
    private fun cacheKeysFor(song: SongItem, source: PlaybackAudioSource, quality: String): List<String> = when (source) {
        // 换源开关只改网易云的键名，两边存的都是同一份官方音频，开关切换后不必重新下载
        PlaybackAudioSource.NETEASE -> isNeteaseFallbackEnabled().let { enabled ->
            listOf(enabled, !enabled).map { cacheKeyFor(song, quality, neteaseFallback = it) }
        }
        // 出错重试时存下的是 M4A，哪台设备都能放
        PlaybackAudioSource.YOUTUBE_MUSIC -> listOf(YOUTUBE_PLAYBACK_PREFER_M4A, true).map { cacheKeyFor(song, quality, preferM4a = it) }
        else -> listOf(cacheKeyFor(song, quality))
    }

    private fun cacheKeyFor(
        song: SongItem,
        quality: String,
        neteaseFallback: Boolean = false,
        preferM4a: Boolean = YOUTUBE_PLAYBACK_PREFER_M4A
    ): String =
        PlaybackMediaItemFactory.cacheKey(
            song = song,
            context = engine.application,
            youtubeQualityOverride = quality,
            youtubePreferM4a = preferM4a,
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

/** 在线歌曲自己的平台或模组；不区分服务器和本地的歌曲，调用方先排除 */
internal fun platformSourceOf(song: SongItem): PlaybackAudioSource = when {
    song.isModSong() -> PlaybackAudioSource.MOD
    PlaybackMediaItemFactory.isYouTubeSource(song) -> PlaybackAudioSource.YOUTUBE_MUSIC
    PlaybackMediaItemFactory.isBiliSource(song) -> PlaybackAudioSource.BILIBILI
    else -> PlaybackAudioSource.NETEASE
}

internal const val YOUTUBE_PLAYBACK_PREFER_M4A = false
