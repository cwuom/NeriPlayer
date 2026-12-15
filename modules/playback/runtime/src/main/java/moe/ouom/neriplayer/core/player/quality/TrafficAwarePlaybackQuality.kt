package moe.ouom.neriplayer.core.player.quality

import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.settings.playback.normalizeMobileDataBiliAudioQuality
import moe.ouom.neriplayer.data.settings.playback.normalizeMobileDataNeteaseAudioQuality
import moe.ouom.neriplayer.data.settings.playback.normalizeMobileDataYouTubeAudioQuality
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import moe.ouom.neriplayer.data.traffic.currentTrafficNetworkType
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.preferences.PlayerPreferencesOwner
import moe.ouom.neriplayer.core.player.runtime.quality.PlaybackQualityOwner

internal class TrafficAwarePlaybackQuality(
    private val engine: PlayerEngineHandles,
    private val playerPreferences: PlayerPreferencesOwner,
    private val qualityOwner: PlaybackQualityOwner
) {
    fun effectiveNeteaseQuality(): String {
        return resolveTrafficAwareQuality(
            source = PlaybackAudioSource.NETEASE,
            defaultQuality = qualityOwner.neteasePreferredQuality
        )
    }

    fun effectiveYouTubeQuality(): String {
        return resolveTrafficAwareQuality(
            source = PlaybackAudioSource.YOUTUBE_MUSIC,
            defaultQuality = qualityOwner.youtubePreferredQuality
        )
    }

    fun effectiveBiliQuality(): String {
        return resolveTrafficAwareQuality(
            source = PlaybackAudioSource.BILIBILI,
            defaultQuality = qualityOwner.biliPreferredQuality
        )
    }

    private fun resolveTrafficAwareQuality(
        source: PlaybackAudioSource,
        defaultQuality: String
    ): String {
        if (!engine.isApplicationInitialized()) {
            return defaultQuality
        }
        val networkType = engine.application.currentTrafficNetworkType()
        if (networkType == TrafficNetworkType.WIFI) {
            return defaultQuality
        }
        if (playerPreferences.quality.mobileDataFollowDefaultAudioQuality) {
            return defaultQuality
        }

        return when (source) {
            PlaybackAudioSource.NETEASE ->
                normalizeMobileDataNeteaseAudioQuality(playerPreferences.quality.mobileDataNeteaseAudioQuality)
            PlaybackAudioSource.YOUTUBE_MUSIC ->
                normalizeMobileDataYouTubeAudioQuality(playerPreferences.quality.mobileDataYouTubeAudioQuality)
            PlaybackAudioSource.BILIBILI ->
                normalizeMobileDataBiliAudioQuality(playerPreferences.quality.mobileDataBiliAudioQuality)
            else -> defaultQuality
        }
    }
}
