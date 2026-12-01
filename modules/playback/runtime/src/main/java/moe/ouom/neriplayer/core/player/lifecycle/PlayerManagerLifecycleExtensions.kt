@file:androidx.annotation.OptIn(
    markerClass = [androidx.media3.common.util.UnstableApi::class, androidx.media3.common.util.ExperimentalApi::class]
)

package moe.ouom.neriplayer.core.player.lifecycle
import moe.ouom.neriplayer.core.player.runtime.stats.PlaybackStatsTracker

import moe.ouom.neriplayer.core.player.session.AppQueueSongIdentity

import moe.ouom.neriplayer.data.settings.playback.toAudioEffectsSettings
import moe.ouom.neriplayer.data.settings.playback.toPlaybackSoundConfig
import moe.ouom.neriplayer.core.player.audio.effects.AudioOutputRouteMonitor

import moe.ouom.neriplayer.core.player.engine.datasource.ServerMediaLoadErrorPolicy
import android.app.Application
import coil.Coil
import android.os.SystemClock
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.host.biliCookieRepo
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.lyrics.lyricon.LyriconManager
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.audio.focus.StartupAudioFocusController
import moe.ouom.neriplayer.core.player.audio.route.AudioDeviceRouteOwner
import moe.ouom.neriplayer.core.player.audio.route.PlayerManagerAudioDeviceRoutePort
import moe.ouom.neriplayer.core.player.debug.PlayerMainThreadContract
import moe.ouom.neriplayer.core.player.audio.reactive.AudioReactive
import moe.ouom.neriplayer.core.player.audio.loudness.PlaybackLoudnessMemory
import moe.ouom.neriplayer.core.player.engine.ReactiveRenderersFactory
import moe.ouom.neriplayer.core.player.engine.datasource.ConditionalHttpDataSourceFactory
import moe.ouom.neriplayer.core.player.engine.datasource.CacheReadTrafficDataSource
import moe.ouom.neriplayer.core.player.engine.datasource.PlaybackCacheKeyFactory
import moe.ouom.neriplayer.data.local.storage.source.PlaybackMediaCacheStorage
import moe.ouom.neriplayer.core.player.engine.datasource.PlaybackRouteDiagnostics
import moe.ouom.neriplayer.core.player.lyrics.FloatingLyricsOverlayManager
import moe.ouom.neriplayer.core.player.lyrics.attachLiveLyricSurfaces
import moe.ouom.neriplayer.core.player.lyrics.clearExternalBluetoothLyricLine
import moe.ouom.neriplayer.core.player.lyrics.releaseLiveLyricSurfaces
import moe.ouom.neriplayer.core.player.network.PlaybackNetworkResumeOwner
import moe.ouom.neriplayer.core.player.persistence.RestoredPlayerStatePreload
import moe.ouom.neriplayer.core.player.persistence.applyRestoredStateSnapshot
import moe.ouom.neriplayer.core.player.persistence.completeInitialRestoration
import moe.ouom.neriplayer.core.player.persistence.applyCommittedLyricOverrides
import moe.ouom.neriplayer.data.sync.store.github.SecureTokenStorage
import moe.ouom.neriplayer.core.player.persistence.restoreState
import moe.ouom.neriplayer.core.player.playback.AppPlaybackStatsWritePort
import moe.ouom.neriplayer.core.player.persistence.stats.AppPlaybackStatsPendingWrites
import moe.ouom.neriplayer.core.player.runtime.stats.PlaybackStatsOwner
import moe.ouom.neriplayer.core.player.playback.clearAudioRouteMuteSuppression
import moe.ouom.neriplayer.core.player.policy.offload.pcmAudioRequirements
import moe.ouom.neriplayer.core.player.policy.offload.shouldUpdateAudioOffloadForReactiveChange
import moe.ouom.neriplayer.core.player.usb.path.UsbExclusiveAudioPathTracker
import moe.ouom.neriplayer.core.player.usb.recovery.PlayerManagerUsbExclusiveLivenessPort
import moe.ouom.neriplayer.core.player.usb.recovery.PlayerManagerUsbInterruptedPlaybackPort
import moe.ouom.neriplayer.core.player.usb.recovery.UsbExclusiveLivenessOwner
import moe.ouom.neriplayer.core.player.usb.recovery.UsbInterruptedPlaybackOwner
import moe.ouom.neriplayer.core.player.usb.route.PlayerManagerUsbSinkRoutePort
import moe.ouom.neriplayer.core.player.usb.route.UsbSinkRouteOwner
import moe.ouom.neriplayer.core.player.usb.route.UsbRouteTransitionOwner
import moe.ouom.neriplayer.core.player.usb.route.PlayerManagerUsbSystemAudioRoutePort
import moe.ouom.neriplayer.core.player.usb.route.UsbSystemAudioRouteOwner
import moe.ouom.neriplayer.core.player.usb.route.PlayerManagerUsbPlaybackRoutePort
import moe.ouom.neriplayer.core.player.usb.route.UsbPlaybackRouteOwner
import moe.ouom.neriplayer.core.player.usb.route.AndroidUsbPlaybackNativeRoutePort
import moe.ouom.neriplayer.core.player.usb.session.UsbExclusiveSessionController
import moe.ouom.neriplayer.core.player.usb.system.UsbExclusiveSystemSoundGuard
import moe.ouom.neriplayer.core.player.watchdog.cancelPlaybackStartupWatchdog
import moe.ouom.neriplayer.core.player.url.clearActivePlaybackCandidates
import moe.ouom.neriplayer.core.player.watchdog.resetPlaybackRuntimeWatchdog
import moe.ouom.neriplayer.data.settings.lyrics.LyricSourcePreferencePolicy
import moe.ouom.neriplayer.data.settings.storage.CacheSizePolicy
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackPreferenceSnapshot
import moe.ouom.neriplayer.data.model.settings.usb.UsbExclusivePreferences
import moe.ouom.neriplayer.data.settings.playback.readPlaybackPreferenceSnapshotCached
import moe.ouom.neriplayer.data.settings.playback.readPlaybackPreferenceSnapshotSync
import moe.ouom.neriplayer.data.settings.usb.toUsbExclusivePreferences
import moe.ouom.neriplayer.core.player.report.observePlatformPlayHistorySync
import moe.ouom.neriplayer.core.player.lifecycle.engine.PlaybackDecoderDiagnosticsListener
import moe.ouom.neriplayer.core.player.lifecycle.engine.PlaybackPlayerListener
import moe.ouom.neriplayer.core.player.lifecycle.settings.observeAudioOutputSettings
import moe.ouom.neriplayer.core.player.lifecycle.settings.observeBiliSkipSegmentPromptSetting
import moe.ouom.neriplayer.core.player.lifecycle.settings.observeCacheSizeSetting
import moe.ouom.neriplayer.core.player.lifecycle.settings.observeExternalLyricSurfaceSettings
import moe.ouom.neriplayer.core.player.lifecycle.settings.observeFloatingLyricsSettings
import moe.ouom.neriplayer.core.player.lifecycle.settings.observeLocalPlaylists
import moe.ouom.neriplayer.core.player.lifecycle.settings.observeLyricDefaultOffsetSettings
import moe.ouom.neriplayer.core.player.lifecycle.settings.observeLyricSourcePreferenceSettings
import moe.ouom.neriplayer.core.player.lifecycle.settings.observeLyriconSetting
import moe.ouom.neriplayer.core.player.lifecycle.settings.observeMobileDataAudioQualitySettings
import moe.ouom.neriplayer.core.player.lifecycle.settings.observeNeteaseSourceFallbackSettings
import moe.ouom.neriplayer.core.player.lifecycle.settings.observePlaybackFadeSettings
import moe.ouom.neriplayer.core.player.lifecycle.settings.observePlaybackProgressSettings
import moe.ouom.neriplayer.core.player.lifecycle.settings.observePlaybackSoundSettings
import moe.ouom.neriplayer.core.player.lifecycle.settings.observePreferredAudioQualitySettings
import moe.ouom.neriplayer.core.player.lifecycle.settings.observeUsbKeepAliveSetting
import java.io.File
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter


