package moe.ouom.neriplayer.core.player.lifecycle.settings

import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.host.settingsRepo
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.settings.storage.CacheSizePolicy

internal fun PlayerManager.observeCacheSizeSetting() {
    ioScope.launch {
        settingsRepo.maxCacheSizeBytesFlow.collect { bytes ->
            currentCacheSize = CacheSizePolicy.normalizeCacheSizeBytes(bytes)
            playbackMediaCacheOwner?.updateMaxCacheSize(currentCacheSize)
        }
    }
}

internal fun PlayerManager.observePreferredAudioQualitySettings() {
    ioScope.launch {
        settingsRepo.audioQualityFlow.collect { q ->
            val previousQuality = preferredQuality
            preferredQuality = q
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
            val previousQuality = youtubePreferredQuality
            youtubePreferredQuality = q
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
            val previousQuality = biliPreferredQuality
            biliPreferredQuality = q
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
            val previousValue = mobileDataFollowDefaultAudioQuality
            mobileDataFollowDefaultAudioQuality = enabled
            if (previousValue != enabled) {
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
            val previousQuality = mobileDataNeteaseAudioQuality
            mobileDataNeteaseAudioQuality = q
            if (previousQuality != q) {
                scheduleQualityRefresh(
                    source = PlaybackAudioSource.NETEASE,
                    reason = "mobile_data_netease_quality_changed"
                )
            }
        }
    }
    ioScope.launch {
        settingsRepo.mobileDataYouTubeAudioQualityFlow.collect { q ->
            val previousQuality = mobileDataYouTubeAudioQuality
            mobileDataYouTubeAudioQuality = q
            if (previousQuality != q) {
                scheduleQualityRefresh(
                    source = PlaybackAudioSource.YOUTUBE_MUSIC,
                    reason = "mobile_data_youtube_quality_changed"
                )
            }
        }
    }
    ioScope.launch {
        settingsRepo.mobileDataBiliAudioQualityFlow.collect { q ->
            val previousQuality = mobileDataBiliAudioQuality
            mobileDataBiliAudioQuality = q
            if (previousQuality != q) {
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
            val previousEnabled = neteaseAutoSourceSwitchEnabled
            neteaseAutoSourceSwitchEnabled = enabled
            if (!previousEnabled && enabled) {
                scheduleQualityRefresh(
                    source = PlaybackAudioSource.NETEASE,
                    reason = "netease_auto_source_switch_enabled"
                )
            }
        }
    }
    ioScope.launch {
        settingsRepo.neteaseLocalSourceFallbackFlow.collect { enabled ->
            val previousEnabled = neteaseLocalSourceFallbackEnabled
            neteaseLocalSourceFallbackEnabled = enabled
            if (!previousEnabled && enabled) {
                scheduleQualityRefresh(
                    source = PlaybackAudioSource.NETEASE,
                    reason = "netease_local_source_fallback_enabled"
                )
            }
        }
    }
}
