package moe.ouom.neriplayer.core.player.lifecycle.settings

import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.host.settingsRepo
import moe.ouom.neriplayer.core.player.lifecycle.evictLyricCachesForSourcePreferenceChange
import moe.ouom.neriplayer.core.player.lyrics.FloatingLyricsOverlayManager
import moe.ouom.neriplayer.core.player.lyrics.floating.FloatingLyricsContent
import moe.ouom.neriplayer.core.player.service.notification.FlymeStatusBarLyricSupport
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.lyrics.lyricon.LyriconManager

internal fun PlayerManager.observeLyriconSetting() {
    ioScope.launch {
        settingsRepo.lyriconEnabledFlow.collect { enabled ->
            playerPreferences.updateLyricOutput { it.copy(lyriconEnabled = enabled) }
            LyriconManager.setEnabled(enabled)
            if (enabled) {
                if (!LyriconManager.isInitialized()) {
                    LyriconManager.initialize(application)
                }
                externalLyricOutput.syncLyriconSong(currentSongFlow.value)
                LyriconManager.setPlaybackState(isPlayingFlow.value)
                if (isPlayingFlow.value) {
                    LyriconManager.setPosition(playbackPositionFlow.value)
                }
            } else {
                externalLyricOutput.cancelLyriconUpdate()
            }
        }
    }
}

internal fun PlayerManager.observeLyricSourcePreferenceSettings() {
    ioScope.launch {
        settingsRepo.amllLyricsEnabledFlow.collect { enabled ->
            val previous = playerPreferences.updateLyricSource { it.copy(amllLyricsEnabled = enabled) }
            val changed = previous.amllLyricsEnabled != enabled
            if (changed) {
                evictLyricCachesForSourcePreferenceChange()
            }
        }
    }
    ioScope.launch {
        settingsRepo.preferWordTimedLyricsFlow.collect { enabled ->
            val previous = playerPreferences.updateLyricSource { it.copy(preferWordTimedLyrics = enabled) }
            val changed = previous.preferWordTimedLyrics != enabled
            if (changed) {
                evictLyricCachesForSourcePreferenceChange()
            }
        }
    }
    ioScope.launch {
        settingsRepo.defaultLyricSourceFlow.collect { source ->
            val previous = playerPreferences.updateLyricSource { it.copy(defaultLyricSource = source) }
            val changed = previous.defaultLyricSource != source
            if (changed) {
                NPLogger.d(
                    "NERI-PlayerManager",
                    "默认歌词源设置更新: ${source.storageValue}"
                )
                evictLyricCachesForSourcePreferenceChange()
                externalLyricOutput.syncLyriconSong(currentSongFlow.value)
                externalLyricOutput.syncLyrics(currentSongFlow.value)
            }
        }
    }
}

internal fun PlayerManager.observeExternalLyricSurfaceSettings() {
    ioScope.launch {
        settingsRepo.statusBarLyricsEnabledFlow.collect { enabled ->
            // 设备不支持时状态栏歌词整体失效：用户可能从备份里恢复出 enabled=true，
            // 若不在这里收口，歌词链路仍会加载并空转。
            playerPreferences.updateLyricOutput {
                it.copy(statusBarLyricsEnable = enabled && FlymeStatusBarLyricSupport.isSupported)
            }
            externalLyricOutput.syncLyrics(currentSongFlow.value)
        }
    }
    ioScope.launch {
        settingsRepo.externalBluetoothLyricsEnabledFlow.collect { enabled ->
            playerPreferences.updateLyricOutput { it.copy(externalBluetoothLyricsEnabled = enabled) }
            externalLyricOutput.syncLyrics(currentSongFlow.value)
        }
    }
    ioScope.launch {
        settingsRepo.externalBluetoothTranslationEnabledFlow.collect { enabled ->
            playerPreferences.updateLyricOutput { it.copy(externalBluetoothTranslationEnabled = enabled) }
            externalLyricOutput.syncTranslatedLyrics(currentSongFlow.value)
        }
    }
    ioScope.launch {
        settingsRepo.dynamicIslandLyricsEnabledFlow.collect { enabled ->
            playerPreferences.updateLyricOutput { it.copy(dynamicIslandLyricsEnabled = enabled) }
            externalLyricOutput.syncLyrics(currentSongFlow.value)
        }
    }
}

