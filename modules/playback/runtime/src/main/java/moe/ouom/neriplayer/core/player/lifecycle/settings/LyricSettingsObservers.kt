package moe.ouom.neriplayer.core.player.lifecycle.settings

import androidx.media3.common.Player
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.withIndex
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.appicon.AppIconStore
import moe.ouom.neriplayer.common.coroutines.runCatchingNonCancellation
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.common.logging.logFallback
import moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.lyrics.FloatingLyricsOverlayManager
import moe.ouom.neriplayer.core.player.lyrics.floating.FloatingLyricsContent
import moe.ouom.neriplayer.core.player.service.notification.FlymeStatusBarLyricSupport
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.media.displayCoverUrl
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.DEFAULT_PLAYBACK_SPEED
import moe.ouom.neriplayer.data.model.playback.PlaybackSoundState
import moe.ouom.neriplayer.data.model.settings.lyrics.FloatingLyricsSideIsland
import moe.ouom.neriplayer.lyrics.lyricon.LyriconManager
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.preferences.PlayerPreferencesOwner
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.core.player.lyrics.output.ExternalLyricOutputOwner
import moe.ouom.neriplayer.core.player.metadata.PlayerLyricsCaches
import moe.ouom.neriplayer.core.player.lyrics.LyricSourceDefaultOffsetsOwner
import moe.ouom.neriplayer.data.settings.SettingsRepository