internal fun PlayerManager.releaseMediaCache() {
    // 先摘除再取消：摘除后回调无法再登记新的旧库导入
    val (owner, mediaCache) = detachPlaybackMediaCache()
    mediaCacheMigrationJob?.cancel()
    mediaCacheMigrationJob = null
    if (owner != null) owner.close() else mediaCache?.release()
}

internal fun PlayerManager.initializeWithoutPreloadImpl(app: Application) {
    val (preferences, maxCacheSize) = fallbackStartupPreferences(readPlaybackPreferenceSnapshotCached(app)) {
        readPlaybackPreferenceSnapshotSync(app)
    }
    initializeImpl(app, maxCacheSize, preferences)
}

/** 快照缺失时只能拿到默认偏好，其中的缓存上限并非用户设置，按未知返回，不能拿它淘汰用户缓存 */
internal fun fallbackStartupPreferences(
    cached: PlaybackPreferenceSnapshot?,
    readDefault: () -> PlaybackPreferenceSnapshot
): Pair<PlaybackPreferenceSnapshot, Long?> = (cached ?: readDefault()) to cached?.maxCacheSizeBytes

/** null 表示上限未知，保持 null 交给缓存 owner 只读不淘汰 */
internal fun normalizeStartupCacheLimit(bytes: Long?): Long? = bytes?.let(CacheSizePolicy::normalizeCacheSizeBytes)

internal fun PlayerManager.initializeImpl(
    app: Application,
    maxCacheSize: Long?,
    startupPlaybackPreferences: PlaybackPreferenceSnapshot? = null,
    restorationPreload: RestoredPlayerStatePreload = RestoredPlayerStatePreload.NeedsFallback
) {
    if (!beginInitialization()) return
    val effectiveMaxCacheSize = normalizeStartupCacheLimit(maxCacheSize)
    try {
        try {
            prepareInitializationSession(app, effectiveMaxCacheSize)
            applyInitialPlaybackPreferences(app, startupPlaybackPreferences)
            initializePlaybackEngine(app, effectiveMaxCacheSize)
            observePlaybackSettings()
            completeInitialization(restorationPreload, effectiveMaxCacheSize)
            observeCommittedLyricOverrides()
        } catch (error: Throwable) {
            rollbackInitialization(error, effectiveMaxCacheSize)
        }
    } finally {
        finishInitializationAttempt()
    }
}

private fun PlayerManager.beginInitialization(): Boolean = synchronized(initializationLock) {
    val ignoreReason = initializationIgnoreReason(initialized, initializationInProgress)
    if (ignoreReason != null) {
        NPLogger.d("NERI-PlayerManager", ignoreReason)
        false
    } else {
        initializationInProgress = true
        true
    }
}

internal fun initializationIgnoreReason(initialized: Boolean, inProgress: Boolean): String? = when {
    initialized -> "initialize(): ignored because already initialized"
    inProgress -> "initialize(): ignored because initialization is already running"
    else -> null
}

