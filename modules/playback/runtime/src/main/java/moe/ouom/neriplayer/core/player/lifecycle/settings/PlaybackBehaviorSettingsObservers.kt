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
                playerPreferences.updateBehavior { it.copy(biliSkipSegmentPromptEnabled = enabled) }
            }
    }
}

internal fun PlayerManager.observePlaybackProgressSettings() {
    ioScope.launch {
        settingsRepo.keepLastPlaybackProgressFlow.collect { enabled ->
            val previous = playerPreferences.updateBehavior { it.copy(keepLastPlaybackProgressEnabled = enabled) }
            val changed = previous.keepLastPlaybackProgressEnabled != enabled
            if (changed && initialized && currentPlaylist.isNotEmpty()) {
                persistState()
            }
        }
    }
    ioScope.launch {
        settingsRepo.rememberLongFormPlaybackProgressFlow.collect { enabled ->
            playerPreferences.updateBehavior { it.copy(rememberLongFormPlaybackProgressEnabled = enabled) }
        }
    }
    ioScope.launch {
        settingsRepo.keepPlaybackModeStateFlow.collect { enabled ->
            val previous = playerPreferences.updateBehavior { it.copy(keepPlaybackModeStateEnabled = enabled) }
            val changed = previous.keepPlaybackModeStateEnabled != enabled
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
            localPlaylists.publishFromRepository(PlayerFavoritesController.deepCopyPlaylists(repoLists))
        }
    }
}