internal class LyricSettingsObservers(
    private val session: PlayerRuntimeSession,
    private val engine: PlayerEngineHandles,
    private val playerPreferences: PlayerPreferencesOwner,
    private val nowPlaying: NowPlayingStateOwner,
    private val status: PlaybackStatusOwner,
    private val externalLyricOutput: ExternalLyricOutputOwner,
    private val lyricsCaches: PlayerLyricsCaches,
    private val lyricDefaultOffsets: LyricSourceDefaultOffsetsOwner,
    private val settingsRepo: () -> SettingsRepository
) {
    fun observeLyriconSetting() {
        session.ioScope.launch {
            settingsRepo().lyriconEnabledFlow.collect { enabled ->
                playerPreferences.updateLyricOutput { it.copy(lyriconEnabled = enabled) }
                LyriconManager.setEnabled(enabled)
                if (enabled) {
                    if (!LyriconManager.isInitialized()) {
                        LyriconManager.initialize(engine.application, AppIconStore.notificationIconRes(engine.application))
                    }
                    externalLyricOutput.syncLyriconSong(nowPlaying.currentSong.value)
                    LyriconManager.setPlaybackState(status.isPlaying.value)
                    if (status.isPlaying.value) {
                        LyriconManager.setPosition(status.positionMs.value)
                    }
                } else {
                    externalLyricOutput.cancelLyriconUpdate()
                }
            }
        }
    }

    fun observeLyricSourcePreferenceSettings() {
        session.ioScope.launch {
            settingsRepo().amllLyricsEnabledFlow.collect { enabled ->
                val previous = playerPreferences.updateLyricSource { it.copy(amllLyricsEnabled = enabled) }
                val changed = previous.amllLyricsEnabled != enabled
                if (changed) {
                    evictLyricCachesForSourcePreferenceChange()
                }
            }
        }
        session.ioScope.launch {
            settingsRepo().preferWordTimedLyricsFlow.collect { enabled ->
                val previous = playerPreferences.updateLyricSource { it.copy(preferWordTimedLyrics = enabled) }
                val changed = previous.preferWordTimedLyrics != enabled
                if (changed) {
                    evictLyricCachesForSourcePreferenceChange()
                }
            }
        }
        session.ioScope.launch {
            settingsRepo().defaultLyricSourceFlow.collect { source ->
                val previous = playerPreferences.updateLyricSource { it.copy(defaultLyricSource = source) }
                val changed = previous.defaultLyricSource != source
                if (changed) {
                    NPLogger.d(
                        "NERI-PlayerManager",
                        "默认歌词源设置更新: ${source.storageValue}"
                    )
                    evictLyricCachesForSourcePreferenceChange()
                    externalLyricOutput.syncLyriconSong(nowPlaying.currentSong.value)
                    externalLyricOutput.syncLyrics(nowPlaying.currentSong.value)
                }
            }
        }
    }

    fun observeExternalLyricSurfaceSettings() {
        session.ioScope.launch {
            settingsRepo().statusBarLyricsEnabledFlow.collect { enabled ->
                // 设备不支持时状态栏歌词整体失效：用户可能从备份里恢复出 enabled=true，
                // 若不在这里收口，歌词链路仍会加载并空转。
                playerPreferences.updateLyricOutput {
                    it.copy(statusBarLyricsEnable = enabled && FlymeStatusBarLyricSupport.isSupported)
                }
                externalLyricOutput.syncLyrics(nowPlaying.currentSong.value)
            }
        }
        session.ioScope.launch {
            settingsRepo().externalBluetoothLyricsEnabledFlow.collect { enabled ->
                playerPreferences.updateLyricOutput { it.copy(externalBluetoothLyricsEnabled = enabled) }
                externalLyricOutput.syncLyrics(nowPlaying.currentSong.value)
            }
        }
        session.ioScope.launch {
            settingsRepo().externalBluetoothTranslationEnabledFlow.collect { enabled ->
                playerPreferences.updateLyricOutput { it.copy(externalBluetoothTranslationEnabled = enabled) }
                externalLyricOutput.syncTranslatedLyrics(nowPlaying.currentSong.value)
            }
        }
        session.ioScope.launch {
            settingsRepo().dynamicIslandLyricsEnabledFlow.collect { enabled ->
                playerPreferences.updateLyricOutput { it.copy(dynamicIslandLyricsEnabled = enabled) }
                externalLyricOutput.syncLyrics(nowPlaying.currentSong.value)
            }
        }
    }

    fun observeFloatingLyricsSettings() {
        FloatingLyricsOverlayManager.setPositionChangeListener { positionX, positionY, isLandscape ->
            session.ioScope.launch {
                settingsRepo().setFloatingLyricsPosition(positionX, positionY, isLandscape)
            }
        }
        val placements = Channel<FloatingLyricsSideIsland>(Channel.CONFLATED)
        FloatingLyricsOverlayManager.setSideIslandChangeListener { placements.trySend(it) }
        session.ioScope.launch {
            persistSideIslandPlacements(placements) { settingsRepo().setFloatingLyricsSideIslandPlacement(it) }
        }
        observeSideIslandColor()
        session.ioScope.launch {
            settingsRepo().floatingLyricsPreferencesFlow.collect { preferences ->
                val normalized = preferences.normalized()
                val previous = playerPreferences.updateLyricOutput {
                    it.copy(
                        floatingLyricsEnabled = normalized.enabled,
                        floatingLyricsShowTranslation = normalized.showTranslation
                    )
                }
                val floatingLyricsEnabledChanged = previous.floatingLyricsEnabled != normalized.enabled
                val showTranslationChanged = previous.floatingLyricsShowTranslation != normalized.showTranslation
                FloatingLyricsOverlayManager.updatePreferences(normalized)
                when {
                    floatingLyricsEnabledChanged -> externalLyricOutput.syncLyrics(nowPlaying.currentSong.value)
                    showTranslationChanged -> externalLyricOutput.syncTranslatedLyrics(nowPlaying.currentSong.value)
                }
            }
        }
        session.mainScope.launch {
            combine(
                status.isPlaying,
                nowPlaying.playWhenReady,
                nowPlaying.playerPlaybackState,
                ::Triple
            ).collect { (isPlaying, playWhenReady, playbackState) ->
                FloatingLyricsOverlayManager.updatePlaybackState(
                    isPlaying = isPlaying,
                    paused = isFloatingLyricsPaused(isPlaying, playWhenReady, playbackState)
                )
            }
        }
        session.mainScope.launch {
            observeLyricClock(
                status.positionMs, status.isPlaying, session.playbackSoundOwner.state,
                DlnaCastManager::isCastingActive, FloatingLyricsOverlayManager::updateLyricClock
            )
        }
        session.mainScope.launch {
            combine(
                externalLyricOutput.floatingLyricsContent,
                nowPlaying.currentSong
            ) { content, currentSong ->
                content.takeIf { currentSong != null && it.songKey == currentSong.stableKey() }
                    ?: FloatingLyricsContent(songKey = currentSong?.stableKey())
            }.collect { content ->
                FloatingLyricsOverlayManager.updateContent(
                    content = content
                )
            }
        }
    }

    private fun observeSideIslandColor() {
        session.ioScope.launch {
            combine(settingsRepo().floatingLyricsPreferencesFlow, nowPlaying.currentSong) { preferences, song ->
                song.takeIf { preferences.enabled && preferences.sideIsland.enabled }
            }.distinctUntilChanged().collectLatest { song ->
                song ?: return@collectLatest
                FloatingLyricsOverlayManager.setSideIslandCoverColor(coverColor(song))
            }
        }
    }

    private suspend fun coverColor(song: SongItem): Int? {
        val source = song.displayCoverUrl(engine.application)?.trim()?.takeIf(String::isNotEmpty) ?: return null
        return runCatching { PlayerDependencies.presentation.loadCoverAccentColor(engine.application, source) }
            .onFailure { if (it is CancellationException) throw it }
            .logFallback("SideLyricsIsland") { "load cover color failed" }
            .getOrNull()
    }

    fun observeLyricDefaultOffsetSettings() {
        session.ioScope.launch {
            settingsRepo().cloudMusicLyricDefaultOffsetMsFlow.collect { offsetMs ->
                lyricDefaultOffsets.update { it.copy(cloudMusicMs = offsetMs) }
                externalLyricOutput.updateLine(status.positionMs.value)
                externalLyricOutput.updateLyriconLyricOffset()
            }
        }
        session.ioScope.launch {
            settingsRepo().qqMusicLyricDefaultOffsetMsFlow.collect { offsetMs ->
                lyricDefaultOffsets.update { it.copy(qqMusicMs = offsetMs) }
                externalLyricOutput.updateLine(status.positionMs.value)
                externalLyricOutput.updateLyriconLyricOffset()
            }
        }
        session.ioScope.launch {
            settingsRepo().kugouLyricDefaultOffsetMsFlow.collect { offsetMs ->
                lyricDefaultOffsets.update { it.copy(kugouMs = offsetMs) }
                externalLyricOutput.updateLine(status.positionMs.value)
                externalLyricOutput.updateLyriconLyricOffset()
            }
        }
        session.ioScope.launch {
            settingsRepo().lrclibLyricDefaultOffsetMsFlow.collect { offsetMs ->
                lyricDefaultOffsets.update { it.copy(lrclibMs = offsetMs) }
                externalLyricOutput.updateLine(status.positionMs.value)
                externalLyricOutput.updateLyriconLyricOffset()
            }
        }
        session.ioScope.launch {
            settingsRepo().amllTtmlLyricDefaultOffsetMsFlow.collect { offsetMs ->
                lyricDefaultOffsets.update { it.copy(amllTtmlMs = offsetMs) }
                externalLyricOutput.updateLine(status.positionMs.value)
                externalLyricOutput.updateLyriconLyricOffset()
            }
        }
    }

    // 来源偏好变化时同时刷新页面和外部歌词，避免继续沿用旧来源缓存
    private fun evictLyricCachesForSourcePreferenceChange() {
        lyricsCaches.clear()
        playerPreferences.advanceLyricsPreferenceRevision()
        externalLyricOutput.syncLyrics(nowPlaying.currentSong.value)
    }

    /**
     * B 站 CC 字幕歌词的开关与轨道偏好。
     * 两者都参与歌词来源决策，变化后清空歌词缓存并让当前歌曲重新取词。
     */
    fun observeBiliSubtitleLyricsSettings() {
        session.ioScope.launch {
            settingsRepo().biliCcSubtitleLyricsEnabledFlow.collect { enabled ->
                val previous = playerPreferences.updateLyricSource { it.copy(biliCcSubtitleLyricsEnabled = enabled) }
                val changed = previous.biliCcSubtitleLyricsEnabled != enabled
                if (changed) {
                    evictLyricCachesForSourcePreferenceChange()
                    externalLyricOutput.syncLyriconSong(nowPlaying.currentSong.value)
                }
            }
        }
        session.ioScope.launch {
            settingsRepo().biliCcSubtitleLanguageFlow.collect { language ->
                val previous = playerPreferences.updateLyricSource { it.copy(biliCcSubtitleLanguage = language) }
                val changed = previous.biliCcSubtitleLanguage != language
                if (changed) {
                    evictLyricCachesForSourcePreferenceChange()
                    externalLyricOutput.syncLyriconSong(nowPlaying.currentSong.value)
                }
            }
        }
        session.ioScope.launch {
            settingsRepo().biliCcSubtitleAiOnlyEnabledFlow.collect { enabled ->
                val previous = playerPreferences.updateLyricSource { it.copy(biliCcSubtitleAiOnlyEnabled = enabled) }
                val changed = previous.biliCcSubtitleAiOnlyEnabled != enabled
                if (changed) {
                    evictLyricCachesForSourcePreferenceChange()
                    externalLyricOutput.syncLyriconSong(nowPlaying.currentSong.value)
                }
            }
        }
        session.ioScope.launch {
            settingsRepo().biliCcSubtitleLyricDefaultOffsetMsFlow.collect { offsetMs ->
                lyricDefaultOffsets.update { it.copy(biliCcSubtitleMs = offsetMs) }
                externalLyricOutput.updateLine(status.positionMs.value)
                externalLyricOutput.updateLyriconLyricOffset()
            }
        }
    }
}

