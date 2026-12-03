package moe.ouom.neriplayer.core.player.lifecycle.settings

import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.host.settingsRepo
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.settings.storage.CacheSizePolicy

internal fun PlayerManager.observeCacheSizeSetting() {
    ioScope.launch {
        settingsRepo.maxCacheSizeBytesFlow.collect { bytes ->
            engine.updateCacheSizeLimit(CacheSizePolicy.normalizeCacheSizeBytes(bytes))
        }
    }
}

internal fun PlayerManager.observePreferredAudioQualitySettings() {
    ioScope.launch {
        settingsRepo.audioQualityFlow.collect { q ->
            val previousQuality = playbackQualityOwner.neteasePreferredQuality
            playbackQualityOwner.setPreferredQuality(PlaybackAudioSource.NETEASE, q)
            if (previousQuality != q) {
                scheduleQualityRefresh(
                    source = PlaybackAudioSource.NETEASE,
                    reason = "netease_quality_changed"
                )
            }
        }
    }
    ioScope.launch {
        settingsRepo.youtubeAudioQualityFlow.collect { q ->
            val previousQuality = playbackQualityOwner.youtubePreferredQuality
            playbackQualityOwner.setPreferredQuality(PlaybackAudioSource.YOUTUBE_MUSIC, q)
            if (previousQuality != q) {
                scheduleQualityRefresh(
                    source = PlaybackAudioSource.YOUTUBE_MUSIC,
                    reason = "youtube_quality_changed"
                )
            }
        }
    }
    ioScope.launch {
        settingsRepo.biliAudioQualityFlow.collect { q ->
            val previousQuality = playbackQualityOwner.biliPreferredQuality
            playbackQualityOwner.setPreferredQuality(PlaybackAudioSource.BILIBILI, q)
            if (previousQuality != q) {
                scheduleQualityRefresh(
                    source = PlaybackAudioSource.BILIBILI,
                    reason = "bili_quality_changed"
                )
            }
        }
    }
}

internal fun PlayerManager.observeMobileDataAudioQualitySettings() {
    ioScope.launch {
        settingsRepo.mobileDataFollowDefaultAudioQualityFlow.collect { enabled ->
            val previous = playerPreferences.updateQuality {
                it.copy(mobileDataFollowDefaultAudioQuality = enabled)
            }
            if (previous.mobileDataFollowDefaultAudioQuality != enabled) {
                scheduleQualityRefresh(
                    source = PlaybackAudioSource.NETEASE,
                    reason = "mobile_data_follow_default_quality_changed"
                )
                scheduleQualityRefresh(
                    source = PlaybackAudioSource.YOUTUBE_MUSIC,
                    reason = "mobile_data_follow_default_quality_changed"
                )
                scheduleQualityRefresh(
                    source = PlaybackAudioSource.BILIBILI,
                    reason = "mobile_data_follow_default_quality_changed"
                )
            }
        }
    }
    ioScope.launch {
        settingsRepo.mobileDataNeteaseAudioQualityFlow.collect { q ->
            val previous = playerPreferences.updateQuality { it.copy(mobileDataNeteaseAudioQuality = q) }
            if (previous.mobileDataNeteaseAudioQuality != q) {
                scheduleQualityRefresh(
                    source = PlaybackAudioSource.NETEASE,
                    reason = "mobile_data_netease_quality_changed"
                )
            }
        }
    }
    ioScope.launch {
        settingsRepo.mobileDataYouTubeAudioQualityFlow.collect { q ->
            val previous = playerPreferences.updateQuality { it.copy(mobileDataYouTubeAudioQuality = q) }
            if (previous.mobileDataYouTubeAudioQuality != q) {
                scheduleQualityRefresh(
                    source = PlaybackAudioSource.YOUTUBE_MUSIC,
                    reason = "mobile_data_youtube_quality_changed"
                )
            }
        }
    }
    ioScope.launch {
        settingsRepo.mobileDataBiliAudioQualityFlow.collect { q ->
            val previous = playerPreferences.updateQuality { it.copy(mobileDataBiliAudioQuality = q) }
            if (previous.mobileDataBiliAudioQuality != q) {
                scheduleQualityRefresh(
                    source = PlaybackAudioSource.BILIBILI,
                    reason = "mobile_data_bili_quality_changed"
                )
            }
        }
    }
}

internal fun PlayerManager.observeNeteaseSourceFallbackSettings() {
    ioScope.launch {
        settingsRepo.neteaseAutoSourceSwitchFlow.collect { enabled ->
            val previous = playerPreferences.updateQuality { it.copy(neteaseAutoSourceSwitchEnabled = enabled) }
            if (!previous.neteaseAutoSourceSwitchEnabled && enabled) {
                scheduleQualityRefresh(
                    source = PlaybackAudioSource.NETEASE,
                    reason = "netease_auto_source_switch_enabled"
                )
            }
        }
    }
    ioScope.launch {
        settingsRepo.neteaseLocalSourceFallbackFlow.collect { enabled ->
            val previous = playerPreferences.updateQuality { it.copy(neteaseLocalSourceFallbackEnabled = enabled) }
            if (!previous.neteaseLocalSourceFallbackEnabled && enabled) {
                scheduleQualityRefresh(
                    source = PlaybackAudioSource.NETEASE,
                    reason = "netease_local_source_fallback_enabled"
                )
            }
        }
    }
}
