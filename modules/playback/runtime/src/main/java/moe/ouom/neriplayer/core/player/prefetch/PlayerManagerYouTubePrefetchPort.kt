package moe.ouom.neriplayer.core.player.prefetch

import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.youtube.playback.YouTubePlayableAudio
import moe.ouom.neriplayer.platform.youtube.config.YouTubeFeatureGate

internal object PlayerManagerYouTubePrefetchPort : YouTubePrefetchPort {
    override fun ioScope(): CoroutineScope = PlayerManager.ioScope

    override fun isYouTubeEnabled(): Boolean = YouTubeFeatureGate.isEnabled()

    override fun isApplicationInitialized(): Boolean = PlayerManager.isApplicationInitialized()

    override fun preferredQuality(): String = PlayerManager.trafficAwarePlaybackQuality.effectiveYouTubeQuality()

    override fun isYouTubeTrack(song: SongItem): Boolean = PlayerManager.isYouTubeMusicTrack(song)

    override fun cacheKey(videoId: String, preferredQuality: String): String =
        PlayerManager.computeYouTubeCacheKey(videoId, preferredQuality)

    override fun playableCacheKeys(videoId: String, preferredQuality: String): List<String> {
        val others = PlayerManager.trafficAwarePlaybackQuality.otherPlayableQualities(
            source = PlaybackAudioSource.YOUTUBE_MUSIC,
            selected = preferredQuality,
            lowerToo = false
        )
        return (listOf(preferredQuality) + others).map { cacheKey(videoId, it) }
    }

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
