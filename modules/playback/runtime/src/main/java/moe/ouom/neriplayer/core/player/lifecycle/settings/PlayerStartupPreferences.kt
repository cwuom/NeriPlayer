@file:androidx.annotation.OptIn(
    markerClass = [androidx.media3.common.util.UnstableApi::class, androidx.media3.common.util.ExperimentalApi::class]
)

package moe.ouom.neriplayer.core.player.lifecycle.settings

import android.app.Application
import moe.ouom.neriplayer.common.appicon.AppIconStore
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.audio.effects.AudioEffectsOwner
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.lyrics.LyricSourceDefaultOffsetsOwner
import moe.ouom.neriplayer.core.player.playback.PlaybackFadePreferencesOwner
import moe.ouom.neriplayer.core.player.preferences.PlayerPreferencesOwner
import moe.ouom.neriplayer.core.player.usb.path.UsbExclusiveAudioPathTracker
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackPreferenceSnapshot
import moe.ouom.neriplayer.data.settings.lyrics.LyricSourcePreferencePolicy
import moe.ouom.neriplayer.data.settings.playback.readPlaybackPreferenceSnapshotSync
import moe.ouom.neriplayer.data.settings.playback.toAudioEffectsSettings
import moe.ouom.neriplayer.data.settings.playback.toPlaybackSoundConfig
import moe.ouom.neriplayer.data.settings.usb.toUsbExclusivePreferences
import moe.ouom.neriplayer.lyrics.lyricon.LyriconManager