private fun PlayerManager.prepareInitializationSession(app: Application, effectiveMaxCacheSize: Long?) {
    NPLogger.d(
        "NERI-PlayerManager",
        "initialize(): maxCacheSize=$effectiveMaxCacheSize, app=${app.packageName}, stack=[${debugStackHint()}]"
    )
    application = app
    PlayerMainThreadContract.enableFor(app)
    PlaybackLoudnessMemory.attach(app)
    moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager.ensureInitialized(app)
    moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager.playerHost =
        moe.ouom.neriplayer.core.player.dlna.session.PlayerManagerDlnaAdapter
    _localPlaylistsReadyFlow.value = false
    FloatingLyricsOverlayManager.initialize(app)
    currentCacheSize = effectiveMaxCacheSize ?: 0L

    statePersistenceCoordinator.reopen()
    urlRefreshController.cancelCurrent()
    ioScope = newIoScope()
    mainScope = newMainScope()
    playbackSoundOwner.rebindScopes(mainScope, ioScope)
    audioEffectsOwner.rebindScope(ioScope)
    playbackQualityOwner.rebindScope(ioScope)
    playbackTransportOwner.rebindScope(mainScope)

    stateFile = File(app.filesDir, "last_playlist.json")
    playbackStateFile = File(app.filesDir, "last_playback_state.json")
    statePersistenceWriter.invalidate()
    queueSessionBindings.prepareForNewEngine()
    lastStatePersistAtMs = 0L
    playbackProgressOwner.resetPersistenceClock()
    AppPlaybackStatsPendingWrites.bind(app)
    AppPlaybackStatsPendingWrites.queue.activate(AppPlaybackStatsWritePort)
    playbackStatsOwner = PlaybackStatsOwner(
        ioScope, AppPlaybackStatsWritePort, PlaybackStatsTracker(AppQueueSongIdentity::stableKey, readClearedAt = AppPlaybackStatsWritePort::clearedAt),
        AppPlaybackStatsPendingWrites.queue
    )
    val appWasInForeground = usbExclusiveLivenessOwner.appInForeground
    usbExclusiveLivenessOwner.cancelJobs()
    usbExclusiveLivenessOwner = UsbExclusiveLivenessOwner(
        mainScope,
        PlayerManagerUsbExclusiveLivenessPort,
        initialForeground = appWasInForeground
    )
    val interruptedIntent = usbInterruptedPlaybackOwner.intent
    usbInterruptedPlaybackOwner.cancelReattach()
    usbInterruptedPlaybackOwner = UsbInterruptedPlaybackOwner(
        mainScope,
        PlayerManagerUsbInterruptedPlaybackPort,
        initialIntent = interruptedIntent
    )
    val pendingUsbPreference = usbSinkRouteOwner.pendingPreferenceReconfiguration
    val lastUsbSinkReconfigurationAtMs = usbSinkRouteOwner.lastReconfiguredAtMs
    usbSinkRouteOwner.cancel()
    usbSinkRouteOwner = UsbSinkRouteOwner(
        mainScope,
        PlayerManagerUsbSinkRoutePort,
        SystemClock::elapsedRealtime,
        initialPendingPreferenceReconfiguration = pendingUsbPreference,
        initialLastReconfiguredAtMs = lastUsbSinkReconfigurationAtMs
    )
    val routeGeneration = usbRouteTransitionOwner.generation
    val recoveryAttempts = usbRouteTransitionOwner.recoveryAttempts
    usbRouteTransitionOwner.cancelRouteJobs()
    usbRouteTransitionOwner = UsbRouteTransitionOwner(
        mainScope,
        onToggleTimeout = { reason -> markUsbExclusivePlaybackPreparing(false, reason) },
        initialGeneration = routeGeneration,
        initialRecoveryAttempts = recoveryAttempts
    )
    usbSystemAudioRouteOwner = UsbSystemAudioRouteOwner(
        usbRouteTransitionOwner,
        usbSinkRouteOwner,
        PlayerManagerUsbSystemAudioRoutePort,
        SystemClock::elapsedRealtime
    )
    usbPlaybackRouteOwner = UsbPlaybackRouteOwner(
        mainScope,
        usbRouteTransitionOwner,
        usbSinkRouteOwner,
        usbSystemAudioRouteOwner,
        PlayerManagerUsbPlaybackRoutePort,
        AndroidUsbPlaybackNativeRoutePort
    )
    audioDeviceRouteOwner.release()
    audioDeviceRouteOwner = AudioDeviceRouteOwner(mainScope, PlayerManagerAudioDeviceRoutePort)
}

