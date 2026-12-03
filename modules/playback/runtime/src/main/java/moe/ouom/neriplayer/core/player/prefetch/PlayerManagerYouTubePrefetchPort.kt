package moe.ouom.neriplayer.core.player.prefetch

import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.quality.effectiveYouTubeQuality
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.youtube.playback.YouTubePlayableAudio
import moe.ouom.neriplayer.platform.youtube.config.YouTubeFeatureGate

internal object PlayerManagerYouTubePrefetchPort : YouTubePrefetchPort {
    override fun ioScope(): CoroutineScope = PlayerManager.ioScope

    override fun isYouTubeEnabled(): Boolean = YouTubeFeatureGate.isEnabled()

    override fun isApplicationInitialized(): Boolean = PlayerManager.isApplicationInitialized()

    override fun preferredQuality(): String = PlayerManager.effectiveYouTubeQuality()

    override fun isYouTubeTrack(song: SongItem): Boolean = PlayerManager.isYouTubeMusicTrack(song)

    override fun cacheKey(videoId: String, preferredQuality: String): String =
        PlayerManager.computeYouTubeCacheKey(videoId, preferredQuality)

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
