package moe.ouom.neriplayer.core.player.dlna.session

import android.annotation.SuppressLint
import android.app.Application
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFallback
import moe.ouom.neriplayer.core.player.dlna.audio.LosslessSourceResolver
import moe.ouom.neriplayer.core.player.dlna.protocol.DlnaProtocolInfo
import moe.ouom.neriplayer.core.player.dlna.protocol.SsdpDiscoveryClient
import moe.ouom.neriplayer.core.player.dlna.protocol.UpnpControlClient
import moe.ouom.neriplayer.core.player.dlna.server.DlnaLanAddressResolver
import moe.ouom.neriplayer.core.player.dlna.server.DlnaMediaServer
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaCastState
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaConnectionStatus
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaDevice
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaDeviceOptions
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaTransportState
import moe.ouom.neriplayer.common.R as CoreCommonR

internal const val DLNA_CAST_LOG_TAG = "NERI-DlnaCast"

internal class DlnaCastController(
    castState: MutableStateFlow<DlnaCastState> = MutableStateFlow(DlnaCastState())
) {
    private val session = DlnaCastSession(castState)
    private val progress = DlnaTransportProgress()
    private val seek = DlnaSeekState()

    val castStateFlow: StateFlow<DlnaCastState> = session.castStateFlow

    @Volatile
    private var initialized = false
    private lateinit var app: Application
    private lateinit var prefsStore: DlnaPreferencesStore
    @SuppressLint("StaticFieldLeak") // 只持有 Application Context，与进程同寿命
    private lateinit var sourceResolver: LosslessSourceResolver
    private lateinit var lockController: DlnaNetworkAndLockController

    private val lanSocketFactory = DelegatingLanSocketFactory {
        if (initialized) lockController.createLanSocketFactory { session.castState.activeDevice?.host } else null
    }
    private val discoveryClient = SsdpDiscoveryClient(lanSocketFactory)
    private val controlClient = UpnpControlClient(lanSocketFactory)
    private val mediaServer = DlnaMediaServer(
        onGenaNotify = { _, values -> handleGenaNotify(values) },
        onLog = { msg -> NPLogger.d(DLNA_CAST_LOG_TAG, msg) }
    )

    private var discoveryJob: Job? = null
    private var connectJob: Job? = null

    @Volatile
    private var activeBoundNetwork: android.net.Network? = null

    private val commands: DlnaRemoteCommands = DlnaRemoteCommands(
        session, progress, seek, controlClient, { lockController }, object : DlnaRemoteCommandPort {
            override fun isCastRunning(): Boolean = tracks.isCastRunning()

            override fun restartCast(song: SongItem, positionMs: Long, connectionGen: Long) =
                tracks.startCast(song, positionMs, autoPlay = true, preassignedGen = null, expectedConnectionGen = connectionGen)

            override fun scheduleNextTrackPrequeue(device: DlnaDevice, connectionGen: Long, trackGen: Long) =
                tracks.scheduleNextTrackPrequeue(device, connectionGen, trackGen)
        },
        DlnaPollNudge(::nudgePolling)
    )
    private val tracks: DlnaTrackCasting = DlnaTrackCasting(
        session, progress, seek, commands, controlClient, mediaServer, { sourceResolver }, { lockController },
        { initialized }, { resId, args -> localized(resId, *args) }, DlnaPollNudge(::nudgePolling),
        PlayerManagerDlnaSessionHostPort
    )
    private val monitor: DlnaTransportMonitor = DlnaTransportMonitor(
        session, progress, seek, tracks, controlClient, mediaServer, { lockController },
        DlnaRendererDisconnectPort(::handleRendererUnreachable)
    )

    fun bindPlayerHost(host: PlayerSyncHost?) = session.bindPlayerHost(host)

    fun castSong(song: SongItem, startPositionMs: Long, autoPlay: Boolean, admit: suspend () -> Boolean = { true }) =
        tracks.castSong(song, startPositionMs, autoPlay, admit)

    fun invalidateQueuedNext() = tracks.invalidateQueuedNext()

    fun onQueueFinishedStop() = tracks.onQueueFinishedStop()

    fun playRemote() = commands.playRemote()

    fun pauseRemote() = commands.pauseRemote()

    fun seekRemote(positionMs: Long) = commands.seekRemote(positionMs)

    fun setRemoteVolume(volume: Int) = commands.setRemoteVolume(volume)

    fun nudgePolling() = monitor.nudgePolling()

    private fun handleGenaNotify(values: Map<String, String>) = monitor.handleGenaNotify(values)

    @Synchronized
    fun ensureInitialized(application: Application) {
        if (initialized) {
            lockController.registerNetworkCallback()
            return
        }
        app = application
        prefsStore = DlnaPreferencesStore(application)
        sourceResolver = LosslessSourceResolver(
            context = application,
            okHttpClient = runCatching { PlayerDependencies.repositories.sharedOkHttpClient }
                .getOrElse { okhttp3.OkHttpClient() },
            biliCookieHeaderProvider = {
                runCatching {
                    PlayerDependencies.repositories.biliCookieRepo.getCookiesOnce()
                        .entries
                        .joinToString("; ") { "${it.key}=${it.value}" }
                }.logFallback(DLNA_CAST_LOG_TAG) { "read Bili login state for casting failed, continue signed out" }.getOrDefault("")
            },
            getLocalizedString = { resId, args -> localized(resId, *args) }
        ).also { resolver ->
            resolver.pinnedPathsProvider = {
                buildSet {
                    tracks.activeStreamPath?.let { path ->
                        mediaServer.getStreamBackingFile(path)?.absolutePath?.let(::add)
                    }
                    tracks.queuedNext?.streamPath?.takeIf { it.isNotBlank() }?.let { path ->
                        mediaServer.getStreamBackingFile(path)?.absolutePath?.let(::add)
                    }
                }
            }
        }
        lockController = DlnaNetworkAndLockController(
            context = application,
            onLanNetworkAvailable = {
                NPLogger.d(DLNA_CAST_LOG_TAG, "LAN network available")
                handleLanAvailable()
            },
            onLanNetworkLost = { lostNetwork ->
                NPLogger.w(DLNA_CAST_LOG_TAG, "LAN network lost during DLNA session")
                handleLanLost(lostNetwork)
            }
        )
        lockController.registerNetworkCallback()
        val savedOptions = prefsStore.loadAllDeviceOptions()
        val manualDevices = prefsStore.loadManualDevices()
        session.updateCastState {
            it.copy(
                initialized = true,
                discoveredDevices = manualDevices,
                deviceOptionsByUdn = savedOptions
            )
        }
        ensureDefaultDeviceOptions(manualDevices)
        initialized = true
    }

    fun isCastingActive(): Boolean = session.castState.isCastingActive

    fun isRemotePlaying(): Boolean {
        val state = session.castState
        if (!state.isCastingActive) return false
        return if (session.rendererMediaConfirmed) {
            resolveRemotePlayingForHandoff(state.transportState, session.desiredRemotePlaying)
        } else {
            session.desiredRemotePlaying
        }
    }

    fun isRemoteBuffering(): Boolean {
        val state = session.castState
        return state.isCastingActive && state.transportState == DlnaTransportState.TRANSITIONING
    }

    fun shouldHoldBackgroundKeepAlive(): Boolean {
        if (!initialized) return false
        val state = session.castState
        if (!state.isCastingActive || (session.userPausedOrStopped && !session.desiredRemotePlaying)) return false
        val nowMono = monotonicBootElapsedMs()
        val playSent = progress.playCommandConfirmedGen == session.trackGeneration
        val elapsedPlayMs = if (playSent && progress.playCommandSentBootMs > 0L) (nowMono - progress.playCommandSentBootMs).coerceAtLeast(0L) else 0L
        val startupGrace = isStartupPauseGraceActive(progress.hasStartedPlayingInGeneration, playSent, elapsedPlayMs)
        if (session.rendererMediaConfirmed && isMidTrackPause(state.transportState, state.remotePositionMs, state.remoteDurationMs, startupGrace, progress.lastPlayingPositionMs, elapsedSinceLastPlayingSampleMs(progress.lastPlayingPositionMs, progress.lastPlayingSampleMonoMs, nowMono), playSent, progress.playCommandStartPosMs, elapsedPlayMs)) return false
        return session.desiredRemotePlaying || state.connectionStatus == DlnaConnectionStatus.CONNECTING ||
            state.transportState == DlnaTransportState.PLAYING || state.transportState == DlnaTransportState.TRANSITIONING
    }

    fun renewCastLocks(forceRenew: Boolean = false) {
        if (!initialized || !isCastingActive()) return
        lockController.acquireCastLocks(forceRenew = forceRenew)
    }

    fun refreshDiscovery() {
        if (!initialized) return
        val previousDiscovery = discoveryJob
        previousDiscovery?.cancel()
        discoveryJob = session.scope.launch {
            // scanOnce 是阻塞调用，cancel 停不下来；等旧扫描结束，免得它在 finally 里释放新扫描持有的 MulticastLock
            previousDiscovery?.join()
            session.updateCastState { it.copy(isDiscovering = true, errorMessage = null) }
            lockController.acquireMulticastLock()
            try {
                val knownForProbe = (session.castState.discoveredDevices + prefsStore.loadManualDevices())
                    .distinctBy { it.udn }
                val found = discoveryClient.scanOnce(knownDevices = knownForProbe) { log ->
                    NPLogger.d(DLNA_CAST_LOG_TAG, log)
                }
                val currentManuals = prefsStore.loadManualDevices()
                val currentManualUdns = currentManuals.mapTo(HashSet()) { it.udn }
                val filteredFound = found.filterNot { it.isManual && it.udn !in currentManualUdns }
                val merged = mergeDiscoveredDevices(currentManuals, filteredFound)
                NPLogger.i(DLNA_CAST_LOG_TAG, "DLNA discovery finished: responded=${found.size}, saved=${currentManuals.size}, listed=${merged.size}")
                ensureDefaultDeviceOptions(merged)
                session.updateCastState { state ->
                    val updatedActive = state.activeDevice?.let { active ->
                        merged.firstOrNull { it.udn == active.udn } ?: active
                    }
                    state.copy(
                        isDiscovering = false,
                        discoveredDevices = merged,
                        activeDevice = updatedActive
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                NPLogger.e(DLNA_CAST_LOG_TAG, "SSDP discovery failed", e)
                session.updateCastState {
                    it.copy(isDiscovering = false, errorMessage = e.message)
                }
            } finally {
                lockController.releaseMulticastLock()
            }
        }
    }

    fun addManualDevice(addressOrUrl: String, onComplete: (Result<DlnaDevice>) -> Unit = {}) {
        if (!initialized) {
            onComplete(Result.failure(IllegalStateException("DlnaCastManager not initialized")))
            return
        }
        session.scope.launch {
            val result = discoveryClient.probeManualDevice(addressOrUrl) { log ->
                NPLogger.d(DLNA_CAST_LOG_TAG, log)
            }
            result.onSuccess { device ->
                prefsStore.saveManualDevice(device)
                ensureDefaultDeviceOptions(listOf(device))
                session.updateCastState { state ->
                    val updated = (state.discoveredDevices.filterNot { it.udn == device.udn } + device)
                    state.copy(discoveredDevices = updated, errorMessage = null)
                }
            }.onFailure { err ->
                NPLogger.w(DLNA_CAST_LOG_TAG, "add DLNA device by address failed", err)
                session.updateCastState { it.copy(errorMessage = err.message) }
            }
            withContext(Dispatchers.Main) {
                onComplete(result)
            }
        }
    }

    fun removeManualDevice(udn: String) {
        if (!initialized) return
        if (session.castState.activeDevice?.udn == udn) {
            switchToLocalPlayback()
        }
        prefsStore.removeManualDevice(udn)
        session.updateCastState { state ->
            state.copy(discoveredDevices = state.discoveredDevices.filterNot { it.udn == udn })
        }
    }

    fun updateDeviceOptions(udn: String, transform: (DlnaDeviceOptions) -> DlnaDeviceOptions) {
        if (!initialized) return
        val current = session.castState.optionsFor(udn)
        val updated = transform(current)
        prefsStore.saveDeviceOptions(udn, updated)
        session.updateCastState { state ->
            state.copy(deviceOptionsByUdn = state.deviceOptionsByUdn + (udn to updated))
        }
        if (session.castState.activeDevice?.udn == udn && isCastingActive()) {
            invalidateQueuedNext()
        }
    }

    fun selectDevice(device: DlnaDevice) {
        if (!initialized) return
        val host = session.playerHost
        host?.castBlockedReason()?.let { reason ->
            NPLogger.w(DLNA_CAST_LOG_TAG, "cast to ${device.friendlyName} blocked: $reason")
            session.updateCastState { it.copy(errorMessage = reason) }
            host.onDlnaCastError(reason)
            return
        }
        val currentSong = host?.currentSong()
        val previousState = session.castState
        val previousDevice = previousState.activeDevice
        val wasPlayingLocal = host?.isLocalPlaying() == true
        val priorHandoff = session.pendingHandoffSnapshot
        val shouldAutoPlay = if (previousDevice != null) {
            if (session.rendererMediaConfirmed) {
                resolveRemotePlayingForHandoff(previousState.transportState, session.desiredRemotePlaying)
            } else {
                priorHandoff?.wasPlaying ?: session.desiredRemotePlaying
            }
        } else {
            wasPlayingLocal
        }
        val resumePosMs = if (previousDevice != null) {
            if (session.rendererMediaConfirmed) {
                previousState.remotePositionMs
            } else {
                seek.pendingTrackSeekMs ?: priorHandoff?.positionMs ?: previousState.remotePositionMs
            }
        } else {
            host?.currentPositionMs() ?: 0L
        }

        NPLogger.i(
            DLNA_CAST_LOG_TAG,
            "connect renderer: device=${device.friendlyName}/${device.modelName}, previous=${previousDevice?.friendlyName}, " +
                "song=${currentSong?.id}, positionMs=$resumePosMs, autoPlay=$shouldAutoPlay"
        )
        // Capture handoff snapshot BEFORE pausing local player so canceling mid-connect restores exact state
        session.saveHandoffSnapshot(if (previousDevice == null || !session.rendererMediaConfirmed) {
            priorHandoff ?: LocalHandoffSnapshot(positionMs = resumePosMs, wasPlaying = shouldAutoPlay)
        } else {
            LocalHandoffSnapshot(positionMs = resumePosMs, wasPlaying = shouldAutoPlay)
        })
        session.markRendererMediaConfirmed(false)

        connectJob?.cancel()
        tracks.cancelCast()
        tracks.cancelNextPrequeue()
        monitor.cancelPolling()

        val connectionGen: Long
        val initialTrackGen: Long
        val prevSid: String?
        val prevEventSubUrl: String?
        val prevStreamPath: String?
        val prevQueued: QueuedNextTrack?
        synchronized(session.sessionStateLock) {
            connectionGen = session.nextConnectionGeneration()
            initialTrackGen = session.nextTrackGeneration()
            tracks.advanceQueueRevision()
            session.updateDesiredRemotePlaying(shouldAutoPlay)
            session.markUserPausedOrStopped(!shouldAutoPlay)
            progress.markTrackUriLoaded(-1L)
            progress.clearPlayCommand()
            seek.clearPendingTrackSeek()
            seek.clearLatestRequest()
            seek.deferPausedSeek(null)
            progress.clearLastPlayingSample()
            session.deferConnectCast(currentSong?.let {
                PendingCastRequest(
                    song = it,
                    startPositionMs = resumePosMs,
                    autoPlay = shouldAutoPlay,
                    trackGen = initialTrackGen
                )
            })

            prevSid = monitor.activeGenaSid
            prevEventSubUrl = monitor.activeGenaEventSubUrl
            prevStreamPath = tracks.activeStreamPath
            prevQueued = tracks.queuedNext
            monitor.clearGenaSubscription()
            tracks.forgetSessionStreams()

            session.updateCastState {
                it.copy(
                    activeDevice = device,
                    connectionStatus = DlnaConnectionStatus.CONNECTING,
                    transportState = DlnaTransportState.TRANSITIONING,
                    currentGenerationId = initialTrackGen,
                    currentSnapshot = null,
                    qualityReport = null,
                    remotePositionMs = resumePosMs.coerceAtLeast(0L),
                    errorMessage = null,
                    statusMessage = localized(CoreCommonR.string.dlna_status_connecting_device, device.friendlyName)
                )
            }
        }
        lockController.acquireCastLocks(forceRenew = true)

        // Silence local ExoPlayer AFTER arming isCastingActive() so stale ExoPlayer callbacks are ignored
        // and active playback intent stays intact if the user immediately locks the screen.
        host?.onSwitchToDlnaPauseLocal(willAutoPlay = shouldAutoPlay && currentSong != null)
        mediaServer.clearGenaSubscriptions()
        mediaServer.unregisterStream(prevStreamPath)
        mediaServer.unregisterStream(prevQueued?.streamPath)

        connectJob = session.scope.launch {
            connectToDevice(device, previousDevice, connectionGen, prevSid, prevEventSubUrl)
        }
    }

    private suspend fun connectToDevice(
        device: DlnaDevice,
        previousDevice: DlnaDevice?,
        connectionGen: Long,
        prevSid: String?,
        prevEventSubUrl: String?
    ) {
        try {
            if (previousDevice != null && previousDevice.udn != device.udn) {
                if (!prevSid.isNullOrBlank() && !prevEventSubUrl.isNullOrBlank()) {
                    runCatching { controlClient.unsubscribeGena(prevEventSubUrl, prevSid) }
                }
                runCatching { controlClient.stop(previousDevice) }
            }
            if (connectionGen != session.connectionGeneration) return

            mediaServer.start()
            if (connectionGen != session.connectionGeneration) return
            lockController.acquireCastLocks()

            val refreshedDevice = discoveryClient.fetchDeviceDescription(
                locationUrl = device.location,
                fallbackUdn = device.udn,
                isManual = device.isManual
            ) ?: device
            if (connectionGen != session.connectionGeneration) return

            val sinkProtocolInfo = controlClient.getProtocolInfo(refreshedDevice)
                .logFallback(DLNA_CAST_LOG_TAG) { "renderer protocol info unavailable, assume default formats" }.getOrDefault("")
            if (connectionGen != session.connectionGeneration) return

            val connectedDevice = refreshedDevice.copy(
                sinkProtocolInfo = sinkProtocolInfo,
                supportsFlac = DlnaProtocolInfo.supportsFlac(sinkProtocolInfo),
                supportsWav = DlnaProtocolInfo.supportsWav(sinkProtocolInfo),
                online = true
            )

            // Read initial remote volume safely; NEVER auto-set to max!
            val volumeResult = controlClient.getVolume(connectedDevice)
            if (connectionGen != session.connectionGeneration) return
            val initialVolume = volumeResult.getOrNull()
            val volumeSupported = volumeResult.isSuccess && connectedDevice.renderingControlUrl.isNotBlank()

            val genaCallbackPath = "/dlna/event/avtransport/${java.util.UUID.randomUUID().toString().replace("-", "")}"
            synchronized(session.sessionStateLock) {
                if (connectionGen != session.connectionGeneration) return
                mediaServer.allowedPeerHost = connectedDevice.host
                mediaServer.expectedGenaCallbackPath = genaCallbackPath
                activeBoundNetwork = lockController.resolveLanNetworkForHost(connectedDevice.host)
            }

            monitor.subscribeGenaIfAvailable(connectedDevice, connectionGen, genaCallbackPath)

            val requestToCast: PendingCastRequest?
            val autoPlayOnConnect: Boolean
            synchronized(session.sessionStateLock) {
                if (connectionGen != session.connectionGeneration ||
                    session.castState.activeDevice?.udn != connectedDevice.udn
                ) {
                    return
                }
                session.updateCastState { state ->
                    val list = state.discoveredDevices.map {
                        if (it.udn == connectedDevice.udn) connectedDevice else it
                    }
                    state.copy(
                        activeDevice = connectedDevice,
                        discoveredDevices = list,
                        connectionStatus = DlnaConnectionStatus.CONNECTED,
                        remoteVolume = initialVolume,
                        volumeSupported = volumeSupported,
                        statusMessage = localized(CoreCommonR.string.dlna_status_connected_device, connectedDevice.friendlyName),
                        errorMessage = null
                    )
                }
                requestToCast = session.pendingConnectCastRequest
                session.deferConnectCast(null)
                autoPlayOnConnect = session.desiredRemotePlaying
            }

            NPLogger.i(
                DLNA_CAST_LOG_TAG,
                "renderer connected: device=${connectedDevice.friendlyName}, flac=${connectedDevice.supportsFlac}, wav=${connectedDevice.supportsWav}, volume=$initialVolume, pendingSong=${requestToCast?.song?.id}"
            )
            monitor.startPollingLoop(connectedDevice, connectionGen)

            if (requestToCast != null &&
                connectionGen == session.connectionGeneration &&
                requestToCast.trackGen == session.trackGeneration
            ) {
                tracks.startCast(
                    song = requestToCast.song,
                    startPositionMs = requestToCast.startPositionMs,
                    autoPlay = autoPlayOnConnect,
                    preassignedGen = requestToCast.trackGen,
                    expectedConnectionGen = connectionGen,
                    admit = requestToCast.admit
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            NPLogger.e(DLNA_CAST_LOG_TAG, "connect renderer failed: device=${device.friendlyName}", e)
            var shouldCleanup = false
            var failedHandoff: LocalHandoffSnapshot? = null
            synchronized(session.sessionStateLock) {
                if (connectionGen == session.connectionGeneration) {
                    failedHandoff = session.pendingHandoffSnapshot
                    session.saveHandoffSnapshot(null)
                    session.updateDesiredRemotePlaying(false)
                    session.deferConnectCast(null)
                    mediaServer.allowedPeerHost = null
                    shouldCleanup = true
                    session.updateCastState {
                        it.copy(
                            activeDevice = null,
                            connectionStatus = DlnaConnectionStatus.ERROR,
                            transportState = DlnaTransportState.UNKNOWN,
                            statusMessage = null,
                            errorMessage = e.message ?: "DLNA connection failed"
                        )
                    }
                }
            }
            if (shouldCleanup) {
                lockController.releaseCastLocks()
                mediaServer.clearGenaSubscriptions()
                // 连接前已暂停本地并把播放状态置为 true，失败时要恢复本地队列，否则 UI 显示播放中却无声
                failedHandoff?.let { session.playerHost?.onSwitchBackToLocal(it.positionMs.coerceAtLeast(0L), wasPlaying = false) }
            }
        }
    }

    fun switchToLocalPlayback(resumeLocalPlayback: Boolean = true, forceLocalPaused: Boolean = false) {
        val state = session.castState
        val active = state.activeDevice
        val handoff = session.pendingHandoffSnapshot
        val confirmed = session.rendererMediaConfirmed
        val resumePlaying = !forceLocalPaused && if (confirmed) {
            resolveRemotePlayingForHandoff(state.transportState, session.desiredRemotePlaying)
        } else {
            handoff?.wasPlaying ?: session.desiredRemotePlaying
        }
        val resumePosMs = if (confirmed) {
            state.remotePositionMs
        } else {
            seek.pendingTrackSeekMs ?: handoff?.positionMs ?: state.remotePositionMs
        }

        NPLogger.i(
            DLNA_CAST_LOG_TAG,
            "leave renderer: device=${active?.friendlyName}, mediaConfirmed=$confirmed, positionMs=$resumePosMs, " +
                "resumeLocal=$resumeLocalPlayback, keepPlaying=$resumePlaying"
        )
        connectJob?.cancel()
        tracks.cancelCast()
        tracks.cancelNextPrequeue()
        monitor.cancelPolling()
        val retiredTrackGen: Long
        val oldStreamPath: String?
        val oldQueued: QueuedNextTrack?
        val oldSid: String?
        val oldEventSubUrl: String?
        synchronized(session.sessionStateLock) {
            session.nextConnectionGeneration()
            retiredTrackGen = session.nextTrackGeneration()
            tracks.advanceQueueRevision()
            session.saveHandoffSnapshot(null)
            session.markRendererMediaConfirmed(false)
            session.deferConnectCast(null)
            progress.markTrackUriLoaded(-1L)
            progress.clearPlayCommand()
            seek.clearPendingTrackSeek()
            seek.clearLatestRequest()
            session.markUserPausedOrStopped(true)
            session.updateDesiredRemotePlaying(false)
            seek.deferPausedSeek(null)
            commands.clearPendingVolume()
            progress.clearLastPlayingSample()

            oldStreamPath = tracks.activeStreamPath
            oldQueued = tracks.queuedNext
            oldSid = monitor.activeGenaSid
            oldEventSubUrl = monitor.activeGenaEventSubUrl
            tracks.forgetSessionStreams()
            monitor.clearGenaSubscription()
            activeBoundNetwork = null
            mediaServer.allowedPeerHost = null

            session.updateCastState {
                it.copy(
                    activeDevice = null,
                    connectionStatus = DlnaConnectionStatus.DISCONNECTED,
                    transportState = DlnaTransportState.UNKNOWN,
                    remoteVolume = null,
                    volumeSupported = false,
                    currentSnapshot = null,
                    qualityReport = null,
                    statusMessage = null,
                    errorMessage = null,
                    currentGenerationId = retiredTrackGen
                )
            }
        }
        mediaServer.clearGenaSubscriptions()
        mediaServer.unregisterStream(oldStreamPath)
        mediaServer.unregisterStream(oldQueued?.streamPath)
        mediaServer.stop()

        if (active != null) {
            session.scope.launch {
                if (!oldSid.isNullOrBlank() && !oldEventSubUrl.isNullOrBlank()) {
                    runCatching { controlClient.unsubscribeGena(oldEventSubUrl, oldSid) }
                }
                runCatching { controlClient.stop(active) }
            }
        }
        lockController.releaseCastLocks()

        if (resumeLocalPlayback && active != null) {
            session.playerHost?.onSwitchBackToLocal(resumePosMs.coerceAtLeast(0L), resumePlaying)
        }
    }

    fun disableStrictLosslessAndRetryCurrent(
        expectedDeviceUdn: String? = null,
        expectedSongKey: String? = null
    ) {
        val state = session.castState
        val active = state.activeDevice ?: return
        if (expectedDeviceUdn != null && active.udn != expectedDeviceUdn) return
        val report = state.qualityReport
        if (expectedSongKey != null && report?.songKey != expectedSongKey) return
        val song = session.playerHost?.currentSong() ?: return
        if (expectedSongKey != null && song.stableKey() != expectedSongKey) return
        updateDeviceOptions(active.udn) { it.copy(strictLosslessMode = false) }
        val resumeMs = state.remotePositionMs.takeIf { it > 0L } ?: (session.playerHost?.currentPositionMs() ?: 0L)
        castSong(song = song, startPositionMs = resumeMs, autoPlay = true)
    }

    fun release() {
        if (!initialized) return
        discoveryJob?.cancel()
        connectJob?.cancel()
        tracks.cancelCast()
        tracks.cancelNextPrequeue()
        monitor.cancelPolling()
        switchToLocalPlayback(resumeLocalPlayback = false)
        mediaServer.stop()
        lockController.releaseAll()
    }

    private fun handleLanAvailable() {
        if (session.castState.isDiscovering) refreshDiscovery()
        val active = session.castState.activeDevice ?: return
        activeBoundNetwork = lockController.resolveLanNetworkForHost(active.host)
        if (session.castState.connectionStatus == DlnaConnectionStatus.ERROR) {
            session.updateCastState { it.copy(connectionStatus = DlnaConnectionStatus.CONNECTED, errorMessage = null) }
        }
        nudgePolling()
    }

    private suspend fun handleRendererUnreachable(device: DlnaDevice, connectionGen: Long) {
        NPLogger.w(DLNA_CAST_LOG_TAG, "Renderer unreachable, ending cast session: ${device.friendlyName}")
        withContext(Dispatchers.Main) {
            if (connectionGen != session.connectionGeneration) return@withContext
            // 切回本机但保持暂停，避免设备掉线后手机外放突然出声
            switchToLocalPlayback(resumeLocalPlayback = true, forceLocalPaused = true)
            session.playerHost?.onDlnaCastError(localized(CoreCommonR.string.dlna_err_renderer_unreachable, device.friendlyName))
        }
    }

    private fun handleLanLost(lostNetwork: android.net.Network?) {
        val state = session.castState
        if (!state.isCastingActive) return
        val bound = activeBoundNetwork
        if (lostNetwork != null && bound != null && lostNetwork != bound) return
        val activeHost = state.activeDevice?.host?.takeIf { it.isNotBlank() }
        if (lostNetwork != null && activeHost != null &&
            DlnaLanAddressResolver.resolveLanIpv4ForTarget(activeHost) != null
        ) {
            activeBoundNetwork = lockController.resolveLanNetworkForHost(activeHost)
            return
        }
        val msg = localized(CoreCommonR.string.dlna_err_lan_lost)
        session.updateCastState { it.copy(connectionStatus = DlnaConnectionStatus.ERROR, errorMessage = msg) }
        session.playerHost?.onDlnaCastError(msg)
    }

    private fun localized(resId: Int, vararg args: Any): String {
        if (!initialized) return ""
        val context = LanguageManager.applyLanguage(app)
        return if (args.isEmpty()) context.getString(resId) else context.getString(resId, *args)
    }

    private fun ensureDefaultDeviceOptions(devices: List<DlnaDevice>) {
        val additions = collectMissingDeviceOptions(devices, session.castState.deviceOptionsByUdn.keys, prefsStore)
        if (additions.isNotEmpty()) session.updateCastState { it.copy(deviceOptionsByUdn = it.deviceOptionsByUdn + additions) }
    }
}