internal fun isFloatingLyricsPaused(isPlaying: Boolean, playWhenReady: Boolean, playbackState: Int): Boolean =
    !isPlaying && !(playWhenReady && playbackState == Player.STATE_BUFFERING)

/** 改倍速时，已经送进音频缓冲的约一秒声音仍按原来的速度放完，提前换速会让字和声音错开 */
internal const val BUFFERED_AUDIO_MS = 1_000L

@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun observeLyricClock(
    position: Flow<Long>,
    playing: Flow<Boolean>,
    sound: Flow<PlaybackSoundState>,
    casting: () -> Boolean,
    update: (positionMs: Long, isPlaying: Boolean, speed: Float) -> Unit
) {
    val audibleSpeed = sound.map { it.speed }.distinctUntilChanged().withIndex().mapLatest { (index, speed) ->
        if (index > 0) delay(BUFFERED_AUDIO_MS)
        speed
    }
    // 投屏时由接收端按正常速度播放，本机设置的倍速不生效
    combine(position, playing, audibleSpeed, ::Triple).collect { (positionMs, isPlaying, speed) ->
        update(positionMs, isPlaying, if (casting()) DEFAULT_PLAYBACK_SPEED else speed)
    }
}

internal suspend fun persistSideIslandPlacements(
    placements: ReceiveChannel<FloatingLyricsSideIsland>,
    save: suspend (FloatingLyricsSideIsland) -> Unit
) {
    for (placement in placements) {
        runCatchingNonCancellation { save(placement) }
            .logFailure("SideLyricsIsland") { "save side lyrics island position failed" }
    }
}