private fun PlayerManager.applyInitialPlaybackPreferences(
    app: Application,
    startupPlaybackPreferences: PlaybackPreferenceSnapshot?
) {
    val initialPlaybackPreferences =
        startupPlaybackPreferences ?: readPlaybackPreferenceSnapshotSync(app)
    preferredQuality = initialPlaybackPreferences.audioQuality
    youtubePreferredQuality = initialPlaybackPreferences.youtubeAudioQuality
    biliPreferredQuality = initialPlaybackPreferences.biliAudioQuality
    mobileDataFollowDefaultAudioQuality =
        initialPlaybackPreferences.mobileDataFollowDefaultAudioQuality
    mobileDataNeteaseAudioQuality =
        initialPlaybackPreferences.mobileDataNeteaseAudioQuality
    mobileDataYouTubeAudioQuality =
        initialPlaybackPreferences.mobileDataYouTubeAudioQuality
    mobileDataBiliAudioQuality =
        initialPlaybackPreferences.mobileDataBiliAudioQuality
    keepLastPlaybackProgressEnabled =
        initialPlaybackPreferences.keepLastPlaybackProgress
    rememberLongFormPlaybackProgressEnabled =
        initialPlaybackPreferences.rememberLongFormPlaybackProgress
    keepPlaybackModeStateEnabled =
        initialPlaybackPreferences.keepPlaybackModeState
    neteaseAutoSourceSwitchEnabled =
        initialPlaybackPreferences.neteaseAutoSourceSwitch
    neteaseLocalSourceFallbackEnabled =
        initialPlaybackPreferences.neteaseLocalSourceFallback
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
    stopOnBluetoothDisconnectEnabled =
        initialPlaybackPreferences.stopOnBluetoothDisconnect
    usbExclusivePlaybackEnabled =
        initialPlaybackPreferences.usbExclusivePlayback
    usbExclusivePreferences = initialPlaybackPreferences.toUsbExclusivePreferences()
    UsbExclusiveAudioPathTracker.updateRequested(usbExclusivePlaybackEnabled)
    allowMixedPlaybackEnabled =
        initialPlaybackPreferences.allowMixedPlayback
    lyricDefaultOffsets.update {
        it.copy(
            cloudMusicMs = initialPlaybackPreferences.cloudMusicLyricDefaultOffsetMs,
            qqMusicMs = initialPlaybackPreferences.qqMusicLyricDefaultOffsetMs,
            kugouMs = initialPlaybackPreferences.kugouLyricDefaultOffsetMs,
            lrclibMs = initialPlaybackPreferences.lrclibLyricDefaultOffsetMs,
            amllTtmlMs = initialPlaybackPreferences.amllTtmlLyricDefaultOffsetMs
        )
    }
    externalBluetoothLyricsEnabled = false
    externalBluetoothTranslationEnabled = false
    dynamicIslandLyricsEnabled = false
    amllLyricsEnabled = initialPlaybackPreferences.amllLyricsEnabled
    preferWordTimedLyrics = initialPlaybackPreferences.preferWordTimedLyrics
    defaultLyricSource = LyricSourcePreferencePolicy.fromStorage(
        initialPlaybackPreferences.defaultLyricSource
    )
    lyriconEnabled = initialPlaybackPreferences.lyriconEnabled
    LyriconManager.setEnabled(lyriconEnabled)
    initializeLyriconIfEnabled(app)
    playbackSoundOwner.restoreInitialPreferences(
        initialPlaybackPreferences.toPlaybackSoundConfig(),
        initialPlaybackPreferences.playbackHighResolutionOutputEnabled
    )
    audioEffectsOwner.restore(initialPlaybackPreferences.toAudioEffectsSettings())
    val fade = playbackFade.current
    NPLogger.d(
        "NERI-PlayerManager",
        "initialize(): prefs quality=$preferredQuality, youtubeQuality=$youtubePreferredQuality, biliQuality=$biliPreferredQuality, mobileDataFollowDefault=$mobileDataFollowDefaultAudioQuality, mobileDataQuality=$mobileDataNeteaseAudioQuality/$mobileDataYouTubeAudioQuality/$mobileDataBiliAudioQuality, keepProgress=$keepLastPlaybackProgressEnabled, rememberLongFormProgress=$rememberLongFormPlaybackProgressEnabled, keepMode=$keepPlaybackModeStateEnabled, neteaseAutoSourceSwitch=$neteaseAutoSourceSwitchEnabled, neteaseLocalSourceFallback=$neteaseLocalSourceFallbackEnabled, fadeIn=${fade.fadeInEnabled}/${fade.fadeInDurationMs}ms, crossfade=${fade.crossfadeNextEnabled}/${fade.crossfadeInDurationMs}ms, highResolutionOutput=$playbackHighResolutionOutputEnabled, stopOnBluetoothDisconnect=$stopOnBluetoothDisconnectEnabled, usbExclusivePlayback=$usbExclusivePlaybackEnabled, allowMixedPlayback=$allowMixedPlaybackEnabled"
    )
}

private fun PlayerManager.initializeLyriconIfEnabled(app: Application) {
    if (lyriconEnabled) initializeLyriconWhenNeeded(app)
}

private fun initializeLyriconWhenNeeded(app: Application) {
    if (!LyriconManager.isInitialized()) LyriconManager.initialize(app)
}

private fun PlayerManager.initializePlaybackEngine(app: Application, effectiveMaxCacheSize: Long?) {
    val mediaSourceFactory = createPlaybackMediaSourceFactory(app, effectiveMaxCacheSize)
    player = buildPlaybackPlayer(app, mediaSourceFactory)
    player.addAnalyticsListener(PlaybackDecoderDiagnosticsListener(this))
    attachPlaybackAudioOutput(app)
    _playWhenReadyFlow.value = player.playWhenReady
    _playerPlaybackStateFlow.value = player.playbackState
    observeAudioOffloadPreferences()

    player.repeatMode = Player.REPEAT_MODE_OFF
    player.addListener(PlaybackPlayerListener(this))
    player.playWhenReady = false
}

private fun PlayerManager.createPlaybackMediaSourceFactory(
    app: Application,
    effectiveMaxCacheSize: Long?
): DefaultMediaSourceFactory {
    val okHttpClient = PlayerDependencies.repositories.sharedOkHttpClient.newBuilder()
        .addNetworkInterceptor(PlaybackRouteDiagnostics)
        .build()
    val upstreamFactory: HttpDataSource.Factory = OkHttpDataSource.Factory(okHttpClient)
    val conditionalFactory = ConditionalHttpDataSourceFactory(
        upstreamFactory,
        biliCookieRepo,
        PlayerDependencies.repositories.youtubeAuthRepo,
        trafficStatsRepository = PlayerDependencies.repositories.trafficStatsRepo
    )
    conditionalHttpFactory = conditionalFactory

    val finalDataSourceFactory = createPlaybackDataSourceFactory(
        app,
        effectiveMaxCacheSize,
        conditionalFactory
    )

    val extractorsFactory = androidx.media3.extractor.DefaultExtractorsFactory()
        .setConstantBitrateSeekingEnabled(true)
    return DefaultMediaSourceFactory(
        finalDataSourceFactory,
        extractorsFactory
    ).setLoadErrorHandlingPolicy(ServerMediaLoadErrorPolicy())
}

