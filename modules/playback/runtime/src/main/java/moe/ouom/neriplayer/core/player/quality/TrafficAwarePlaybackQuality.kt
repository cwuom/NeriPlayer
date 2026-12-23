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
import moe.ouom.neriplayer.core.player.url.listenTogetherQualityRank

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

    /**
     * 除了正在用的 [selected]，缓存里还能直接拿来放的音质。
     * 流量和默认音质分开设置时，同一首歌可能只缓存了另一档：放它不花流量，不低于 [selected] 就用；
     * 断网时低一些也比放不出来好，这时传 [lowerToo]
     */
    fun otherPlayableQualities(source: PlaybackAudioSource, selected: String, lowerToo: Boolean): List<String> {
        val chosen = when (source) {
            // 模组的歌按网易云的音质设置取
            PlaybackAudioSource.NETEASE, PlaybackAudioSource.MOD -> chosenQualities(
                qualityOwner.neteasePreferredQuality,
                normalizeMobileDataNeteaseAudioQuality(playerPreferences.quality.mobileDataNeteaseAudioQuality)
            )
            PlaybackAudioSource.YOUTUBE_MUSIC -> chosenQualities(
                qualityOwner.youtubePreferredQuality,
                normalizeMobileDataYouTubeAudioQuality(playerPreferences.quality.mobileDataYouTubeAudioQuality)
            )
            PlaybackAudioSource.BILIBILI -> chosenQualities(
                qualityOwner.biliPreferredQuality,
                normalizeMobileDataBiliAudioQuality(playerPreferences.quality.mobileDataBiliAudioQuality)
            )
            PlaybackAudioSource.LOCAL, PlaybackAudioSource.SUBSONIC -> return emptyList()
        }
        val scale = if (source == PlaybackAudioSource.MOD) PlaybackAudioSource.NETEASE else source
        val selectedRank = listenTogetherQualityRank(scale, selected) ?: return emptyList()
        return chosen.filter { quality ->
            val rank = listenTogetherQualityRank(scale, quality) ?: return@filter false
            rank != selectedRank && (lowerToo || rank > selectedRank)
        }
    }

    private fun chosenQualities(defaultQuality: String, mobileQuality: String): List<String> =
        if (playerPreferences.quality.mobileDataFollowDefaultAudioQuality) {
            listOf(defaultQuality)
        } else {
            listOf(defaultQuality, mobileQuality).distinct()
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
