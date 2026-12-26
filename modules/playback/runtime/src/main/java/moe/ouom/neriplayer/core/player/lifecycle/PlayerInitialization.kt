@file:androidx.annotation.OptIn(
    markerClass = [androidx.media3.common.util.UnstableApi::class, androidx.media3.common.util.ExperimentalApi::class]
)

package moe.ouom.neriplayer.core.player.lifecycle

import android.app.Application
import kotlinx.coroutines.cancel
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.audio.effects.AudioEffectsOwner
import moe.ouom.neriplayer.core.player.audio.loudness.PlaybackLoudnessMemory
import moe.ouom.neriplayer.core.player.debug.PlayerMainThreadContract
import moe.ouom.neriplayer.core.player.debug.debugStackHint
import moe.ouom.neriplayer.core.player.dlna.playback.DlnaPlaybackBridge
import moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager
import moe.ouom.neriplayer.core.player.lifecycle.engine.PlaybackEngineFactory
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.lifecycle.settings.PlayerSettingsObservers
import moe.ouom.neriplayer.core.player.lifecycle.settings.PlayerStartupPreferences
import moe.ouom.neriplayer.core.player.lyrics.FloatingLyricsOverlayManager
import moe.ouom.neriplayer.core.player.lyrics.output.ExternalLyricOutputOwner
import moe.ouom.neriplayer.core.player.persistence.PlaybackStatePersistenceSnapshot
import moe.ouom.neriplayer.core.player.persistence.PlaybackStateWriter
import moe.ouom.neriplayer.core.player.persistence.PlayerStatePersistence
import moe.ouom.neriplayer.core.player.persistence.RestoredPlayerStatePreload
import moe.ouom.neriplayer.core.player.persistence.completeInitialRestoration
import moe.ouom.neriplayer.core.player.persistence.stats.AppPlaybackStatsPendingWrites
import moe.ouom.neriplayer.core.player.playback.AppPlaybackStatsWritePort
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.runtime.persistence.PlaybackStatePersistenceCoordinator
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackProgressOwner
import moe.ouom.neriplayer.core.player.session.PlayerQueueSessionBindings
import moe.ouom.neriplayer.core.player.state.LocalPlaylistsMirror
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.state.PlaybackStatePersistClock
import moe.ouom.neriplayer.core.player.url.refresh.PlaybackUrlRefreshState
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackPreferenceSnapshot
import moe.ouom.neriplayer.data.settings.playback.readPlaybackPreferenceSnapshotCached
import moe.ouom.neriplayer.data.settings.playback.readPlaybackPreferenceSnapshotSync
import moe.ouom.neriplayer.data.settings.storage.CacheSizePolicy
import moe.ouom.neriplayer.lyrics.lyricon.LyriconManager

