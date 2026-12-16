package moe.ouom.neriplayer.core.player.lifecycle.settings

import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.settings.storage.CacheSizePolicy
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.preferences.PlayerPreferencesOwner
import moe.ouom.neriplayer.data.settings.SettingsRepository

internal class CacheAndQualitySettingsObservers(
    private val session: PlayerRuntimeSession,
    private val engine: PlayerEngineHandles,
    private val playerPreferences: PlayerPreferencesOwner,
    private val settingsRepo: () -> SettingsRepository
) {
    fun observeCacheSizeSetting() {
        session.ioScope.launch {
            settingsRepo().maxCacheSizeBytesFlow.collect { bytes ->
                NPLogger.d("NERI-PlayerCache", "apply audio cache limit: bytes=$bytes")
                engine.updateCacheSizeLimit(CacheSizePolicy.normalizeCacheSizeBytes(bytes))
            }
        }
    }

    fun observePreferredAudioQualitySettings() {
        session.ioScope.launch {
            settingsRepo().audioQualityFlow.collect { q ->
                val previousQuality = session.playbackQualityOwner.neteasePreferredQuality
                session.playbackQualityOwner.setPreferredQuality(PlaybackAudioSource.NETEASE, q)
                if (previousQuality != q) {
                    session.playbackQualityOwner.scheduleRefresh(
                        source = PlaybackAudioSource.NETEASE,
                        reason = "netease_quality_changed"
                    )
                }
            }
        }
        session.ioScope.launch {
            settingsRepo().youtubeAudioQualityFlow.collect { q ->
                val previousQuality = session.playbackQualityOwner.youtubePreferredQuality
                session.playbackQualityOwner.setPreferredQuality(PlaybackAudioSource.YOUTUBE_MUSIC, q)
                if (previousQuality != q) {
                    session.playbackQualityOwner.scheduleRefresh(
                        source = PlaybackAudioSource.YOUTUBE_MUSIC,
                        reason = "youtube_quality_changed"
                    )
                }
            }
        }
        session.ioScope.launch {
            settingsRepo().biliAudioQualityFlow.collect { q ->
                val previousQuality = session.playbackQualityOwner.biliPreferredQuality
                session.playbackQualityOwner.setPreferredQuality(PlaybackAudioSource.BILIBILI, q)
                if (previousQuality != q) {
                    session.playbackQualityOwner.scheduleRefresh(
                        source = PlaybackAudioSource.BILIBILI,
                        reason = "bili_quality_changed"
                    )
                }
            }
        }
    }

    fun observeMobileDataAudioQualitySettings() {
        session.ioScope.launch {
            settingsRepo().mobileDataFollowDefaultAudioQualityFlow.collect { enabled ->
                val previous = playerPreferences.updateQuality {
                    it.copy(mobileDataFollowDefaultAudioQuality = enabled)
                }
                if (previous.mobileDataFollowDefaultAudioQuality != enabled) {
                    session.playbackQualityOwner.scheduleRefresh(
                        source = PlaybackAudioSource.NETEASE,
                        reason = "mobile_data_follow_default_quality_changed"
                    )
                    session.playbackQualityOwner.scheduleRefresh(
                        source = PlaybackAudioSource.YOUTUBE_MUSIC,
                        reason = "mobile_data_follow_default_quality_changed"
                    )
                    session.playbackQualityOwner.scheduleRefresh(
                        source = PlaybackAudioSource.BILIBILI,
                        reason = "mobile_data_follow_default_quality_changed"
                    )
                }
            }
        }
        session.ioScope.launch {
            settingsRepo().mobileDataNeteaseAudioQualityFlow.collect { q ->
                val previous = playerPreferences.updateQuality { it.copy(mobileDataNeteaseAudioQuality = q) }
                if (previous.mobileDataNeteaseAudioQuality != q) {
                    session.playbackQualityOwner.scheduleRefresh(
                        source = PlaybackAudioSource.NETEASE,
                        reason = "mobile_data_netease_quality_changed"
                    )
                }
            }
        }
        session.ioScope.launch {
            settingsRepo().mobileDataYouTubeAudioQualityFlow.collect { q ->
                val previous = playerPreferences.updateQuality { it.copy(mobileDataYouTubeAudioQuality = q) }
                if (previous.mobileDataYouTubeAudioQuality != q) {
                    session.playbackQualityOwner.scheduleRefresh(
                        source = PlaybackAudioSource.YOUTUBE_MUSIC,
                        reason = "mobile_data_youtube_quality_changed"
                    )
                }
            }
        }
        session.ioScope.launch {
            settingsRepo().mobileDataBiliAudioQualityFlow.collect { q ->
                val previous = playerPreferences.updateQuality { it.copy(mobileDataBiliAudioQuality = q) }
                if (previous.mobileDataBiliAudioQuality != q) {
                    session.playbackQualityOwner.scheduleRefresh(
                        source = PlaybackAudioSource.BILIBILI,
                        reason = "mobile_data_bili_quality_changed"
                    )
                }
            }
        }
    }

    fun observeNeteaseSourceFallbackSettings() {
        session.ioScope.launch {
            settingsRepo().neteaseAutoSourceSwitchFlow.collect { enabled ->
                val previous = playerPreferences.updateQuality { it.copy(neteaseAutoSourceSwitchEnabled = enabled) }
                if (!previous.neteaseAutoSourceSwitchEnabled && enabled) {
                    session.playbackQualityOwner.scheduleRefresh(
                        source = PlaybackAudioSource.NETEASE,
                        reason = "netease_auto_source_switch_enabled"
                    )
                }
            }
        }
        session.ioScope.launch {
            settingsRepo().neteaseLocalSourceFallbackFlow.collect { enabled ->
                val previous = playerPreferences.updateQuality { it.copy(neteaseLocalSourceFallbackEnabled = enabled) }
                if (!previous.neteaseLocalSourceFallbackEnabled && enabled) {
                    session.playbackQualityOwner.scheduleRefresh(
                        source = PlaybackAudioSource.NETEASE,
                        reason = "netease_local_source_fallback_enabled"
                    )
                }
            }
        }
    }
}
