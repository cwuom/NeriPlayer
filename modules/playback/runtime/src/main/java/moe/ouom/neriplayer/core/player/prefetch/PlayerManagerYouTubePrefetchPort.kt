package moe.ouom.neriplayer.core.player.prefetch

import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.youtube.playback.YouTubePlayableAudio
import moe.ouom.neriplayer.platform.youtube.config.YouTubeFeatureGate

internal object PlayerManagerYouTubePrefetchPort : YouTubePrefetchPort {
    override fun ioScope(): CoroutineScope = PlayerManager.ioScope

    override fun isYouTubeEnabled(): Boolean = YouTubeFeatureGate.isEnabled()

    override fun isApplicationInitialized(): Boolean = PlayerManager.isApplicationInitialized()

    override fun preferredQuality(): String =
        PlayerManager.trafficAwarePlaybackQuality.run { readForNextSong(::effectiveYouTubeQuality) }

    override fun isYouTubeTrack(song: SongItem): Boolean = PlayerManager.isYouTubeMusicTrack(song)

    override fun cacheKey(videoId: String, preferredQuality: String): String =
        PlayerManager.computeYouTubeCacheKey(videoId, preferredQuality)

    override fun playableCacheKeys(videoId: String, preferredQuality: String): List<String> {
        // 这时正式播放不用别的音质的缓存，预取也不能因为有它就跳过
        val modsGoFirst = PlayerManager.trafficAwarePlaybackQuality.readForNextSong {
            PlayerManager.songUrlResolver.modsGoFirst(youTubeSong(videoId))
        }
        if (modsGoFirst) {
            return listOf(cacheKey(videoId, preferredQuality))
        }
        val others = PlayerManager.trafficAwarePlaybackQuality.otherPlayableQualities(
            source = PlaybackAudioSource.YOUTUBE_MUSIC,
            selected = preferredQuality,
            lowerToo = false
        )
        return (listOf(preferredQuality) + others).map { cacheKey(videoId, it) }
    }

    private fun youTubeSong(videoId: String) = SongItem(
        id = 0L,
        name = "",
        artist = "",
        album = "",
        albumId = 0L,
        durationMs = 0L,
        coverUrl = null,
        channelId = ListenTogetherChannels.YOUTUBE_MUSIC,
        audioId = videoId
    )

    override fun warmBootstrap() {
        PlayerManager.youtubeMusicPlaybackRepository.warmBootstrapAsync()
    }

    override fun kickoffPlayableAudioPrefetch(videoId: String, preferredQuality: String) {
        PlayerManager.youtubeMusicPlaybackRepository.kickoffPlayableAudioPrefetch(
            videoId = videoId,
            preferredQualityOverride = preferredQuality,
            requireDirect = false,
            preferM4a = false
        )
    }

    override fun cancelPendingPrefetchResolves(exceptVideoId: String?) {
        PlayerManager.youtubeMusicPlaybackRepository.cancelPendingPrefetchResolves(exceptVideoId)
    }

    override suspend fun resolvePlayableAudio(videoId: String, preferredQuality: String): YouTubePlayableAudio? =
        PlayerManager.youtubeMusicPlaybackRepository.getBestPlayableAudio(
            videoId = videoId,
            preferredQualityOverride = preferredQuality,
            forceRefresh = false,
            requireDirect = false,
            preferM4a = false,
            isPrefetch = true
        )
}
