@file:androidx.annotation.OptIn(
    markerClass = [androidx.media3.common.util.UnstableApi::class, androidx.media3.common.util.ExperimentalApi::class]
)

package moe.ouom.neriplayer.core.player.lifecycle.settings

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.insight.TrackInsightObserver
import moe.ouom.neriplayer.core.player.lifecycle.quality.OtherQualityCacheCleanup
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.lyrics.output.ExternalLyricOutputOwner
import moe.ouom.neriplayer.core.player.persistence.metadata.SongLyricPersistence
import moe.ouom.neriplayer.core.player.persistence.playbackLyricIdentityKeys
import moe.ouom.neriplayer.core.player.report.PlatformPlayHistoryObserver
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.sync.store.github.SecureTokenStorage

internal class PlayerSettingsObservers(
    private val engine: PlayerEngineHandles,
    private val runtimeSession: PlayerRuntimeSession,
    private val externalLyricOutput: ExternalLyricOutputOwner,
    private val lyricSettingsObservers: LyricSettingsObservers,
    private val platformPlayHistoryObserver: PlatformPlayHistoryObserver,
    private val trackInsight: TrackInsightObserver,
    private val cacheAndQualitySettingsObservers: CacheAndQualitySettingsObservers,
    private val playbackBehaviorSettingsObservers: PlaybackBehaviorSettingsObservers,
    private val soundSettingsObservers: SoundSettingsObservers,
    private val outputSettings: OutputSettingsObservers,
    private val lyricPersistence: SongLyricPersistence,
    private val otherQualityCleanup: OtherQualityCacheCleanup,
    private val queueFlow: StateFlow<List<SongItem>>,
    private val playlistStarts: StateFlow<Long>
) {
    fun observePlaybackSettings() {
        externalLyricOutput.attachLiveSurfaces()
        lyricSettingsObservers.observeBiliSubtitleLyricsSettings()
        platformPlayHistoryObserver.observePlatformPlayHistorySync()
        trackInsight.start(runtimeSession.ioScope)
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
        otherQualityCleanup.start(runtimeSession.ioScope)
    }

    fun observeCommittedLyricOverrides() {
        runtimeSession.ioScope.launch {
            try {
                val storage = SecureTokenStorage(engine.application)
                committedLyricOverrideTriggers(storage.lyricOverridesVersion, queueFlow, playlistStarts).collect {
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

/**
 * 用户编辑过的歌词保存在覆盖存储里，但从搜索、在线歌单或推荐新开的队列只带平台数据；
 * 覆盖版本变化或队列加入新歌时都要重新投影。只比较身份集合，投影歌词本身和重排不会再次触发。
 * 重播同一张歌单时身份集合不变，但歌曲对象已换成不带歌词的平台数据，所以新队列启动单独触发
 */
internal fun committedLyricOverrideTriggers(
    overridesVersion: Flow<Long>,
    queue: Flow<List<SongItem>>,
    playlistStarts: Flow<Long>
): Flow<Unit> = combine(
    overridesVersion,
    queue.map { songs -> playbackLyricIdentityKeys(current = null, active = songs, shuffle = null) }.distinctUntilChanged(),
    playlistStarts
) { _, _, _ -> }
