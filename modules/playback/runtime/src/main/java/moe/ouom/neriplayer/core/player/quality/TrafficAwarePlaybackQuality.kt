package moe.ouom.neriplayer.core.player.quality

import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.playback.forSource
import moe.ouom.neriplayer.data.settings.playback.normalizeMobileDataBiliAudioQuality
import moe.ouom.neriplayer.data.settings.playback.normalizeMobileDataNeteaseAudioQuality
import moe.ouom.neriplayer.data.settings.playback.normalizeMobileDataYouTubeAudioQuality
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModGate
import moe.ouom.neriplayer.data.traffic.currentTrafficNetworkType
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.preferences.PlayerPreferencesOwner
import moe.ouom.neriplayer.core.player.runtime.quality.PlaybackQualityOwner
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.mods.ModQualityChoice

internal class TrafficAwarePlaybackQuality(
    private val engine: PlayerEngineHandles,
    private val playerPreferences: PlayerPreferencesOwner,
    private val qualityOwner: PlaybackQualityOwner,
    modGate: () -> ModGate? = { PlayerDependencies.repositories.modGate }
) {
    private val chosenByMods = ModQualityChoice(modGate)

    /** 开始放 [song] 之前调用。[asks] 为 false 时只清掉上一首留下的选择 */
    suspend fun chooseFor(song: SongItem, asks: Boolean) {
        if (!engine.isApplicationInitialized()) return
        chosenByMods.choose(song, asks, qualityOwner.preferredKeys.value, ::usualQuality) { engine.application.currentTrafficNetworkType() }
    }

    private fun usualQuality(source: PlaybackAudioSource): String =
        resolveTrafficAwareQuality(source, qualityOwner.preferredKeys.value.forSource(source).orEmpty())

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
        chosenByMods.keyFor(source, qualityOwner.preferredKeys.value)?.let { return it }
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