internal class PlayerStartupPreferences(
    private val runtimeSession: PlayerRuntimeSession,
    private val playerPreferences: PlayerPreferencesOwner,
    private val playbackFade: PlaybackFadePreferencesOwner,
    private val lyricDefaultOffsets: LyricSourceDefaultOffsetsOwner,
    private val audioEffectsOwner: AudioEffectsOwner
) {
    fun applyInitialPlaybackPreferences(
        app: Application,
        startupPlaybackPreferences: PlaybackPreferenceSnapshot?
    ) {
        val initialPlaybackPreferences =
            startupPlaybackPreferences ?: readPlaybackPreferenceSnapshotSync(app)
        runtimeSession.playbackQualityOwner.setPreferredQuality(PlaybackAudioSource.NETEASE, initialPlaybackPreferences.audioQuality)
        runtimeSession.playbackQualityOwner.setPreferredQuality(
            PlaybackAudioSource.YOUTUBE_MUSIC,
            initialPlaybackPreferences.youtubeAudioQuality
        )
        runtimeSession.playbackQualityOwner.setPreferredQuality(PlaybackAudioSource.BILIBILI, initialPlaybackPreferences.biliAudioQuality)
        playerPreferences.updateQuality {
            it.copy(
                mobileDataFollowDefaultAudioQuality = initialPlaybackPreferences.mobileDataFollowDefaultAudioQuality,
                mobileDataNeteaseAudioQuality = initialPlaybackPreferences.mobileDataNeteaseAudioQuality,
                mobileDataYouTubeAudioQuality = initialPlaybackPreferences.mobileDataYouTubeAudioQuality,
                mobileDataBiliAudioQuality = initialPlaybackPreferences.mobileDataBiliAudioQuality
            )
        }
        playerPreferences.updateBehavior {
            it.copy(
                keepLastPlaybackProgressEnabled = initialPlaybackPreferences.keepLastPlaybackProgress,
                rememberLongFormPlaybackProgressEnabled = initialPlaybackPreferences.rememberLongFormPlaybackProgress,
                keepPlaybackModeStateEnabled = initialPlaybackPreferences.keepPlaybackModeState
            )
        }
        playerPreferences.updateQuality {
            it.copy(
                neteaseAutoSourceSwitchEnabled = initialPlaybackPreferences.neteaseAutoSourceSwitch,
                neteaseLocalSourceFallbackEnabled = initialPlaybackPreferences.neteaseLocalSourceFallback
            )
        }
        playbackFade.update {
            it.copy(
                fadeInEnabled = initialPlaybackPreferences.playbackFadeIn,
                crossfadeNextEnabled = initialPlaybackPreferences.playbackCrossfadeNext,
                fadeInDurationMs = initialPlaybackPreferences.playbackFadeInDurationMs,
                fadeOutDurationMs = initialPlaybackPreferences.playbackFadeOutDurationMs,
                crossfadeInDurationMs = initialPlaybackPreferences.playbackCrossfadeInDurationMs,
                crossfadeOutDurationMs = initialPlaybackPreferences.playbackCrossfadeOutDurationMs
            )
        }
        playerPreferences.updateOutput {
            it.copy(
                stopOnBluetoothDisconnectEnabled = initialPlaybackPreferences.stopOnBluetoothDisconnect,
                usbExclusivePlaybackEnabled = initialPlaybackPreferences.usbExclusivePlayback,
                usbExclusivePreferences = initialPlaybackPreferences.toUsbExclusivePreferences()
            )
        }
        UsbExclusiveAudioPathTracker.updateRequested(playerPreferences.output.usbExclusivePlaybackEnabled)
        playerPreferences.updateOutput {
            it.copy(allowMixedPlaybackEnabled = initialPlaybackPreferences.allowMixedPlayback)
        }
        lyricDefaultOffsets.update {
            it.copy(
                cloudMusicMs = initialPlaybackPreferences.cloudMusicLyricDefaultOffsetMs,
                qqMusicMs = initialPlaybackPreferences.qqMusicLyricDefaultOffsetMs,
                kugouMs = initialPlaybackPreferences.kugouLyricDefaultOffsetMs,
                lrclibMs = initialPlaybackPreferences.lrclibLyricDefaultOffsetMs,
                amllTtmlMs = initialPlaybackPreferences.amllTtmlLyricDefaultOffsetMs
            )
        }
        playerPreferences.updateLyricOutput {
            it.copy(
                externalBluetoothLyricsEnabled = false,
                externalBluetoothTranslationEnabled = false,
                dynamicIslandLyricsEnabled = false
            )
        }
        playerPreferences.updateLyricSource {
            it.copy(
                amllLyricsEnabled = initialPlaybackPreferences.amllLyricsEnabled,
                preferWordTimedLyrics = initialPlaybackPreferences.preferWordTimedLyrics,
                defaultLyricSource = LyricSourcePreferencePolicy.fromStorage(
                    initialPlaybackPreferences.defaultLyricSource
                )
            )
        }
        playerPreferences.updateLyricOutput { it.copy(lyriconEnabled = initialPlaybackPreferences.lyriconEnabled) }
        LyriconManager.setEnabled(playerPreferences.lyricOutput.lyriconEnabled)
        initializeLyriconIfEnabled(app)
        runtimeSession.playbackSoundOwner.restoreInitialPreferences(
            initialPlaybackPreferences.toPlaybackSoundConfig(),
            initialPlaybackPreferences.playbackHighResolutionOutputEnabled
        )
        audioEffectsOwner.restore(initialPlaybackPreferences.toAudioEffectsSettings())
        val fade = playbackFade.current
        val quality = playerPreferences.quality
        val behavior = playerPreferences.behavior
        val output = playerPreferences.output
        NPLogger.d(
            "NERI-PlayerManager",
            "initialize(): prefs quality=${runtimeSession.playbackQualityOwner.neteasePreferredQuality}, youtubeQuality=${runtimeSession.playbackQualityOwner.youtubePreferredQuality}, biliQuality=${runtimeSession.playbackQualityOwner.biliPreferredQuality}, mobileDataFollowDefault=${quality.mobileDataFollowDefaultAudioQuality}, mobileDataQuality=${quality.mobileDataNeteaseAudioQuality}/${quality.mobileDataYouTubeAudioQuality}/${quality.mobileDataBiliAudioQuality}, keepProgress=${behavior.keepLastPlaybackProgressEnabled}, rememberLongFormProgress=${behavior.rememberLongFormPlaybackProgressEnabled}, keepMode=${behavior.keepPlaybackModeStateEnabled}, neteaseAutoSourceSwitch=${quality.neteaseAutoSourceSwitchEnabled}, neteaseLocalSourceFallback=${quality.neteaseLocalSourceFallbackEnabled}, fadeIn=${fade.fadeInEnabled}/${fade.fadeInDurationMs}ms, crossfade=${fade.crossfadeNextEnabled}/${fade.crossfadeInDurationMs}ms, highResolutionOutput=${runtimeSession.playbackSoundOwner.highResolutionEnabled}, stopOnBluetoothDisconnect=${output.stopOnBluetoothDisconnectEnabled}, usbExclusivePlayback=${output.usbExclusivePlaybackEnabled}, allowMixedPlayback=${output.allowMixedPlaybackEnabled}"
        )
    }

    private fun initializeLyriconIfEnabled(app: Application) {
        if (playerPreferences.lyricOutput.lyriconEnabled) initializeLyriconWhenNeeded(app)
    }
}

private fun initializeLyriconWhenNeeded(app: Application) {
    if (!LyriconManager.isInitialized()) LyriconManager.initialize(app, AppIconStore.notificationIconRes(app))
}