internal class PlayerInitialization(
    private val engine: PlayerEngineHandles,
    private val runtimeSession: PlayerRuntimeSession,
    private val startupPreferences: PlayerStartupPreferences,
    private val engineFactory: PlaybackEngineFactory,
    private val settingsObservers: PlayerSettingsObservers,
    private val audioEffectsOwner: AudioEffectsOwner,
    private val dlnaPlayback: DlnaPlaybackBridge,
    private val localPlaylists: LocalPlaylistsMirror,
    private val externalLyricOutput: ExternalLyricOutputOwner,
    private val queueStore: PlayerQueueStateStore,
    private val queueSessionBindings: PlayerQueueSessionBindings,
    private val nowPlaying: NowPlayingStateOwner,
    private val statePersistence: PlayerStatePersistence,
    private val statePersistenceCoordinator: PlaybackStatePersistenceCoordinator<PlaybackStatePersistenceSnapshot>,
    private val statePersistenceWriter: PlaybackStateWriter,
    private val statePersistClock: PlaybackStatePersistClock,
    private val playbackProgressOwner: PlaybackProgressOwner,
    private val urlRefresh: PlaybackUrlRefreshState
) {
    fun initializeWithoutPreloadImpl(app: Application) {
        val (preferences, maxCacheSize) = fallbackStartupPreferences(readPlaybackPreferenceSnapshotCached(app)) {
            readPlaybackPreferenceSnapshotSync(app)
        }
        initializeImpl(app, maxCacheSize, preferences)
    }

    fun initializeImpl(
        app: Application,
        maxCacheSize: Long?,
        startupPlaybackPreferences: PlaybackPreferenceSnapshot? = null,
        restorationPreload: RestoredPlayerStatePreload = RestoredPlayerStatePreload.NeedsFallback
    ) {
        if (!engine.beginInitialization()) return
        val effectiveMaxCacheSize = normalizeStartupCacheLimit(maxCacheSize)
        try {
            try {
                prepareInitializationSession(app, effectiveMaxCacheSize)
                startupPreferences.applyInitialPlaybackPreferences(app, startupPlaybackPreferences)
                engineFactory.initializePlaybackEngine(app, effectiveMaxCacheSize)
                settingsObservers.observePlaybackSettings()
                completeInitialization(restorationPreload, effectiveMaxCacheSize)
                settingsObservers.observeCommittedLyricOverrides()
            } catch (error: Throwable) {
                rollbackInitialization(error, effectiveMaxCacheSize)
            }
        } finally {
            finishInitializationAttempt()
        }
    }

    fun ensureInitializedImpl() {
        PlayerMainThreadContract.check("ensureInitialized")
        if (engine.initialized || !engine.isApplicationInitialized() || engine.initializationInProgress) return
        NPLogger.d("NERI-PlayerManager", "ensureInitialized(): lazy initialize with existing application")
        initializeWithoutPreloadImpl(engine.application)
    }

    private fun prepareInitializationSession(app: Application, effectiveMaxCacheSize: Long?) {
        NPLogger.d(
            "NERI-PlayerManager",
            "initialize(): maxCacheSize=$effectiveMaxCacheSize, app=${app.packageName}, stack=[${debugStackHint()}]"
        )
        engine.attachApplication(app)
        PlayerMainThreadContract.enableFor(app)
        PlaybackLoudnessMemory.attach(app)
        DlnaCastManager.ensureInitialized(app)
        DlnaCastManager.bindPlayerHost(
            dlnaPlayback
        )
        localPlaylists.markNotReady()
        FloatingLyricsOverlayManager.initialize(app)
        engine.startWithCacheSize(effectiveMaxCacheSize ?: 0L)

        statePersistenceCoordinator.reopen()
        urlRefresh.cancelInFlight()
        runtimeSession.openScopes(audioEffectsOwner)

        engine.attachStateFiles(app.filesDir)
        statePersistenceWriter.invalidate()
        queueSessionBindings.prepareForNewEngine()
        statePersistClock.reset()
        playbackProgressOwner.resetPersistenceClock()
        AppPlaybackStatsPendingWrites.bind(app)
        AppPlaybackStatsPendingWrites.queue.activate(AppPlaybackStatsWritePort)
        runtimeSession.rebuildScopedOwners()
    }

    private fun completeInitialization(
        restorationPreload: RestoredPlayerStatePreload,
        effectiveMaxCacheSize: Long?
    ) {
        runtimeSession.audioDeviceRouteOwner.register()
        completeInitialRestoration(
            restorationPreload = restorationPreload,
            applySnapshot = { statePersistence.applyRestoredStateSnapshot(it) },
            restoreState = { statePersistence.restoreState() }
        )

        runtimeSession.recreateSleepTimer()

        engine.markInitialized()
        NPLogger.d(
            "NERI-PlayerManager",
            "initialize(): success, cacheSize=$effectiveMaxCacheSize, restoredQueueSize=${queueStore.snapshot().playlist.size}, currentIndex=${queueStore.snapshot().currentIndex}, currentDevice=${initialAudioDeviceDescription()}"
        )
    }

    private fun initialAudioDeviceDescription(): String {
        val device = nowPlaying.currentAudioDevice.value
        if (device == null) return "null:null"
        return "${device.type}:${device.name}"
    }

    private fun rollbackInitialization(e: Throwable, effectiveMaxCacheSize: Long?) {
        statePersistenceCoordinator.close()
        statePersistenceWriter.invalidate()
        urlRefresh.cancelInFlight()
        NPLogger.e(
            "NERI-PlayerManager",
            "initialize(): failed, cacheSize=$effectiveMaxCacheSize, currentPlaylistSize=${queueStore.snapshot().playlist.size}, currentIndex=${queueStore.snapshot().currentIndex}",
            e
        )
        NPLogger.w(
            "NERI-PlayerManager",
            "initialize(): rollback begin, playerInitialized=${engine.isPlayerInitialized()}, cacheInitialized=${engine.isCacheInitialized()}, conditionalFactoryPresent=${engine.conditionalHttpFactory != null}"
        )
        rollbackInitializationStep("unregistered audio device callback", "unregister audio callback") {
            runtimeSession.audioDeviceRouteOwner.release()
            runtimeSession.stopAudioOutputRouteMonitor()
            runtimeSession.stopSystemMixedPlaybackGuard()
            runtimeSession.stopStorageMonitor()
        }
        rollbackInitializationStep("closed conditional http factory", "close conditional factory") {
            engine.closeConditionalHttpFactory()
        }
        engine.detachConditionalHttpFactory()
        rollbackInitializationStep("released player", "release player") {
            engine.releasePlayerAfterFailedInitialization()
        }
        rollbackInitializationStep("released playback effects", "release effects") {
            runtimeSession.playbackSoundOwner.releaseEngine()
        }
        rollbackInitializationStep("released cache", "release cache") { engine.releaseMediaCache() }
        rollbackInitializationStep("cancelled mainScope", "cancel mainScope") { runtimeSession.mainScope.cancel() }
        rollbackInitializationStep("cancelled ioScope", "cancel ioScope") { runtimeSession.ioScope.cancel() }
        rollbackInitializationStep("released lyricon", "release lyricon") { LyriconManager.release() }
        rollbackInitializationStep("released live lyrics", "release live lyrics") { externalLyricOutput.releaseLiveSurfaces() }
        engine.markUninitialized()
    }

    private fun finishInitializationAttempt() {
        if (!engine.initialized) {
            statePersistenceCoordinator.close()
            statePersistenceWriter.invalidate()
            urlRefresh.cancelInFlight()
        }
        engine.endInitializationAttempt()
    }
}

/** 快照缺失时只能拿到默认偏好，其中的缓存上限并非用户设置，按未知返回，不能拿它淘汰用户缓存 */
internal fun fallbackStartupPreferences(
    cached: PlaybackPreferenceSnapshot?,
    readDefault: () -> PlaybackPreferenceSnapshot
): Pair<PlaybackPreferenceSnapshot, Long?> = (cached ?: readDefault()) to cached?.maxCacheSizeBytes

/** null 表示上限未知，保持 null 交给缓存 owner 只读不淘汰 */
internal fun normalizeStartupCacheLimit(bytes: Long?): Long? = bytes?.let(CacheSizePolicy::normalizeCacheSizeBytes)

internal fun initializationIgnoreReason(initialized: Boolean, inProgress: Boolean): String? = when {
    initialized -> "initialize(): ignored because already initialized"
    inProgress -> "initialize(): ignored because initialization is already running"
    else -> null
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
        NPLogger.w("NERI-PlayerManager", "initialize(): rollback $failureMessage failed", error)
    }
}
