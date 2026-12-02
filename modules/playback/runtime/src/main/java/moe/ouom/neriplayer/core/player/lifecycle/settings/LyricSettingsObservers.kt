package moe.ouom.neriplayer.core.player.lifecycle.settings

import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.host.settingsRepo
import moe.ouom.neriplayer.core.player.lifecycle.evictLyricCachesForSourcePreferenceChange
import moe.ouom.neriplayer.core.player.lyrics.FloatingLyricsOverlayManager
import moe.ouom.neriplayer.core.player.lyrics.floating.FloatingLyricsContent
import moe.ouom.neriplayer.core.player.lyrics.syncExternalBluetoothLyrics
import moe.ouom.neriplayer.core.player.lyrics.syncExternalTranslatedLyrics
import moe.ouom.neriplayer.core.player.lyrics.updateExternalBluetoothLyricLine
import moe.ouom.neriplayer.core.player.service.notification.FlymeStatusBarLyricSupport
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.lyrics.lyricon.LyriconManager

internal fun PlayerManager.observeLyriconSetting() {
    ioScope.launch {
        settingsRepo.lyriconEnabledFlow.collect { enabled ->
            lyriconEnabled = enabled
            LyriconManager.setEnabled(enabled)
            if (enabled) {
                if (!LyriconManager.isInitialized()) {
                    LyriconManager.initialize(application)
                }
                syncLyriconSong(_currentSongFlow.value)
                LyriconManager.setPlaybackState(isPlayingFlow.value)
                if (isPlayingFlow.value) {
                    LyriconManager.setPosition(playbackPositionFlow.value)
                }
            } else {
                cancelLyriconUpdate()
            }
        }
    }
}

internal fun PlayerManager.observeLyricSourcePreferenceSettings() {
    ioScope.launch {
        settingsRepo.amllLyricsEnabledFlow.collect { enabled ->
            val changed = amllLyricsEnabled != enabled
            amllLyricsEnabled = enabled
            if (changed) {
                evictLyricCachesForSourcePreferenceChange()
            }
        }
    }
    ioScope.launch {
        settingsRepo.preferWordTimedLyricsFlow.collect { enabled ->
            val changed = preferWordTimedLyrics != enabled
            preferWordTimedLyrics = enabled
            if (changed) {
                evictLyricCachesForSourcePreferenceChange()
            }
        }
    }
    ioScope.launch {
        settingsRepo.defaultLyricSourceFlow.collect { source ->
            val changed = defaultLyricSource != source
            defaultLyricSource = source
            if (changed) {
                NPLogger.d(
                    "NERI-PlayerManager",
                    "默认歌词源设置更新: ${source.storageValue}"
                )
                evictLyricCachesForSourcePreferenceChange()
                syncLyriconSong(_currentSongFlow.value)
                syncExternalBluetoothLyrics(_currentSongFlow.value)
            }
        }
    }
}

internal fun PlayerManager.observeExternalLyricSurfaceSettings() {
    ioScope.launch {
        settingsRepo.statusBarLyricsEnabledFlow.collect { enabled ->
            // 设备不支持时状态栏歌词整体失效：用户可能从备份里恢复出 enabled=true，
            // 若不在这里收口，歌词链路仍会加载并空转。
            statusBarLyricsEnable = enabled && FlymeStatusBarLyricSupport.isSupported
            syncExternalBluetoothLyrics(_currentSongFlow.value)
        }
    }
    ioScope.launch {
        settingsRepo.externalBluetoothLyricsEnabledFlow.collect { enabled ->
            externalBluetoothLyricsEnabled = enabled
            syncExternalBluetoothLyrics(_currentSongFlow.value)
        }
    }
    ioScope.launch {
        settingsRepo.externalBluetoothTranslationEnabledFlow.collect { enabled ->
            externalBluetoothTranslationEnabled = enabled
            syncExternalTranslatedLyrics(_currentSongFlow.value)
        }
    }
    ioScope.launch {
        settingsRepo.dynamicIslandLyricsEnabledFlow.collect { enabled ->
            dynamicIslandLyricsEnabled = enabled
            syncExternalBluetoothLyrics(_currentSongFlow.value)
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
            val floatingLyricsEnabledChanged = floatingLyricsEnabled != normalized.enabled
            val showTranslationChanged = floatingLyricsShowTranslation != normalized.showTranslation
            floatingLyricsEnabled = normalized.enabled
            floatingLyricsShowTranslation = normalized.showTranslation
            FloatingLyricsOverlayManager.updatePreferences(normalized)
            when {
                floatingLyricsEnabledChanged -> syncExternalBluetoothLyrics(_currentSongFlow.value)
                showTranslationChanged -> syncExternalTranslatedLyrics(_currentSongFlow.value)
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
            floatingLyricsContentSource.content,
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
            updateExternalBluetoothLyricLine(playbackPositionFlow.value)
            updateLyriconLyricOffset()
        }
    }
    ioScope.launch {
        settingsRepo.qqMusicLyricDefaultOffsetMsFlow.collect { offsetMs ->
            lyricDefaultOffsets.update { it.copy(qqMusicMs = offsetMs) }
            updateExternalBluetoothLyricLine(playbackPositionFlow.value)
            updateLyriconLyricOffset()
        }
    }
    ioScope.launch {
        settingsRepo.kugouLyricDefaultOffsetMsFlow.collect { offsetMs ->
            lyricDefaultOffsets.update { it.copy(kugouMs = offsetMs) }
            updateExternalBluetoothLyricLine(playbackPositionFlow.value)
            updateLyriconLyricOffset()
        }
    }
    ioScope.launch {
        settingsRepo.lrclibLyricDefaultOffsetMsFlow.collect { offsetMs ->
            lyricDefaultOffsets.update { it.copy(lrclibMs = offsetMs) }
            updateExternalBluetoothLyricLine(playbackPositionFlow.value)
            updateLyriconLyricOffset()
        }
    }
    ioScope.launch {
        settingsRepo.amllTtmlLyricDefaultOffsetMsFlow.collect { offsetMs ->
            lyricDefaultOffsets.update { it.copy(amllTtmlMs = offsetMs) }
            updateExternalBluetoothLyricLine(playbackPositionFlow.value)
            updateLyriconLyricOffset()
        }
    }
}
