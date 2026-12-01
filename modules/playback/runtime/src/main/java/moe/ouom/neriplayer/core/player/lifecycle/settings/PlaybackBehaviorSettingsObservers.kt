package moe.ouom.neriplayer.core.player.lifecycle.settings

import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.host.settingsRepo
import moe.ouom.neriplayer.core.player.playlist.PlayerFavoritesController
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema

internal fun PlayerManager.observeBiliSkipSegmentPromptSetting() {
    ioScope.launch {
        settingsRepo
            .settingFlow(AutoSettingsSchema.general.biliSkipSegmentPromptEnabled)
            .collect { enabled ->
                biliSkipSegmentPromptEnabled = enabled
            }
    }
}

internal fun PlayerManager.observePlaybackProgressSettings() {
    ioScope.launch {
        settingsRepo.keepLastPlaybackProgressFlow.collect { enabled ->
            val changed = keepLastPlaybackProgressEnabled != enabled
            keepLastPlaybackProgressEnabled = enabled
            if (changed && initialized && currentPlaylist.isNotEmpty()) {
                persistState()
            }
        }
    }
    ioScope.launch {
        settingsRepo.rememberLongFormPlaybackProgressFlow.collect { enabled ->
            rememberLongFormPlaybackProgressEnabled = enabled
        }
    }
    ioScope.launch {
        settingsRepo.keepPlaybackModeStateFlow.collect { enabled ->
            val changed = keepPlaybackModeStateEnabled != enabled
            keepPlaybackModeStateEnabled = enabled
            if (changed && initialized && currentPlaylist.isNotEmpty()) {
                persistState()
            }
        }
    }
}

internal fun PlayerManager.observeLocalPlaylists() {
    ioScope.launch {
        val repository = localRepo
        if (!repository.awaitInitialized()) return@launch
        repository.playlists.collect { repoLists ->
            _playlistsFlow.value = PlayerFavoritesController.deepCopyPlaylists(repoLists)
            _localPlaylistsReadyFlow.value = true
        }
    }
}