private fun PlayerManager.buildPlaybackPlayer(
    app: Application,
    mediaSourceFactory: DefaultMediaSourceFactory
): ExoPlayer {
    // USB 独占优先保留解码器的原生整数 PCM, 别在进入 native USB 前强行改成 float
    val enableFloatOutput = shouldEnableFloatPlaybackOutput(
        playbackHighResolutionOutputEnabled,
        usbExclusivePlaybackEnabled
    )
    val renderersFactory = ReactiveRenderersFactory(app)
        .setEnableAudioFloatOutput(enableFloatOutput)
        // 硬解初始化失败时允许 Media3 尝试低优先级的兼容解码器
        .setEnableDecoderFallback(true)
        .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)

    return ExoPlayer.Builder(app, renderersFactory)
        .setMediaSourceFactory(mediaSourceFactory)
        .setLoadControl(buildAudioLoadControl())
        // 纯音频播放按 AudioTrack 缓冲余量休眠，息屏时不再每 10 ms 唤醒一次播放线程
        .experimentalSetDynamicSchedulingEnabled(true)
        .build()
}

private fun PlayerManager.attachPlaybackAudioOutput(app: Application) {
    applyInitialPlaybackWakeMode()
    playbackSoundOwner.attachPlayer(player)
    applyPlaybackSoundConfig(playbackSoundConfig, persist = false)
    audioOutputRouteMonitor?.stop()
    audioOutputRouteMonitor = AudioOutputRouteMonitor(app, audioEffectsOwner::onRouteChanged).also { it.start() }
    applyAudioFocusPolicy()
    applyUsbExclusivePlaybackPolicy()
}

