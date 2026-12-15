package moe.ouom.neriplayer.core.player.lifecycle.settings

import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.player.playlist.PlayerFavoritesController
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.preferences.PlayerPreferencesOwner
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.core.player.state.LocalPlaylistsMirror

internal class PlaybackBehaviorSettingsObservers(
    private val session: PlayerRuntimeSession,
    private val engine: PlayerEngineHandles,
    private val playerPreferences: PlayerPreferencesOwner,
    private val queueStore: PlayerQueueStateStore,
    private val localPlaylists: LocalPlaylistsMirror,
    private val localRepo: () -> LocalPlaylistRepository,
    private val settingsRepo: () -> SettingsRepository,
    private val port: PlaybackBehaviorSettingsPort
) {
    fun observeBiliSkipSegmentPromptSetting() {
        session.ioScope.launch {
            settingsRepo()
                .settingFlow(AutoSettingsSchema.general.biliSkipSegmentPromptEnabled)
                .collect { enabled ->
                    playerPreferences.updateBehavior { it.copy(biliSkipSegmentPromptEnabled = enabled) }
                }
        }
    }

    fun observePlaybackProgressSettings() {
        session.ioScope.launch {
            settingsRepo().keepLastPlaybackProgressFlow.collect { enabled ->
                val previous = playerPreferences.updateBehavior { it.copy(keepLastPlaybackProgressEnabled = enabled) }
                val changed = previous.keepLastPlaybackProgressEnabled != enabled
                if (changed && engine.initialized && queueStore.snapshot().playlist.isNotEmpty()) {
                    port.persistState()
                }
            }
        }
        session.ioScope.launch {
            settingsRepo().rememberLongFormPlaybackProgressFlow.collect { enabled ->
                playerPreferences.updateBehavior { it.copy(rememberLongFormPlaybackProgressEnabled = enabled) }
            }
        }
        session.ioScope.launch {
            settingsRepo().keepPlaybackModeStateFlow.collect { enabled ->
                val previous = playerPreferences.updateBehavior { it.copy(keepPlaybackModeStateEnabled = enabled) }
                val changed = previous.keepPlaybackModeStateEnabled != enabled
                if (changed && engine.initialized && queueStore.snapshot().playlist.isNotEmpty()) {
                    port.persistState()
                }
            }
        }
    }

    fun observeLocalPlaylists() {
        session.ioScope.launch {
            val repository = localRepo()
            if (!repository.awaitInitialized()) return@launch
            repository.playlists.collect { repoLists ->
                localPlaylists.publishFromRepository(PlayerFavoritesController.deepCopyPlaylists(repoLists))
            }
        }
    }
}

internal interface PlaybackBehaviorSettingsPort {
    suspend fun persistState()
}
