@file:androidx.annotation.OptIn(
    markerClass = [androidx.media3.common.util.UnstableApi::class, androidx.media3.common.util.ExperimentalApi::class]
)

package moe.ouom.neriplayer.core.player.audio.output

import androidx.media3.common.TrackSelectionParameters
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.audio.chain.AudioChain
import moe.ouom.neriplayer.core.player.audio.effects.AudioEffectsOwner
import moe.ouom.neriplayer.core.player.audio.live.LiveSound
import moe.ouom.neriplayer.core.player.audio.reactive.AudioReactive
import moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager
import moe.ouom.neriplayer.core.player.karaoke.Karaoke
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.policy.offload.pcmAudioRequirements
import moe.ouom.neriplayer.core.player.policy.offload.shouldUpdateAudioOffloadForReactiveChange
import moe.ouom.neriplayer.core.player.preferences.PlayerPreferencesOwner
import moe.ouom.neriplayer.core.player.url.refresh.CurrentPlaybackMediaOwner

internal class PlaybackAudioOffload(
    private val engine: PlayerEngineHandles,
    private val runtimeSession: PlayerRuntimeSession,
    private val playerPreferences: PlayerPreferencesOwner,
    private val audioEffectsOwner: AudioEffectsOwner,
    private val currentMedia: CurrentPlaybackMediaOwner
) {
    fun observeAudioOffloadPreferences() {
        AudioReactive.setEnabledChangeListener { onListeningChanged("audio_reactive", it, AudioReactive::enabled) }
        LiveSound.tap.setDemandListener { onListeningChanged("live_sound", it, LiveSound::wanted) }
        updateAudioOffloadPreferences("player_initialize")
        engine.player.addAudioOffloadListener(object : ExoPlayer.AudioOffloadListener {
            override fun onOffloadedPlayback(isOffloadedPlayback: Boolean) {
                NPLogger.i(
                    "NERI-PlayerManager",
                    "audio offload playback changed: active=$isOffloadedPlayback"
                )
            }

            override fun onSleepingForOffloadChanged(isSleepingForOffload: Boolean) {
                NPLogger.d(
                    "NERI-PlayerManager",
                    "audio offload scheduling sleep changed: sleeping=$isSleepingForOffload"
                )
            }
        })
    }

    /** 开始听时立刻让声音经过应用；不听了要等停下来再改回去，免得正在放的断一下 */
    private fun onListeningChanged(name: String, enabled: Boolean, current: () -> Boolean) {
        runtimeSession.mainScope.launch {
            val currentlyEnabled = current()
            val playbackActive = runtimeSession.playbackTransportOwner.isTransportActiveWithoutInitialization() ||
                DlnaCastManager.isCastingActive()
            if (
                shouldUpdateAudioOffloadForReactiveChange(
                    audioReactiveEnabled = enabled,
                    playbackActive = playbackActive,
                    currentAudioReactiveEnabled = currentlyEnabled
                )
            ) {
                updateAudioOffloadPreferences("${name}_$enabled")
            } else {
                NPLogger.d(
                    "NERI-PlayerManager",
                    "skip audio offload preference update: $name=$enabled current=$currentlyEnabled playbackActive=$playbackActive"
                )
            }
        }
    }

    /** 本来就没用芯片解码的歌，卸载设置不会变，要另外让 Media3 重新选解码器，正在放的歌才会马上换过去 */
    fun applyCompatiblePlayback() {
        if (!engine.isPlayerInitialized()) return
        engine.player.reselectDecoder { updateAudioOffloadPreferences("compatible_playback") }
    }

    fun applyDecoderChoice() = engine.player.reselectDecoder()

    fun updateAudioOffloadPreferences(reason: String) {
        if (!engine.isPlayerInitialized()) return
        val pcmRequirements = pcmAudioRequirements(
            usbExclusivePlaybackEnabled = playerPreferences.output.usbExclusivePlaybackEnabled,
            playbackSpeed = runtimeSession.playbackSoundOwner.config.speed,
            playbackPitch = runtimeSession.playbackSoundOwner.config.pitch,
            audioEffectsActive = audioEffectsOwner.isDspActive,
            volumeBalance = runtimeSession.playbackSoundOwner.config.volumeBalance,
            volumeNormalizationEnabled = runtimeSession.playbackSoundOwner.config.volumeNormalizationEnabled,
            highResolutionOutputEnabled = runtimeSession.playbackSoundOwner.highResolutionEnabled,
            audioReactiveActive = AudioReactive.enabled,
            audioSource = currentMedia.audioInfo.value?.source,
            listenTogetherPlaybackRate = runtimeSession.playbackSoundOwner.listenTogetherSyncRate,
            offloadStallFallbackActive = engine.audioOffloadStallFallbackActive,
            karaokeActive = Karaoke.needsPcm,
            audioChainActive = AudioChain.needsPcm,
            liveSoundActive = LiveSound.wanted,
            compatiblePlaybackEnabled = playerPreferences.output.compatiblePlaybackEnabled,
            spatialAudioEnabled = playerPreferences.output.spatialAudioEnabled,
        )
        val requiresPcmProcessing = pcmRequirements.isNotEmpty()
        if (!engine.recordPcmAudioProcessingRequirement(requiresPcmProcessing)) return

        val offloadMode = if (requiresPcmProcessing) {
            TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED
        } else {
            TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED
        }
        val audioOffload = TrackSelectionParameters.AudioOffloadPreferences.Builder()
            .setAudioOffloadMode(offloadMode)
            .build()
        engine.player.trackSelectionParameters = engine.player.trackSelectionParameters
            .buildUpon()
            .setAudioOffloadPreferences(audioOffload)
            .build()
        NPLogger.i(
            "NERI-PlayerManager",
            "audio offload preference updated: enabled=${!requiresPcmProcessing} " +
                "reason=$reason pcmRequirements=${pcmRequirements.joinToString()}"
        )
    }
}