private fun PlayerManager.observeAudioOffloadPreferences() {
    AudioReactive.setEnabledChangeListener { enabled ->
        mainScope.launch {
            val currentAudioReactiveEnabled = AudioReactive.enabled
            val playbackActive = isTransportActiveWithoutInitialization()
            if (
                shouldUpdateAudioOffloadForReactiveChange(
                    audioReactiveEnabled = enabled,
                    playbackActive = playbackActive,
                    currentAudioReactiveEnabled = currentAudioReactiveEnabled
                )
            ) {
                updateAudioOffloadPreferences("audio_reactive_$enabled")
            } else {
                NPLogger.d(
                    "NERI-PlayerManager",
                    "skip audio offload preference update: " +
                        "audioReactive=$enabled currentAudioReactive=$currentAudioReactiveEnabled " +
                        "playbackActive=$playbackActive"
                )
            }
        }
    }
    updateAudioOffloadPreferences("player_initialize")
    player.addAudioOffloadListener(object : ExoPlayer.AudioOffloadListener {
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

private fun PlayerManager.createPlaybackDataSourceFactory(
    app: Application,
    maxCacheSize: Long?,
    upstream: ConditionalHttpDataSourceFactory
): androidx.media3.datasource.DataSource.Factory {
    return createCachedPlaybackDataSourceFactory(app, maxCacheSize, upstream)
}

internal fun shouldUsePlaybackMediaCache(maxCacheSize: Long): Boolean {
    if (maxCacheSize > 0) return true
    return maxCacheSize == CacheSizePolicy.UNLIMITED_CACHE_SIZE_BYTES
}

internal fun shouldEnableFloatPlaybackOutput(highResolutionOutput: Boolean, usbExclusive: Boolean): Boolean =
    highResolutionOutput && !usbExclusive

private fun PlayerManager.createCachedPlaybackDataSourceFactory(
    app: Application,
    maxCacheSize: Long?,
    upstream: ConditionalHttpDataSourceFactory
): androidx.media3.datasource.DataSource.Factory {
    val storage = PlaybackMediaCacheStorage(app.filesDir, app.cacheDir)
    val owner = installPlaybackMediaCacheOwner(storage, StandaloneDatabaseProvider(app), maxCacheSize, ioScope)
    val cacheDsFactory = owner.createDataSourceFactory(
        upstream,
        CacheReadTrafficDataSource.Factory(PlayerDependencies.repositories.trafficStatsRepo),
        PlaybackCacheKeyFactory
    )
    return androidx.media3.datasource.DefaultDataSource.Factory(app, cacheDsFactory)
}

private fun PlayerManager.observePlaybackSettings() {
    attachLiveLyricSurfaces()
    observeBiliSubtitleLyricsSettings()
    observePlatformPlayHistorySync()
    observeCacheSizeSetting()
    observePreferredAudioQualitySettings()
    observeMobileDataAudioQualitySettings()
    observeLyriconSetting()
    observeLyricSourcePreferenceSettings()
    observeExternalLyricSurfaceSettings()
    observeBiliSkipSegmentPromptSetting()
    observeFloatingLyricsSettings()
    observeLyricDefaultOffsetSettings()
    observePlaybackFadeSettings()
    observePlaybackSoundSettings()
    observeUsbKeepAliveSetting()
    observePlaybackProgressSettings()
    observeNeteaseSourceFallbackSettings()
    observeAudioOutputSettings()
    observeLocalPlaylists()
}

private fun PlayerManager.observeCommittedLyricOverrides() {
    ioScope.launch {
        try {
            val storage = SecureTokenStorage(application)
            storage.lyricOverridesVersion.collect {
                try {
                    applyCommittedLyricOverrides(storage)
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

private fun PlayerManager.completeInitialization(
    restorationPreload: RestoredPlayerStatePreload,
    effectiveMaxCacheSize: Long?
) {
    audioDeviceRouteOwner.register()
    completeInitialRestoration(
        restorationPreload = restorationPreload,
        applySnapshot = { applyRestoredStateSnapshot(it) },
        restoreState = { restoreState() }
    )

    sleepTimerManager = createSleepTimerManager()

    initialized = true
    NPLogger.d(
        "NERI-PlayerManager",
        "initialize(): success, cacheSize=$effectiveMaxCacheSize, restoredQueueSize=${currentPlaylist.size}, currentIndex=$currentIndex, currentDevice=${initialAudioDeviceDescription()}"
    )
}

private fun PlayerManager.initialAudioDeviceDescription(): String {
    val device = _currentAudioDevice.value
    if (device == null) return "null:null"
    return "${device.type}:${device.name}"
}

private fun PlayerManager.rollbackInitialization(e: Throwable, effectiveMaxCacheSize: Long?) {
    statePersistenceCoordinator.close()
    statePersistenceWriter.invalidate()
    urlRefreshController.cancelCurrent()
    NPLogger.e(
        "NERI-PlayerManager",
        "initialize(): failed, cacheSize=$effectiveMaxCacheSize, currentPlaylistSize=${currentPlaylist.size}, currentIndex=$currentIndex",
        e
    )
    NPLogger.w(
        "NERI-PlayerManager",
        "initialize(): rollback begin, playerInitialized=${isPlayerInitialized()}, cacheInitialized=${isCacheInitialized()}, conditionalFactoryPresent=${conditionalHttpFactory != null}"
    )
    rollbackInitializationStep("unregistered audio device callback", "unregister audio callback") {
        audioDeviceRouteOwner.release()
        stopAudioOutputRouteMonitor()
    }
    rollbackInitializationStep("closed conditional http factory", "close conditional factory") {
        conditionalHttpFactory?.close()
    }
    conditionalHttpFactory = null
    rollbackInitializationStep("released player", "release player") {
        releasePlayerAfterFailedInitialization()
    }
    rollbackInitializationStep("released playback effects", "release effects") {
        playbackSoundOwner.releaseEngine()
    }
    rollbackInitializationStep("released cache", "release cache") { releaseMediaCache() }
    rollbackInitializationStep("cancelled mainScope", "cancel mainScope") { mainScope.cancel() }
    rollbackInitializationStep("cancelled ioScope", "cancel ioScope") { ioScope.cancel() }
    rollbackInitializationStep("released lyricon", "release lyricon") { LyriconManager.release() }
    rollbackInitializationStep("released live lyrics", "release live lyrics") { releaseLiveLyricSurfaces() }
    initialized = false
}

private fun PlayerManager.releasePlayerAfterFailedInitialization() {
    if (isPlayerInitialized()) player.release()
}

private fun rollbackInitializationStep(
    successMessage: String,
    failureMessage: String,
    release: () -> Unit
) {
    runCatching {
        release()
        NPLogger.d("NERI-PlayerManager", "initialize(): rollback $successMessage")
    }.onFailure { error ->
        NPLogger.w("NERI-PlayerManager", "initialize(): rollback $failureMessage failed: ${error.message}")
    }
}

private fun PlayerManager.finishInitializationAttempt() {
    if (!initialized) {
        statePersistenceCoordinator.close()
        statePersistenceWriter.invalidate()
        urlRefreshController.cancelCurrent()
    }
    synchronized(initializationLock) {
        initializationInProgress = false
    }
}

internal suspend fun PlayerManager.clearCacheImpl(
    clearAudio: Boolean = true,
    clearImage: Boolean = true
): Pair<Boolean, String> {
    return kotlinx.coroutines.withContext(Dispatchers.IO) {
        try {
            val audio = if (clearAudio) clearMediaCacheResources() else MediaCacheClearCount()
            val imagesCleared = !clearImage || clearImageCaches()
            NPLogger.d(
                "NERI-Player",
                "Cache Clear: removed ${audio.removed} resources through SimpleCache, " +
                    "failed=${audio.failed}, imagesCleared=$imagesCleared."
            )
            cacheClearResult(audio, clearImage, imagesCleared)
        } catch (e: Exception) {
            NPLogger.e("NERI-Player", "Clear cache failed", e)
            Pair(
                false,
                getLocalizedString(
                    CoreCommonR.string.toast_cache_clear_error,
                    e.message ?: "Unknown"
                )
            )
        }
    }
}

internal data class MediaCacheClearCount(val removed: Int = 0, val failed: Int = 0)

private suspend fun PlayerManager.clearMediaCacheResources(): MediaCacheClearCount {
    val mediaCache = awaitPlaybackMediaCache() ?: return MediaCacheClearCount()
    var removed = 0
    var failed = 0
    HashSet(mediaCache.keys).forEach { key ->
        if (runCatching { mediaCache.removeResource(key) }.isSuccess) removed++ else failed++
    }
    return MediaCacheClearCount(removed, failed)
}

/** 通过 Coil 自己的缓存接口清理，避免绕过正在使用的磁盘缓存日志，内存里的图片也一起清掉 */
@OptIn(coil.annotation.ExperimentalCoilApi::class)
private fun PlayerManager.clearImageCaches(): Boolean = runCatching {
    val imageLoader = Coil.imageLoader(application)
    imageLoader.memoryCache?.clear()
    imageLoader.diskCache?.clear()
}.onFailure { NPLogger.w("NERI-Player", "Clear image cache failed", it) }.isSuccess

private fun PlayerManager.cacheClearResult(
    audio: MediaCacheClearCount,
    clearImage: Boolean,
    imagesCleared: Boolean
): Pair<Boolean, String> {
    val (success, messageRes) = cacheClearOutcome(audio, clearImage, imagesCleared)
    return Pair(success, getLocalizedString(messageRes))
}

/** 任何一项没删掉都报告部分失败，避免设置页把未完成的清理显示成成功 */
internal fun cacheClearOutcome(
    audio: MediaCacheClearCount,
    clearImage: Boolean,
    imagesCleared: Boolean
): Pair<Boolean, Int> {
    val success = audio.failed == 0 && imagesCleared
    val messageRes = when {
        !success -> CoreCommonR.string.cache_clear_partial
        audio.removed > 0 || clearImage -> CoreCommonR.string.cache_clear_complete
        else -> CoreCommonR.string.settings_cache_empty
    }
    return success to messageRes
}

internal fun PlayerManager.ensureInitializedImpl() {
    PlayerMainThreadContract.check("ensureInitialized")
    if (initialized || !isApplicationInitialized() || initializationInProgress) return
    NPLogger.d("NERI-PlayerManager", "ensureInitialized(): lazy initialize with existing application")
    initialize(application)
}

internal fun PlayerManager.updateAudioOffloadPreferences(reason: String) {
    if (!isPlayerInitialized()) return
    val pcmRequirements = pcmAudioRequirements(
        usbExclusivePlaybackEnabled = usbExclusivePlaybackEnabled,
        playbackSpeed = playbackSoundConfig.speed,
        playbackPitch = playbackSoundConfig.pitch,
        audioEffectsActive = audioEffectsOwner.isDspActive,
        volumeBalance = playbackSoundConfig.volumeBalance,
        volumeNormalizationEnabled = playbackSoundConfig.volumeNormalizationEnabled,
        highResolutionOutputEnabled = playbackHighResolutionOutputEnabled,
        audioReactiveActive = AudioReactive.enabled,
        audioSource = _currentPlaybackAudioInfo.value?.source,
        listenTogetherPlaybackRate = listenTogetherSyncPlaybackRate,
        offloadStallFallbackActive = audioOffloadStallFallbackActive,
    )
    val requiresPcmProcessing = pcmRequirements.isNotEmpty()
    if (lastRequiresPcmAudioProcessing == requiresPcmProcessing) return
    lastRequiresPcmAudioProcessing = requiresPcmProcessing

    val offloadMode = if (requiresPcmProcessing) {
        TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED
    } else {
        TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED
    }
    val audioOffload = TrackSelectionParameters.AudioOffloadPreferences.Builder()
        .setAudioOffloadMode(offloadMode)
        .build()
    player.trackSelectionParameters = player.trackSelectionParameters
        .buildUpon()
        .setAudioOffloadPreferences(audioOffload)
        .build()
    NPLogger.i(
        "NERI-PlayerManager",
        "audio offload preference updated: enabled=${!requiresPcmProcessing} " +
            "reason=$reason pcmRequirements=${pcmRequirements.joinToString()}"
    )
}

internal fun PlayerManager.handleAudioBecomingNoisyImpl(): Boolean =
    moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding.interruptOr { audioDeviceRouteOwner.onAudioBecomingNoisy() }

internal fun PlayerManager.handleUsbExclusivePlaybackSettingChanged(enabled: Boolean) {
    if (enabled) moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding.interrupt("OUTPUT")
    usbPlaybackRouteOwner.changeSetting(enabled)
}

internal fun PlayerManager.handleUsbExclusivePreferencesChanged(preferences: UsbExclusivePreferences) {
    usbPlaybackRouteOwner.changePreferences(preferences)
}

internal fun PlayerManager.retryUsbExclusivePlayback(reason: String) {
    usbPlaybackRouteOwner.retry(reason)
}

internal fun PlayerManager.scheduleUsbExclusiveTransportRecovery(reason: String) {
    usbPlaybackRouteOwner.scheduleTransportRecovery(reason)
}

internal fun PlayerManager.markUsbExclusiveNativePathActive(reason: String) {
    usbPlaybackRouteOwner.markNativePathActive(reason)
}

internal fun PlayerManager.tryRecoverUsbExclusivePlaybackAfterNativeTransferFailure(
    reason: String,
    runtimeReport: String
): Boolean = usbPlaybackRouteOwner.recoverAfterTransferFailure(reason, runtimeReport)

internal fun PlayerManager.stopPlaybackAfterUsbExclusiveNativeFailure(reason: String) {
    usbPlaybackRouteOwner.stopAfterNativeFailure(reason)
}

internal fun PlayerManager.prepareUsbExclusiveRouteForManualPlayback(reason: String): Boolean =
    usbPlaybackRouteOwner.prepareManualPlayback(reason)

fun PlayerManager.updateUsbExclusiveForegroundState(
    foreground: Boolean,
    reason: String
) {
    usbExclusiveLivenessOwner.updateForegroundState(foreground, reason)
}

internal fun PlayerManager.recoverUsbExclusivePlaybackIfUnhealthy(
    reason: String,
    forceRecovery: Boolean = false
): Boolean = usbPlaybackRouteOwner.recoverIfUnhealthy(reason, forceRecovery)

fun PlayerManager.recoverUsbExclusivePlaybackOnForeground(reason: String) {
    usbExclusiveLivenessOwner.recoverOnForeground(reason)
}

internal fun PlayerManager.cancelUsbExclusiveRecovery(reason: String) {
    usbExclusiveLivenessOwner.cancelJobs()
    NPLogger.d("NERI-UsbExclusive", "cancelUsbExclusiveRecovery(): reason=$reason")
}

internal fun PlayerManager.resumeInterruptedUsbExclusivePlaybackIfNeeded(reason: String): Boolean =
    usbInterruptedPlaybackOwner.resumeOnSystemRouteIfNeeded(reason)

internal fun PlayerManager.scheduleUsbExclusivePlaybackResumeAfterDeviceAttach(reason: String) {
    usbInterruptedPlaybackOwner.scheduleResumeAfterDeviceAttach(reason)
}

internal fun PlayerManager.clearUsbExclusiveInterruptedPlaybackIntent(reason: String) {
    usbInterruptedPlaybackOwner.clear(reason)
}

internal fun PlayerManager.applyUsbExclusivePlaybackPolicy(
    reconfigureAudioSink: Boolean = false,
    reconfigureReason: String = "usb_policy_changed",
    allowReconfigureWhilePlaying: Boolean = false
) {
    usbPlaybackRouteOwner.applyPolicy(reconfigureAudioSink, reconfigureReason, allowReconfigureWhilePlaying)
}

internal fun PlayerManager.scheduleUsbAudioSinkReconfiguration(
    reason: String,
    allowWhilePlaybackActive: Boolean = false,
    bypassCooldown: Boolean = false
) {
    usbSinkRouteOwner.schedule(reason, allowWhilePlaybackActive, bypassCooldown)
}

internal fun PlayerManager.releaseImpl() {
    serverRecoveryPosition = null
    if (!initialized) {
        NPLogger.d("NERI-PlayerManager", "release(): ignored because manager is already released")
        return
    }
    logPlaybackReleaseBegin()
    statePersistenceCoordinator.close()
    statePersistenceWriter.invalidate()
    urlRefreshController.cancelCurrent()
    clearRestoredPlayback()
    try {
        preparePlaybackRelease()
        stopPlaybackForRelease()
        releaseUsbSessionsAndJobs()
        releaseMediaJobsAndLyrics()
        releasePlayerEngine()
        releasePlaybackScopes()
        clearPlaybackStateAfterRelease()
        NPLogger.d("NERI-PlayerManager", "release(): completed")
    } finally {
        finishPlaybackRelease()
    }
}

private fun PlayerManager.logPlaybackReleaseBegin() {
    NPLogger.d(
        "NERI-PlayerManager",
        "release(): begin, currentSong=${_currentSongFlow.value?.name}, queueSize=${currentPlaylist.size}, currentIndex=$currentIndex, isPlaying=${isPlayingFlow.value}, mediaUrl=${_currentMediaUrl.value}, stack=[${debugStackHint()}]"
    )
}

private fun cancelJobForRelease(job: Job?) {
    job?.cancel()
}

private fun PlayerManager.preparePlaybackRelease() {
    updateResumePlaybackRequested(false)
    playbackTransportOwner.resetForRelease()
    cancelPlaybackStartupWatchdog(reason = "release")
    resetPlaybackRuntimeWatchdog(reason = "release")
    PlaybackNetworkResumeOwner.disarm("release")
    clearActivePlaybackCandidates()
    StartupAudioFocusController.release("player_release")

    audioDeviceRouteOwner.release()
}

private fun PlayerManager.stopPlaybackForRelease() {
    stopProgressUpdates()
    cancelVolumeFade(resetToFull = true)
    clearAudioRouteMuteSuppression(
        reason = "release",
        preserveExplicitRestore = false
    )
    cancelPendingPauseRequest(resetVolumeToFull = true)
    audioDeviceRouteOwner.cancelBluetoothDisconnectPause()
    flushPlaybackStatsAsync("release", stopTracking = true)
}

private fun PlayerManager.releaseUsbSessionsAndJobs() {
    playbackSoundOwner.cancelPersistenceForRelease()
    usbPlaybackRouteOwner.release()
    moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager.release()
}

private fun PlayerManager.releaseMediaJobsAndLyrics(): Unit = synchronized(this) {
    cancelJobForRelease(playJob)
    playJob = null
    cancelJobForRelease(currentGenericUrlPrefetchJob)
    currentGenericUrlPrefetchJob = null
    currentGenericUrlPrefetchKey = null
    genericUrlPrefetchCache.clear()
    cancelLyriconUpdate()
    cancelJobForRelease(externalBluetoothLyricsLoadJob)
    externalBluetoothLyricsLoadJob = null
    cancelJobForRelease(externalBluetoothTranslationLoadJob)
    externalBluetoothTranslationLoadJob = null
    externalBluetoothLyrics = emptyList()
    externalBluetoothPreferredLyricSource = null
    floatingTranslatedLyrics = emptyList()
    floatingTranslationMatchesByIndex = emptyMap()
    externalBluetoothLyricsSongKey = null
    externalBluetoothLyricsEnabled = false
    externalBluetoothTranslationEnabled = false
    dynamicIslandLyricsEnabled = false
    floatingLyricsEnabled = false
    floatingLyricsShowTranslation = true
    statusBarLyricsEnable = false
    clearExternalBluetoothLyricLine()
    releaseLiveLyricSurfaces()
    FloatingLyricsOverlayManager.release()
    LyriconManager.release()
}

private fun PlayerManager.stopAudioOutputRouteMonitor() {
    audioOutputRouteMonitor?.stop()
    audioOutputRouteMonitor = null
}

private fun PlayerManager.releasePlayerEngine() {
    releasePlayerIfInitialized()
    playbackSoundOwner.releaseEngine()
    stopAudioOutputRouteMonitor()
    _playWhenReadyFlow.value = false
    _playerPlaybackStateFlow.value = Player.STATE_IDLE
    releaseMediaCache()
    closeConditionalHttpFactory()
    conditionalHttpFactory = null
}

private fun PlayerManager.releasePlayerIfInitialized() {
    if (isPlayerInitialized()) {
        runCatching { player.stop() }
        player.release()
    }
}

private fun PlayerManager.closeConditionalHttpFactory() {
    conditionalHttpFactory?.close()
}

private fun PlayerManager.releasePlaybackScopes() {
    mainScope.cancel()
    playbackStatsOwner.cancelSharedScopeAfterWrites()
}

private fun PlayerManager.clearPlaybackStateAfterRelease() {
    playbackStatus.publishPlaying(PlaybackStatusWriter.LIFECYCLE, false)
    _currentMediaUrl.value = null
    _currentPlaybackAudioInfo.value = null
    currentMediaUrlResolvedAtMs = 0L
    setCurrentSongForPlayback(null)
    publishCurrentQueue(emptyList(), -1)
    clearPendingSeekPosition()
    playbackStatus.publishPosition(PlaybackStatusWriter.LIFECYCLE, 0L)

    consecutivePlayFailures = 0
}

private fun PlayerManager.finishPlaybackRelease() {
    initialized = false
    _localPlaylistsReadyFlow.value = false
    AudioReactive.setEnabledChangeListener(null)
    lastRequiresPcmAudioProcessing = null
    runCatching { closeConditionalHttpFactory() }
        .onFailure { NPLogger.w("NERI-PlayerManager", "release(): final conditional factory close failed", it) }
    conditionalHttpFactory = null
    UsbExclusiveSessionController.forceStopAllSessions("player_release_finally")
    UsbExclusiveSystemSoundGuard.forceRelease(application, "player_release_finally")
    StartupAudioFocusController.forceRelease("player_release_finally")
}
