package moe.ouom.neriplayer.core.player.lifecycle

import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.host.settingsRepo
import moe.ouom.neriplayer.core.player.lyrics.updateExternalBluetoothLyricLine
import moe.ouom.neriplayer.core.player.lyrics.syncExternalBluetoothLyrics
import moe.ouom.neriplayer.core.player.metadata.PlayerLyricsProvider

// 来源偏好变化时同时刷新页面和外部歌词，避免继续沿用旧来源缓存
internal fun PlayerManager.evictLyricCachesForSourcePreferenceChange() {
    PlayerLyricsProvider.clearLyricsCaches(neteaseLyricsCache, ytMusicLyricsCache)
    playerPreferences.advanceLyricsPreferenceRevision()
    syncExternalBluetoothLyrics(currentSongFlow.value)
}

/**
 * B 站 CC 字幕歌词的开关与轨道偏好。
 *
 * 两者都参与歌词来源决策，变化后清空歌词缓存并让当前歌曲重新取词。
 * 独立成文件是为了让 [PlayerManagerLifecycleExtensions] 保持在源码行数预算内。
 */
internal fun PlayerManager.observeBiliSubtitleLyricsSettings() {
    ioScope.launch {
        settingsRepo.biliCcSubtitleLyricsEnabledFlow.collect { enabled ->
            val previous = playerPreferences.updateLyricSource { it.copy(biliCcSubtitleLyricsEnabled = enabled) }
            val changed = previous.biliCcSubtitleLyricsEnabled != enabled
            if (changed) {
                evictLyricCachesForSourcePreferenceChange()
                syncLyriconSong(currentSongFlow.value)
            }
        }
    }
    ioScope.launch {
        settingsRepo.biliCcSubtitleLanguageFlow.collect { language ->
            val previous = playerPreferences.updateLyricSource { it.copy(biliCcSubtitleLanguage = language) }
            val changed = previous.biliCcSubtitleLanguage != language
            if (changed) {
                evictLyricCachesForSourcePreferenceChange()
                syncLyriconSong(currentSongFlow.value)
            }
        }
    }
    ioScope.launch {
        settingsRepo.biliCcSubtitleAiOnlyEnabledFlow.collect { enabled ->
            val previous = playerPreferences.updateLyricSource { it.copy(biliCcSubtitleAiOnlyEnabled = enabled) }
            val changed = previous.biliCcSubtitleAiOnlyEnabled != enabled
            if (changed) {
                evictLyricCachesForSourcePreferenceChange()
                syncLyriconSong(currentSongFlow.value)
            }
        }
    }
    ioScope.launch {
        settingsRepo.biliCcSubtitleLyricDefaultOffsetMsFlow.collect { offsetMs ->
            lyricDefaultOffsets.update { it.copy(biliCcSubtitleMs = offsetMs) }
            updateExternalBluetoothLyricLine(playbackPositionFlow.value)
            updateLyriconLyricOffset()
        }
    }
}
