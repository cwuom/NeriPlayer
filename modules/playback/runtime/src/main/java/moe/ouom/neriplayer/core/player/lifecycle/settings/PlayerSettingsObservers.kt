@file:androidx.annotation.OptIn(
    markerClass = [androidx.media3.common.util.UnstableApi::class, androidx.media3.common.util.ExperimentalApi::class]
)

package moe.ouom.neriplayer.core.player.lifecycle.settings

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.lyrics.output.ExternalLyricOutputOwner
import moe.ouom.neriplayer.core.player.persistence.metadata.SongLyricPersistence
import moe.ouom.neriplayer.core.player.report.PlatformPlayHistoryObserver
import moe.ouom.neriplayer.data.sync.store.github.SecureTokenStorage

internal class PlayerSettingsObservers(
    private val engine: PlayerEngineHandles,
    private val runtimeSession: PlayerRuntimeSession,
    private val externalLyricOutput: ExternalLyricOutputOwner,
    private val lyricSettingsObservers: LyricSettingsObservers,
    private val platformPlayHistoryObserver: PlatformPlayHistoryObserver,
    private val cacheAndQualitySettingsObservers: CacheAndQualitySettingsObservers,
    private val playbackBehaviorSettingsObservers: PlaybackBehaviorSettingsObservers,
    private val soundSettingsObservers: SoundSettingsObservers,
    private val outputSettings: OutputSettingsObservers,
    private val lyricPersistence: SongLyricPersistence
) {
    fun observePlaybackSettings() {
        externalLyricOutput.attachLiveSurfaces()
        lyricSettingsObservers.observeBiliSubtitleLyricsSettings()
        platformPlayHistoryObserver.observePlatformPlayHistorySync()
        cacheAndQualitySettingsObservers.observeCacheSizeSetting()
        cacheAndQualitySettingsObservers.observePreferredAudioQualitySettings()
        cacheAndQualitySettingsObservers.observeMobileDataAudioQualitySettings()
        lyricSettingsObservers.observeLyriconSetting()
        lyricSettingsObservers.observeLyricSourcePreferenceSettings()
        lyricSettingsObservers.observeExternalLyricSurfaceSettings()
        playbackBehaviorSettingsObservers.observeBiliSkipSegmentPromptSetting()
        lyricSettingsObservers.observeFloatingLyricsSettings()
        lyricSettingsObservers.observeLyricDefaultOffsetSettings()
        soundSettingsObservers.observePlaybackFadeSettings()
        soundSettingsObservers.observePlaybackSoundSettings()
        outputSettings.observeUsbKeepAliveSetting()
        playbackBehaviorSettingsObservers.observePlaybackProgressSettings()
        cacheAndQualitySettingsObservers.observeNeteaseSourceFallbackSettings()
        outputSettings.observeAudioOutputSettings()
        playbackBehaviorSettingsObservers.observeLocalPlaylists()
    }

    fun observeCommittedLyricOverrides() {
        runtimeSession.ioScope.launch {
            try {
                val storage = SecureTokenStorage(engine.application)
                storage.lyricOverridesVersion.collect {
                    try {
                        lyricPersistence.applyCommittedLyricOverrides(storage)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        NPLogger.e("NERI-PlayerManager", "Failed to refresh committed lyric overrides", error)
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                NPLogger.e("NERI-PlayerManager", "Failed to observe committed lyric overrides", error)
            }
        }
    }
}