internal fun PlayerManager.observeFloatingLyricsSettings() {
    FloatingLyricsOverlayManager.setPositionChangeListener { positionX, positionY, isLandscape ->
        ioScope.launch {
            settingsRepo.setFloatingLyricsPosition(positionX, positionY, isLandscape)
        }
    }
    ioScope.launch {
        settingsRepo.floatingLyricsPreferencesFlow.collect { preferences ->
            val normalized = preferences.normalized()
            val previous = playerPreferences.updateLyricOutput {
                it.copy(
                    floatingLyricsEnabled = normalized.enabled,
                    floatingLyricsShowTranslation = normalized.showTranslation
                )
            }
            val floatingLyricsEnabledChanged = previous.floatingLyricsEnabled != normalized.enabled
            val showTranslationChanged = previous.floatingLyricsShowTranslation != normalized.showTranslation
            FloatingLyricsOverlayManager.updatePreferences(normalized)
            when {
                floatingLyricsEnabledChanged -> externalLyricOutput.syncLyrics(currentSongFlow.value)
                showTranslationChanged -> externalLyricOutput.syncTranslatedLyrics(currentSongFlow.value)
            }
        }
    }
    mainScope.launch {
        isPlayingFlow.collect { isPlaying ->
            FloatingLyricsOverlayManager.updatePlaybackState(isPlaying)
        }
    }
    mainScope.launch {
        combine(
            externalLyricOutput.floatingLyricsContent,
            currentSongFlow
        ) { content, currentSong ->
            content.takeIf { currentSong != null && it.songKey == currentSong.stableKey() }
                ?: FloatingLyricsContent()
        }.collect { content ->
            FloatingLyricsOverlayManager.updateContent(
                content = content
            )
        }
    }
}

internal fun PlayerManager.observeLyricDefaultOffsetSettings() {
    ioScope.launch {
        settingsRepo.cloudMusicLyricDefaultOffsetMsFlow.collect { offsetMs ->
            lyricDefaultOffsets.update { it.copy(cloudMusicMs = offsetMs) }
            externalLyricOutput.updateLine(playbackPositionFlow.value)
            externalLyricOutput.updateLyriconLyricOffset()
        }
    }
    ioScope.launch {
        settingsRepo.qqMusicLyricDefaultOffsetMsFlow.collect { offsetMs ->
            lyricDefaultOffsets.update { it.copy(qqMusicMs = offsetMs) }
            externalLyricOutput.updateLine(playbackPositionFlow.value)
            externalLyricOutput.updateLyriconLyricOffset()
        }
    }
    ioScope.launch {
        settingsRepo.kugouLyricDefaultOffsetMsFlow.collect { offsetMs ->
            lyricDefaultOffsets.update { it.copy(kugouMs = offsetMs) }
            externalLyricOutput.updateLine(playbackPositionFlow.value)
            externalLyricOutput.updateLyriconLyricOffset()
        }
    }
    ioScope.launch {
        settingsRepo.lrclibLyricDefaultOffsetMsFlow.collect { offsetMs ->
            lyricDefaultOffsets.update { it.copy(lrclibMs = offsetMs) }
            externalLyricOutput.updateLine(playbackPositionFlow.value)
            externalLyricOutput.updateLyriconLyricOffset()
        }
    }
    ioScope.launch {
        settingsRepo.amllTtmlLyricDefaultOffsetMsFlow.collect { offsetMs ->
            lyricDefaultOffsets.update { it.copy(amllTtmlMs = offsetMs) }
            externalLyricOutput.updateLine(playbackPositionFlow.value)
            externalLyricOutput.updateLyriconLyricOffset()
        }
    }
}
