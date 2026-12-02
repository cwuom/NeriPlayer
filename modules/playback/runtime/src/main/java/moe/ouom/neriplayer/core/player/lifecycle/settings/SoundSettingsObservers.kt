package moe.ouom.neriplayer.core.player.lifecycle.settings

import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.audio.loudness.PlaybackLoudnessMemory
import moe.ouom.neriplayer.core.player.host.settingsRepo

internal fun PlayerManager.observePlaybackFadeSettings() {
    ioScope.launch {
        settingsRepo.playbackFadeInFlow.collect { enabled ->
            playbackFade.update { it.copy(fadeInEnabled = enabled) }
        }
    }
    ioScope.launch {
        settingsRepo.playbackCrossfadeNextFlow.collect { enabled ->
            playbackFade.update { it.copy(crossfadeNextEnabled = enabled) }
        }
    }
    ioScope.launch {
        settingsRepo.playbackFadeInDurationMsFlow.collect { duration ->
            playbackFade.update { it.copy(fadeInDurationMs = duration.coerceAtLeast(0L)) }
        }
    }
    ioScope.launch {
        settingsRepo.playbackFadeOutDurationMsFlow.collect { duration ->
            playbackFade.update { it.copy(fadeOutDurationMs = duration.coerceAtLeast(0L)) }
        }
    }
    ioScope.launch {
        settingsRepo.playbackCrossfadeInDurationMsFlow.collect { duration ->
            playbackFade.update { it.copy(crossfadeInDurationMs = duration.coerceAtLeast(0L)) }
        }
    }
    ioScope.launch {
        settingsRepo.playbackCrossfadeOutDurationMsFlow.collect { duration ->
            playbackFade.update { it.copy(crossfadeOutDurationMs = duration.coerceAtLeast(0L)) }
        }
    }
}

internal fun PlayerManager.observePlaybackSoundSettings() {
    ioScope.launch {
        settingsRepo.playbackSpeedFlow.collect { speed ->
            applyPlaybackSoundConfigIfChanged(playbackSoundConfig.copy(speed = speed))
        }
    }
    ioScope.launch {
        settingsRepo.playbackPitchFlow.collect { pitch ->
            applyPlaybackSoundConfigIfChanged(playbackSoundConfig.copy(pitch = pitch))
        }
    }
    ioScope.launch {
        settingsRepo.playbackVolumeBalanceFlow.collect { balance ->
            applyPlaybackSoundConfigIfChanged(
                playbackSoundConfig.copy(volumeBalance = balance)
            )
        }
    }
    ioScope.launch {
        settingsRepo.playbackVolumeNormalizationEnabledFlow.collect { enabled ->
            applyPlaybackSoundConfigIfChanged(
                playbackSoundConfig.copy(volumeNormalizationEnabled = enabled)
            )
        }
    }
    PlaybackLoudnessMemory.observeTuning(
        ioScope,
        settingsRepo.playbackLoudnessMaxBoostDbFlow,
        settingsRepo.playbackLoudnessSourceOffsetsFlow
    )
    mainScope.launch {
        settingsRepo.audioEffectsSettingsFlow.collect(audioEffectsOwner::applyStored)
    }
}
