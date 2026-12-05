package moe.ouom.neriplayer.core.player.lifecycle.settings

import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.player.audio.loudness.PlaybackLoudnessMemory
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.core.player.playback.PlaybackFadePreferencesOwner
import moe.ouom.neriplayer.core.player.audio.effects.AudioEffectsOwner

internal class SoundSettingsObservers(
    private val session: PlayerRuntimeSession,
    private val playbackFade: PlaybackFadePreferencesOwner,
    private val audioEffectsOwner: AudioEffectsOwner,
    private val settingsRepo: () -> SettingsRepository
) {
    fun observePlaybackFadeSettings() {
        session.ioScope.launch {
            settingsRepo().playbackFadeInFlow.collect { enabled ->
                playbackFade.update { it.copy(fadeInEnabled = enabled) }
            }
        }
        session.ioScope.launch {
            settingsRepo().playbackCrossfadeNextFlow.collect { enabled ->
                playbackFade.update { it.copy(crossfadeNextEnabled = enabled) }
            }
        }
        session.ioScope.launch {
            settingsRepo().playbackFadeInDurationMsFlow.collect { duration ->
                playbackFade.update { it.copy(fadeInDurationMs = duration.coerceAtLeast(0L)) }
            }
        }
        session.ioScope.launch {
            settingsRepo().playbackFadeOutDurationMsFlow.collect { duration ->
                playbackFade.update { it.copy(fadeOutDurationMs = duration.coerceAtLeast(0L)) }
            }
        }
        session.ioScope.launch {
            settingsRepo().playbackCrossfadeInDurationMsFlow.collect { duration ->
                playbackFade.update { it.copy(crossfadeInDurationMs = duration.coerceAtLeast(0L)) }
            }
        }
        session.ioScope.launch {
            settingsRepo().playbackCrossfadeOutDurationMsFlow.collect { duration ->
                playbackFade.update { it.copy(crossfadeOutDurationMs = duration.coerceAtLeast(0L)) }
            }
        }
    }

    fun observePlaybackSoundSettings() {
        session.ioScope.launch {
            settingsRepo().playbackSpeedFlow.collect { speed ->
                val config = session.playbackSoundOwner.config.copy(speed = speed)
                session.playbackSoundOwner.applyConfigIfChanged(config)
            }
        }
        session.ioScope.launch {
            settingsRepo().playbackPitchFlow.collect { pitch ->
                val config = session.playbackSoundOwner.config.copy(pitch = pitch)
                session.playbackSoundOwner.applyConfigIfChanged(config)
            }
        }
        session.ioScope.launch {
            settingsRepo().playbackVolumeBalanceFlow.collect { balance ->
                val config = session.playbackSoundOwner.config.copy(volumeBalance = balance)
                session.playbackSoundOwner.applyConfigIfChanged(config)
            }
        }
        session.ioScope.launch {
            settingsRepo().playbackVolumeNormalizationEnabledFlow.collect { enabled ->
                val config = session.playbackSoundOwner.config.copy(volumeNormalizationEnabled = enabled)
                session.playbackSoundOwner.applyConfigIfChanged(config)
            }
        }
        PlaybackLoudnessMemory.observeTuning(
            session.ioScope,
            settingsRepo().playbackLoudnessMaxBoostDbFlow,
            settingsRepo().playbackLoudnessSourceOffsetsFlow
        )
        session.mainScope.launch {
            settingsRepo().audioEffectsSettingsFlow.collect(audioEffectsOwner::applyStored)
        }
    }
}
