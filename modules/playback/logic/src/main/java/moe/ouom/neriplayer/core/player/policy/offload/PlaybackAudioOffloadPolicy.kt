package moe.ouom.neriplayer.core.player.policy.offload

import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource

enum class PcmAudioRequirement {
    NETEASE_STREAM,
    BILIBILI_STREAM,
    USB_EXCLUSIVE,
    PLAYBACK_SPEED,
    PLAYBACK_PITCH,
    AUDIO_EFFECTS,
    BALANCE,
    VOLUME_NORMALIZATION,
    HIGH_RESOLUTION,
    AUDIO_REACTIVE,
    LISTEN_TOGETHER_RATE,
    OFFLOAD_STALL_FALLBACK,
    COMPATIBLE_PLAYBACK,
    KARAOKE,
    AUDIO_CHAIN,
    LIVE_SOUND,
    SPATIAL_AUDIO,
}

fun pcmAudioRequirements(
    usbExclusivePlaybackEnabled: Boolean,
    playbackSpeed: Float,
    playbackPitch: Float,
    audioEffectsActive: Boolean,
    volumeBalance: Float,
    volumeNormalizationEnabled: Boolean,
    highResolutionOutputEnabled: Boolean,
    audioReactiveActive: Boolean,
    audioSource: PlaybackAudioSource?,
    listenTogetherPlaybackRate: Float,
    offloadStallFallbackActive: Boolean,
    karaokeActive: Boolean = false,
    audioChainActive: Boolean = false,
    liveSoundActive: Boolean = false,
    compatiblePlaybackEnabled: Boolean = false,
    spatialAudioEnabled: Boolean = false,
): Set<PcmAudioRequirement> = buildSet {
    addSourceRequirements(audioSource, usbExclusivePlaybackEnabled)
    addPlaybackParameterRequirements(playbackSpeed, playbackPitch)
    addSoundEffectRequirements(audioEffectsActive, volumeBalance, volumeNormalizationEnabled)
    addOutputRequirements(highResolutionOutputEnabled, audioReactiveActive, listenTogetherPlaybackRate)
    // 部分设备的 offload sink 会吞下压缩流却不出声, 本次会话内保持 PCM 管线
    if (offloadStallFallbackActive) add(PcmAudioRequirement.OFFLOAD_STALL_FALLBACK)
    if (compatiblePlaybackEnabled) add(PcmAudioRequirement.COMPATIBLE_PLAYBACK)
    if (karaokeActive) add(PcmAudioRequirement.KARAOKE)
    if (audioChainActive) add(PcmAudioRequirement.AUDIO_CHAIN)
    if (liveSoundActive) add(PcmAudioRequirement.LIVE_SOUND)
    if (spatialAudioEnabled) add(PcmAudioRequirement.SPATIAL_AUDIO)
}

fun shouldUpdateAudioOffloadForReactiveChange(
    audioReactiveEnabled: Boolean,
    playbackActive: Boolean,
    currentAudioReactiveEnabled: Boolean = audioReactiveEnabled,
): Boolean {
    return audioReactiveEnabled == currentAudioReactiveEnabled &&
        (currentAudioReactiveEnabled || !playbackActive)
}
