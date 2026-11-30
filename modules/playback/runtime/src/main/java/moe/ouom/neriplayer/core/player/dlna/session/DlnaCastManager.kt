package moe.ouom.neriplayer.core.player.dlna.session

import android.annotation.SuppressLint
import android.app.Application
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.dlna.audio.LosslessSourceResolver
import moe.ouom.neriplayer.core.player.dlna.protocol.DidlLiteBuilder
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
import java.util.concurrent.atomic.AtomicLong

/**
 * Integrated lossless DLNA casting controller for NeriPlayer (targeting Shanling EM7
 * and standard UPnP AVTransport/RenderingControl renderers).
 */
object DlnaCastManager {

    private const val TAG = "NERI-DlnaCast"

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val _castStateFlow = MutableStateFlow(DlnaCastState())
    val castStateFlow: StateFlow<DlnaCastState> = _castStateFlow

    // Separate device-connection generation from per-track cast generation
    private val connectionGenerationCounter = AtomicLong(0L)
    private val trackGenerationCounter = AtomicLong(0L)

    @Volatile
    private var initialized = false
    private lateinit var app: Application
    private lateinit var prefsStore: DlnaPreferencesStore
    @SuppressLint("StaticFieldLeak") // 只持有 Application Context，与进程同寿命
    private lateinit var sourceResolver: LosslessSourceResolver
    private lateinit var lockController: DlnaNetworkAndLockController

    private val lanSocketFactory = DelegatingLanSocketFactory {
        if (initialized) lockController.createLanSocketFactory { _castStateFlow.value.activeDevice?.host } else null
    }
    private val discoveryClient = SsdpDiscoveryClient(lanSocketFactory)
    private val controlClient = UpnpControlClient(lanSocketFactory)
    private val mediaServer = DlnaMediaServer(
        onGenaNotify = { _, values -> handleGenaNotify(values) },
        onLog = { msg -> NPLogger.d(TAG, msg) }
    )

    private var discoveryJob: Job? = null
    private var connectJob: Job? = null
    private var castJob: Job? = null
    private var nextPrequeueJob: Job? = null
    private val prequeueGate = DlnaPrequeueGate()
    private val rendererReachability = DlnaRendererReachability()
    private val genaRenewal = DlnaGenaRenewalScheduler(scope, controlClient::renewGena) { NPLogger.w(TAG, "GENA renew failed: ${it.message}") }
    private var pollJob: Job? = null
    private var activeGenaSid: String? = null
    private var activeGenaEventSubUrl: String? = null
    private var activeStreamPath: String? = null
    private val queueRevisionCounter = AtomicLong(0L)
    private val seekSequenceCounter = AtomicLong(0L)
    private val sessionStateLock = Any()
    private val nextUriMutex = Mutex()
    private val transportMutex = Mutex()
    private val volumeMutex = Mutex()

    @Volatile
    private var desiredRemotePlaying = true
    @Volatile
    private var pendingHandoffSnapshot: LocalHandoffSnapshot? = null
    @Volatile
    private var rendererMediaConfirmed = false
    @Volatile
    private var pendingConnectCastRequest: PendingCastRequest? = null
    @Volatile
    private var currentTrackUriLoadedGen = -1L
    @Volatile
    private var pendingTrackSeekMs: Long? = null
    @Volatile
    private var pendingTrackSeekGen = -1L
    @Volatile
    private var latestRequestedSeekMs: Long? = null
    @Volatile
    private var latestRequestedSeekGen = -1L
    @Volatile
    private var pendingPausedSeekMs: Long? = null
    @Volatile
    private var pendingVolumeCommand: PendingVolumeCommand? = null
    @Volatile
    private var activeBoundNetwork: android.net.Network? = null

    @Volatile
    private var queuedNext: QueuedNextTrack? = null

    @Volatile
    private var userPausedOrStopped = false
    @Volatile
    private var lastUserPauseAtMs = 0L
    @Volatile
    private var hasStartedPlayingInGeneration = false
    @Volatile
    private var consecutiveStoppedPolls = 0
    @Volatile
    private var consecutiveEndPausedPolls = 0
    @Volatile
    private var lastPlayingSampleMonoMs = 0L
    @Volatile
    private var lastPlayingPositionMs = 0L
    @Volatile
    private var playCommandConfirmedGen = -1L
    @Volatile
    private var playCommandSentBootMs = 0L
    @Volatile
    private var playCommandStartPosMs = 0L
    @Volatile
    private var lastObservedTransportState = DlnaTransportState.UNKNOWN
    private val pollNudgeChannel = Channel<Unit>(Channel.CONFLATED)

    @Volatile
    internal var playerHost: PlayerSyncHost? = null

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
                }.getOrDefault("")
            },
            getLocalizedString = { resId, args -> localized(resId, *args) }
        ).also { resolver ->
            resolver.pinnedPathsProvider = {
                buildSet {
                    activeStreamPath?.let { path ->
                        mediaServer.getStreamBackingFile(path)?.absolutePath?.let(::add)
                    }
                    queuedNext?.streamPath?.takeIf { it.isNotBlank() }?.let { path ->
                        mediaServer.getStreamBackingFile(path)?.absolutePath?.let(::add)
                    }
                }
            }
        }
        lockController = DlnaNetworkAndLockController(
            context = application,
            onLanNetworkAvailable = {
                NPLogger.d(TAG, "LAN network available")
                handleLanAvailable()
            },
            onLanNetworkLost = { lostNetwork ->
                NPLogger.w(TAG, "LAN network lost during DLNA session")
                handleLanLost(lostNetwork)
            }
        )
        lockController.registerNetworkCallback()
        val savedOptions = prefsStore.loadAllDeviceOptions()
        val manualDevices = prefsStore.loadManualDevices()
        _castStateFlow.update {
            it.copy(
                initialized = true,
                discoveredDevices = manualDevices,
                deviceOptionsByUdn = savedOptions
            )
        }
        ensureDefaultDeviceOptions(manualDevices)
        initialized = true
    }

    fun isCastingActive(): Boolean = _castStateFlow.value.isCastingActive

    fun isRemotePlaying(): Boolean {
        val state = _castStateFlow.value
        if (!state.isCastingActive) return false
        return if (rendererMediaConfirmed) {
            resolveRemotePlayingForHandoff(state.transportState, desiredRemotePlaying)
        } else {
            desiredRemotePlaying
        }
    }

    fun isRemoteBuffering(): Boolean {
        val state = _castStateFlow.value
        return state.isCastingActive && state.transportState == DlnaTransportState.TRANSITIONING
    }

    fun shouldHoldBackgroundKeepAlive(): Boolean {
        if (!initialized) return false
        val state = _castStateFlow.value
        if (!state.isCastingActive || (userPausedOrStopped && !desiredRemotePlaying)) return false
        val nowMono = monotonicBootElapsedMs()
        val playSent = playCommandConfirmedGen == trackGenerationCounter.get()
        val elapsedPlayMs = if (playSent && playCommandSentBootMs > 0L) (nowMono - playCommandSentBootMs).coerceAtLeast(0L) else 0L
        val startupGrace = isStartupPauseGraceActive(hasStartedPlayingInGeneration, playSent, elapsedPlayMs)
        if (rendererMediaConfirmed && isMidTrackPause(state.transportState, state.remotePositionMs, state.remoteDurationMs, startupGrace, lastPlayingPositionMs, elapsedSinceLastPlayingSampleMs(lastPlayingPositionMs, lastPlayingSampleMonoMs, nowMono), playSent, playCommandStartPosMs, elapsedPlayMs)) return false
        return desiredRemotePlaying || state.connectionStatus == DlnaConnectionStatus.CONNECTING ||
            state.transportState == DlnaTransportState.PLAYING || state.transportState == DlnaTransportState.TRANSITIONING
    }

    fun renewCastLocks(forceRenew: Boolean = false) {
        if (!initialized || !isCastingActive()) return
        lockController.acquireCastLocks(forceRenew = forceRenew)
    }

    fun nudgePolling() {
        pollNudgeChannel.trySend(Unit)
    }

    fun refreshDiscovery() {
        if (!initialized) return
        val previousDiscovery = discoveryJob
        previousDiscovery?.cancel()
        discoveryJob = scope.launch {
            // scanOnce 是阻塞调用，cancel 停不下来；等旧扫描结束，免得它在 finally 里释放新扫描持有的 MulticastLock
            previousDiscovery?.join()
            _castStateFlow.update { it.copy(isDiscovering = true, errorMessage = null) }
            lockController.acquireMulticastLock()
            try {
                val knownForProbe = (_castStateFlow.value.discoveredDevices + prefsStore.loadManualDevices())
                    .distinctBy { it.udn }
                val found = discoveryClient.scanOnce(knownDevices = knownForProbe) { log ->
                    NPLogger.d(TAG, log)
                }
                val currentManuals = prefsStore.loadManualDevices()
                val currentManualUdns = currentManuals.mapTo(HashSet()) { it.udn }
                val filteredFound = found.filterNot { it.isManual && it.udn !in currentManualUdns }
                val merged = mergeDiscoveredDevices(currentManuals, filteredFound)
                ensureDefaultDeviceOptions(merged)
                _castStateFlow.update { state ->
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
                NPLogger.e(TAG, "SSDP discovery failed", e)
                _castStateFlow.update {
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
        scope.launch {
            val result = discoveryClient.probeManualDevice(addressOrUrl) { log ->
                NPLogger.d(TAG, log)
            }
            result.onSuccess { device ->
                prefsStore.saveManualDevice(device)
                ensureDefaultDeviceOptions(listOf(device))
                _castStateFlow.update { state ->
                    val updated = (state.discoveredDevices.filterNot { it.udn == device.udn } + device)
                    state.copy(discoveredDevices = updated, errorMessage = null)
                }
            }.onFailure { err ->
                _castStateFlow.update { it.copy(errorMessage = err.message) }
            }
            withContext(Dispatchers.Main) {
                onComplete(result)
            }
        }
    }

    fun removeManualDevice(udn: String) {
        if (!initialized) return
        if (_castStateFlow.value.activeDevice?.udn == udn) {
            switchToLocalPlayback()
        }
        prefsStore.removeManualDevice(udn)
        _castStateFlow.update { state ->
            state.copy(discoveredDevices = state.discoveredDevices.filterNot { it.udn == udn })
        }
    }

    fun updateDeviceOptions(udn: String, transform: (DlnaDeviceOptions) -> DlnaDeviceOptions) {
        if (!initialized) return
        val current = _castStateFlow.value.optionsFor(udn)
        val updated = transform(current)
        prefsStore.saveDeviceOptions(udn, updated)
        _castStateFlow.update { state ->
            state.copy(deviceOptionsByUdn = state.deviceOptionsByUdn + (udn to updated))
        }
        if (_castStateFlow.value.activeDevice?.udn == udn && isCastingActive()) {
            invalidateQueuedNext()
        }
    }

    fun selectDevice(device: DlnaDevice) {
        if (!initialized) return
        val host = playerHost
        host?.castBlockedReason()?.let { reason -> _castStateFlow.update { it.copy(errorMessage = reason) }; host.onDlnaCastError(reason); return }
        val currentSong = host?.currentSong()
        val previousState = _castStateFlow.value
        val previousDevice = previousState.activeDevice
        val wasPlayingLocal = host?.isLocalPlaying() == true
        val priorHandoff = pendingHandoffSnapshot
        val shouldAutoPlay = if (previousDevice != null) {
            if (rendererMediaConfirmed) {
                resolveRemotePlayingForHandoff(previousState.transportState, desiredRemotePlaying)
            } else {
                priorHandoff?.wasPlaying ?: desiredRemotePlaying
            }
        } else {
            wasPlayingLocal
        }
        val resumePosMs = if (previousDevice != null) {
            if (rendererMediaConfirmed) {
                previousState.remotePositionMs
            } else {
                pendingTrackSeekMs ?: priorHandoff?.positionMs ?: previousState.remotePositionMs
            }
        } else {
            host?.currentPositionMs() ?: 0L
        }

        // Capture handoff snapshot BEFORE pausing local player so canceling mid-connect restores exact state
        pendingHandoffSnapshot = if (previousDevice == null || !rendererMediaConfirmed) {
            priorHandoff ?: LocalHandoffSnapshot(positionMs = resumePosMs, wasPlaying = shouldAutoPlay)
        } else {
            LocalHandoffSnapshot(positionMs = resumePosMs, wasPlaying = shouldAutoPlay)
        }
        rendererMediaConfirmed = false

        connectJob?.cancel()
        castJob?.cancel()
        nextPrequeueJob?.cancel()
        pollJob?.cancel()

        val connectionGen: Long
        val initialTrackGen: Long
        val prevSid: String?
        val prevEventSubUrl: String?
        val prevStreamPath: String?
        val prevQueued: QueuedNextTrack?
        synchronized(sessionStateLock) {
            connectionGen = connectionGenerationCounter.incrementAndGet()
            initialTrackGen = trackGenerationCounter.incrementAndGet()
            queueRevisionCounter.incrementAndGet()
            desiredRemotePlaying = shouldAutoPlay
            userPausedOrStopped = !shouldAutoPlay
            currentTrackUriLoadedGen = -1L
            playCommandConfirmedGen = -1L
            playCommandSentBootMs = 0L
            playCommandStartPosMs = 0L
            pendingTrackSeekMs = null
            pendingTrackSeekGen = -1L
            latestRequestedSeekMs = null
            latestRequestedSeekGen = -1L
            pendingPausedSeekMs = null
            lastPlayingPositionMs = 0L
            lastPlayingSampleMonoMs = 0L
            pendingConnectCastRequest = currentSong?.let {
                PendingCastRequest(
                    song = it,
                    startPositionMs = resumePosMs,
                    autoPlay = shouldAutoPlay,
                    trackGen = initialTrackGen
                )
            }

            prevSid = activeGenaSid
            prevEventSubUrl = activeGenaEventSubUrl
            prevStreamPath = activeStreamPath
            prevQueued = queuedNext
            activeGenaSid = null
            activeGenaEventSubUrl = null
            genaRenewal.cancel()
            activeStreamPath = null
            queuedNext = null

            _castStateFlow.update {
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

        connectJob = scope.launch {
            try {
                if (previousDevice != null && previousDevice.udn != device.udn) {
                    if (!prevSid.isNullOrBlank() && !prevEventSubUrl.isNullOrBlank()) {
                        runCatching { controlClient.unsubscribeGena(prevEventSubUrl, prevSid) }
                    }
                    runCatching { controlClient.stop(previousDevice) }
                }
                if (connectionGen != connectionGenerationCounter.get()) return@launch

                mediaServer.start()
                if (connectionGen != connectionGenerationCounter.get()) return@launch
                lockController.acquireCastLocks()

                val refreshedDevice = discoveryClient.fetchDeviceDescription(
                    locationUrl = device.location,
                    fallbackUdn = device.udn,
                    isManual = device.isManual
                ) ?: device
                if (connectionGen != connectionGenerationCounter.get()) return@launch

                val sinkProtocolInfo = controlClient.getProtocolInfo(refreshedDevice).getOrDefault("")
                if (connectionGen != connectionGenerationCounter.get()) return@launch

                val connectedDevice = refreshedDevice.copy(
                    sinkProtocolInfo = sinkProtocolInfo,
                    supportsFlac = DlnaProtocolInfo.supportsFlac(sinkProtocolInfo),
                    supportsWav = DlnaProtocolInfo.supportsWav(sinkProtocolInfo),
                    online = true
                )

                // Read initial remote volume safely; NEVER auto-set to max!
                val volumeResult = controlClient.getVolume(connectedDevice)
                if (connectionGen != connectionGenerationCounter.get()) return@launch
                val initialVolume = volumeResult.getOrNull()
                val volumeSupported = volumeResult.isSuccess && connectedDevice.renderingControlUrl.isNotBlank()

                val genaCallbackPath = "/dlna/event/avtransport/${java.util.UUID.randomUUID().toString().replace("-", "")}"
                synchronized(sessionStateLock) {
                    if (connectionGen != connectionGenerationCounter.get()) return@launch
                    mediaServer.allowedPeerHost = connectedDevice.host
                    mediaServer.expectedGenaCallbackPath = genaCallbackPath
                    activeBoundNetwork = lockController.resolveLanNetworkForHost(connectedDevice.host)
                }

                subscribeGenaIfAvailable(connectedDevice, connectionGen, genaCallbackPath)

                val requestToCast: PendingCastRequest?
                val autoPlayOnConnect: Boolean
                synchronized(sessionStateLock) {
                    if (connectionGen != connectionGenerationCounter.get() ||
                        _castStateFlow.value.activeDevice?.udn != connectedDevice.udn
                    ) {
                        return@launch
                    }
                    _castStateFlow.update { state ->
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
                    requestToCast = pendingConnectCastRequest
                    pendingConnectCastRequest = null
                    autoPlayOnConnect = desiredRemotePlaying
                }

                startPollingLoop(connectedDevice, connectionGen)

                if (requestToCast != null &&
                    connectionGen == connectionGenerationCounter.get() &&
                    requestToCast.trackGen == trackGenerationCounter.get()
                ) {
                    castJob = scope.launch {
                        castSongInternal(
                            song = requestToCast.song,
                            startPositionMs = requestToCast.startPositionMs,
                            autoPlay = autoPlayOnConnect,
                            preassignedGen = requestToCast.trackGen,
                            expectedConnectionGen = connectionGen
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                NPLogger.e(TAG, "selectDevice failed", e)
                var shouldCleanup = false
                var failedHandoff: LocalHandoffSnapshot? = null
                synchronized(sessionStateLock) {
                    if (connectionGen == connectionGenerationCounter.get()) {
                        failedHandoff = pendingHandoffSnapshot
                        pendingHandoffSnapshot = null
                        desiredRemotePlaying = false
                        pendingConnectCastRequest = null
                        mediaServer.allowedPeerHost = null
                        shouldCleanup = true
                        _castStateFlow.update {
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
                    failedHandoff?.let { playerHost?.onSwitchBackToLocal(it.positionMs.coerceAtLeast(0L), wasPlaying = false) }
                }
            }
        }
    }

    fun switchToLocalPlayback(resumeLocalPlayback: Boolean = true, forceLocalPaused: Boolean = false) {
        val state = _castStateFlow.value
        val active = state.activeDevice
        val handoff = pendingHandoffSnapshot
        val confirmed = rendererMediaConfirmed
        val resumePlaying = !forceLocalPaused && if (confirmed) {
            resolveRemotePlayingForHandoff(state.transportState, desiredRemotePlaying)
        } else {
            handoff?.wasPlaying ?: desiredRemotePlaying
        }
        val resumePosMs = if (confirmed) {
            state.remotePositionMs
        } else {
            pendingTrackSeekMs ?: handoff?.positionMs ?: state.remotePositionMs
        }

        connectJob?.cancel()
        castJob?.cancel()
        nextPrequeueJob?.cancel()
        pollJob?.cancel()
        val retiredTrackGen: Long
        val oldStreamPath: String?
        val oldQueued: QueuedNextTrack?
        val oldSid: String?
        val oldEventSubUrl: String?
        synchronized(sessionStateLock) {
            connectionGenerationCounter.incrementAndGet()
            retiredTrackGen = trackGenerationCounter.incrementAndGet()
            queueRevisionCounter.incrementAndGet()
            pendingHandoffSnapshot = null
            rendererMediaConfirmed = false
            pendingConnectCastRequest = null
            currentTrackUriLoadedGen = -1L
            playCommandConfirmedGen = -1L
            playCommandSentBootMs = 0L
            playCommandStartPosMs = 0L
            pendingTrackSeekMs = null
            pendingTrackSeekGen = -1L
            latestRequestedSeekMs = null
            latestRequestedSeekGen = -1L
            userPausedOrStopped = true
            desiredRemotePlaying = false
            pendingPausedSeekMs = null
            pendingVolumeCommand = null
            lastPlayingPositionMs = 0L
            lastPlayingSampleMonoMs = 0L

            oldStreamPath = activeStreamPath
            oldQueued = queuedNext
            oldSid = activeGenaSid
            oldEventSubUrl = activeGenaEventSubUrl
            activeStreamPath = null
            queuedNext = null
            activeGenaSid = null
            activeGenaEventSubUrl = null
            genaRenewal.cancel()
            activeBoundNetwork = null
            mediaServer.allowedPeerHost = null

            _castStateFlow.update {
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
            scope.launch {
                if (!oldSid.isNullOrBlank() && !oldEventSubUrl.isNullOrBlank()) {
                    runCatching { controlClient.unsubscribeGena(oldEventSubUrl, oldSid) }
                }
                runCatching { controlClient.stop(active) }
            }
        }
        lockController.releaseCastLocks()

        if (resumeLocalPlayback && active != null) {
            playerHost?.onSwitchBackToLocal(resumePosMs.coerceAtLeast(0L), resumePlaying)
        }
    }

    fun disableStrictLosslessAndRetryCurrent(
        expectedDeviceUdn: String? = null,
        expectedSongKey: String? = null
    ) {
        val state = _castStateFlow.value
        val active = state.activeDevice ?: return
        if (expectedDeviceUdn != null && active.udn != expectedDeviceUdn) return
        val report = state.qualityReport
        if (expectedSongKey != null && report?.songKey != expectedSongKey) return
        val song = playerHost?.currentSong() ?: return
        if (expectedSongKey != null && song.stableKey() != expectedSongKey) return
        updateDeviceOptions(active.udn) { it.copy(strictLosslessMode = false) }
        val resumeMs = state.remotePositionMs.takeIf { it > 0L } ?: (playerHost?.currentPositionMs() ?: 0L)
        castSong(song = song, startPositionMs = resumeMs, autoPlay = true)
    }

    fun castSong(song: SongItem, startPositionMs: Long = 0L, autoPlay: Boolean = true) {
        if (!_castStateFlow.value.isCastingActive) return
        castJob?.cancel()
        nextPrequeueJob?.cancel()
        val connGen: Long
        val newTrackGen: Long
        val deferredUntilConnected: Boolean
        synchronized(sessionStateLock) {
            val state = _castStateFlow.value
            if (!state.isCastingActive) return
            desiredRemotePlaying = autoPlay
            userPausedOrStopped = !autoPlay
            pendingPausedSeekMs = null
            pendingTrackSeekMs = null
            pendingTrackSeekGen = -1L
            latestRequestedSeekMs = null
            latestRequestedSeekGen = -1L
            currentTrackUriLoadedGen = -1L
            playCommandConfirmedGen = -1L
            playCommandSentBootMs = 0L
            playCommandStartPosMs = 0L

            if (!rendererMediaConfirmed) {
                pendingHandoffSnapshot = LocalHandoffSnapshot(
                    positionMs = startPositionMs.coerceAtLeast(0L),
                    wasPlaying = autoPlay
                )
            }

            newTrackGen = trackGenerationCounter.incrementAndGet()
            connGen = connectionGenerationCounter.get()

            // If device handshake is still in progress, update pending request without aborting handshake
            if (state.connectionStatus == DlnaConnectionStatus.CONNECTING) {
                pendingConnectCastRequest = PendingCastRequest(
                    song = song,
                    startPositionMs = startPositionMs,
                    autoPlay = autoPlay,
                    trackGen = newTrackGen
                )
                deferredUntilConnected = true
            } else {
                deferredUntilConnected = false
            }

            _castStateFlow.update {
                it.copy(
                    currentGenerationId = newTrackGen,
                    currentSnapshot = null,
                    qualityReport = null,
                    transportState = DlnaTransportState.TRANSITIONING,
                    remotePositionMs = startPositionMs.coerceAtLeast(0L),
                    errorMessage = null
                )
            }
        }
        if (deferredUntilConnected) return
        lockController.acquireCastLocks(forceRenew = true)

        castJob = scope.launch {
            castSongInternal(
                song = song,
                startPositionMs = startPositionMs,
                autoPlay = autoPlay,
                preassignedGen = newTrackGen,
                expectedConnectionGen = connGen
            )
        }
    }

    fun invalidateQueuedNext() {
        if (!initialized || !isCastingActive()) return
        val newRev = queueRevisionCounter.incrementAndGet()
        nextPrequeueJob?.cancel()
        val device = _castStateFlow.value.activeDevice ?: return
        val activeGen = trackGenerationCounter.get()
        val connGen = connectionGenerationCounter.get()
        scope.launch {
            nextUriMutex.withLock {
                val oldNext = queuedNext
                if (oldNext != null &&
                    connectionGenerationCounter.get() == connGen &&
                    trackGenerationCounter.get() == activeGen &&
                    oldNext.connectionGen == connGen &&
                    oldNext.forGenerationId == activeGen &&
                    oldNext.queueRevision < newRev
                ) {
                    queuedNext = null
                    if (oldNext.sentToRenderer && connectionGenerationCounter.get() == connGen) {
                        transportMutex.withLock {
                            if (connectionGenerationCounter.get() == connGen && queuedNext == null) {
                                runCatching { controlClient.setNextAvTransportUri(device, "", "") }
                            }
                        }
                    }
                    if (oldNext.streamPath.isNotBlank() && oldNext.streamPath != activeStreamPath) {
                        mediaServer.unregisterStream(oldNext.streamPath)
                    }
                }
            }
            if ((hasStartedPlayingInGeneration || playCommandConfirmedGen == activeGen) &&
                !userPausedOrStopped &&
                newRev == queueRevisionCounter.get() &&
                connGen == connectionGenerationCounter.get() &&
                activeGen == trackGenerationCounter.get()
            ) {
                scheduleNextTrackPrequeue(device, connGen, activeGen)
            }
        }
    }

    fun onQueueFinishedStop() {
        if (!initialized || !isCastingActive()) return
        val device = _castStateFlow.value.activeDevice ?: return
        castJob?.cancel()
        nextPrequeueJob?.cancel()
        val expectedConnGen: Long
        val oldPath: String?
        synchronized(sessionStateLock) {
            pendingConnectCastRequest = null
            val stopGen = trackGenerationCounter.incrementAndGet()
            expectedConnGen = connectionGenerationCounter.get()
            queueRevisionCounter.incrementAndGet()
            currentTrackUriLoadedGen = -1L
            playCommandConfirmedGen = -1L
            playCommandSentBootMs = 0L
            playCommandStartPosMs = 0L
            pendingTrackSeekMs = null
            pendingTrackSeekGen = -1L
            latestRequestedSeekMs = null
            latestRequestedSeekGen = -1L
            clearQueuedNext()
            oldPath = activeStreamPath
            activeStreamPath = null
            userPausedOrStopped = true
            desiredRemotePlaying = false
            pendingPausedSeekMs = null
            hasStartedPlayingInGeneration = false
            consecutiveStoppedPolls = 0
            consecutiveEndPausedPolls = 0
            lastPlayingPositionMs = 0L
            lastPlayingSampleMonoMs = 0L
            _castStateFlow.update {
                it.copy(
                    currentGenerationId = stopGen,
                    currentSnapshot = null,
                    transportState = DlnaTransportState.STOPPED,
                    remotePositionMs = 0L
                )
            }
        }
        mediaServer.unregisterStream(oldPath)
        lockController.releaseCastLocks()
        scope.launch {
            transportMutex.withLock {
                if (connectionGenerationCounter.get() == expectedConnGen) controlClient.stop(device)
            }
        }
    }

    private suspend fun castSongInternal(
        song: SongItem,
        startPositionMs: Long,
        autoPlay: Boolean,
        preassignedGen: Long? = null,
        expectedConnectionGen: Long = connectionGenerationCounter.get()
    ) {
        if (expectedConnectionGen != connectionGenerationCounter.get()) return
        val device = _castStateFlow.value.activeDevice ?: return
        val host = playerHost ?: return
        val gen = preassignedGen ?: trackGenerationCounter.incrementAndGet()
        if (gen != trackGenerationCounter.get()) return

        nextPrequeueJob?.cancel()
        clearQueuedNext()
        currentTrackUriLoadedGen = -1L
        playCommandConfirmedGen = -1L
        playCommandSentBootMs = 0L
        playCommandStartPosMs = 0L
        if (preassignedGen == null) {
            desiredRemotePlaying = autoPlay
            userPausedOrStopped = !autoPlay
            pendingPausedSeekMs = null
        }
        hasStartedPlayingInGeneration = false
        consecutiveStoppedPolls = 0
        consecutiveEndPausedPolls = 0
        lastPlayingPositionMs = 0L
        lastPlayingSampleMonoMs = 0L
        lastObservedTransportState = DlnaTransportState.TRANSITIONING

        val initialPreviewPosMs = if (pendingTrackSeekGen == gen && pendingTrackSeekMs != null) {
            pendingTrackSeekMs!!.coerceAtLeast(0L)
        } else {
            startPositionMs.coerceAtLeast(0L)
        }
        _castStateFlow.update {
            it.copy(
                currentGenerationId = gen,
                transportState = DlnaTransportState.TRANSITIONING,
                remotePositionMs = initialPreviewPosMs,
                statusMessage = localized(CoreCommonR.string.dlna_status_resolving_lossless),
                errorMessage = null
            )
        }

        val isStale = {
            gen != trackGenerationCounter.get() ||
                expectedConnectionGen != connectionGenerationCounter.get()
        }

        try {
            val urlResolution = host.resolveSongUrlForDlna(song, forPrequeue = false)
            if (isStale()) return
            val urlResult = when (urlResolution) {
                is DlnaUrlResolution.Success -> urlResolution.result
                DlnaUrlResolution.RequiresLogin -> {
                    failCastGeneration(gen, expectedConnectionGen, device, localized(CoreCommonR.string.dlna_err_login_required))
                    return
                }
                is DlnaUrlResolution.Failure -> {
                    val msg = urlResolution.customMessage
                        ?: localized(CoreCommonR.string.dlna_err_no_playable_url, song.name)
                    failCastGeneration(gen, expectedConnectionGen, device, msg)
                    return
                }
            }

            val options = _castStateFlow.value.optionsFor(device.udn)
            val requestedLossless = isRequestedLosslessForSong(song)
            val outcome = sourceResolver.prepareForCast(
                song = song,
                generationId = gen,
                urlResult = urlResult,
                requestedLosslessQuality = requestedLossless,
                device = device,
                options = options,
                isCancelled = isStale
            )
            if (isStale()) {
                if (outcome is LosslessSourceResolver.ResolutionOutcome.Ready) {
                    outcome.use { runCatching { it.streamContent.ephemeralFileToDeleteOnUnregister?.delete() } }
                }
                return
            }

            when (outcome) {
                is LosslessSourceResolver.ResolutionOutcome.Blocked -> {
                    retireActiveTransportMedia(device, gen, expectedConnectionGen)
                    if (isStale()) return
                    _castStateFlow.update {
                        it.copy(
                            currentSnapshot = null,
                            qualityReport = outcome.qualityReport,
                            transportState = DlnaTransportState.STOPPED,
                            remotePositionMs = 0L,
                            remoteDurationMs = 0L,
                            errorMessage = outcome.reason,
                            statusMessage = null
                        )
                    }
                    withContext(Dispatchers.Main) {
                        if (!isStale()) {
                            host.onDlnaPlaybackStateChanged(isPlaying = false, positionMs = 0L, durationMs = 0L)
                            host.onDlnaCastError(outcome.reason)
                        }
                    }
                    return
                }
                is LosslessSourceResolver.ResolutionOutcome.Failed -> {
                    failCastGeneration(gen, expectedConnectionGen, device, outcome.reason)
                    return
                }
                is LosslessSourceResolver.ResolutionOutcome.Ready -> outcome.use {
                    mediaServer.start()
                    val lanIp = DlnaLanAddressResolver.resolveLanIpv4ForTarget(device.host)
                        ?: run {
                            runCatching { outcome.streamContent.ephemeralFileToDeleteOnUnregister?.delete() }
                            failCastGeneration(gen, expectedConnectionGen, device, localized(CoreCommonR.string.dlna_err_no_lan_ip))
                            return
                        }

                    val previousStreamPath = activeStreamPath
                    val newStreamPath = mediaServer.registerStream(
                        extension = outcome.streamExtension,
                        content = outcome.streamContent
                    )
                    if (isStale()) {
                        mediaServer.unregisterStream(newStreamPath)
                        return
                    }
                    val newCoverPath = outcome.coverBytes?.let(mediaServer::registerArtwork)
                    val snapshot = outcome.snapshot.copy(
                        streamPath = newStreamPath,
                        coverPath = newCoverPath
                    )
                    val streamUrl = mediaServer.buildUrl(lanIp, newStreamPath)
                    val coverUrl = newCoverPath?.let { mediaServer.buildUrl(lanIp, it) }
                    val didl = DidlLiteBuilder.buildDidlLite(snapshot, streamUrl, coverUrl)

                    activeStreamPath = newStreamPath
                    if (previousStreamPath != null && previousStreamPath != newStreamPath) {
                        mediaServer.unregisterStream(previousStreamPath)
                    }

                    // 同步 OkHttp 调用无法被取消：串行化 Stop+SetURI，并在 Stop 返回后复查，防止旧代际覆盖新 URI
                    val setRes = transportMutex.withLock {
                        controlClient.stop(device)
                        if (isStale()) return
                        controlClient.setAvTransportUri(device, streamUrl, didl)
                    }
                    if (setRes.isFailure) {
                        failCastGeneration(
                            gen,
                            expectedConnectionGen,
                            device,
                            localized(
                                CoreCommonR.string.dlna_err_set_uri_failed,
                                setRes.exceptionOrNull()?.message.orEmpty()
                            )
                        )
                        return
                    }
                    if (isStale()) return

                    val seekSeqAtUriLoaded: Long
                    val effectiveStartPosMs: Long
                    synchronized(sessionStateLock) {
                        if (isStale()) return
                        currentTrackUriLoadedGen = gen
                        seekSeqAtUriLoaded = seekSequenceCounter.get()
                        effectiveStartPosMs = if (pendingTrackSeekGen == gen && pendingTrackSeekMs != null) {
                            val target = pendingTrackSeekMs!!
                            pendingTrackSeekMs = null
                            pendingTrackSeekGen = -1L
                            target
                        } else {
                            startPositionMs
                        }.coerceAtLeast(0L)

                        _castStateFlow.update {
                            it.copy(
                                currentSnapshot = snapshot,
                                qualityReport = outcome.qualityReport,
                                remoteDurationMs = snapshot.durationMs,
                                remotePositionMs = effectiveStartPosMs,
                                statusMessage = localized(
                                    CoreCommonR.string.dlna_status_casting_to,
                                    snapshot.title,
                                    device.friendlyName
                                )
                            )
                        }
                    }

                    if (desiredRemotePlaying) {
                        // 与队列结束的 Stop 串行，避免在途的 Play 晚于 Stop 到达渲染器
                        val playRes = transportMutex.withLock { if (isStale()) return; controlClient.play(device) }
                        if (playRes.isFailure) {
                            failCastGeneration(
                                gen,
                                expectedConnectionGen,
                                device,
                                localized(
                                    CoreCommonR.string.dlna_err_play_failed,
                                    playRes.exceptionOrNull()?.message.orEmpty()
                                )
                            )
                            return
                        }
                        if (isStale()) return

                        val postPlaySeekMs: Long
                        val seekOccurredDuringPlay: Boolean
                        val seekSeqBeforeDelay: Long
                        synchronized(sessionStateLock) {
                            seekSeqBeforeDelay = seekSequenceCounter.get()
                            seekOccurredDuringPlay = seekSeqBeforeDelay != seekSeqAtUriLoaded
                            postPlaySeekMs = when {
                                pendingTrackSeekGen == gen && pendingTrackSeekMs != null -> {
                                    val latest = pendingTrackSeekMs!!
                                    pendingTrackSeekMs = null
                                    pendingTrackSeekGen = -1L
                                    latest.coerceAtLeast(0L)
                                }
                                seekOccurredDuringPlay &&
                                    latestRequestedSeekGen == gen &&
                                    latestRequestedSeekMs != null -> {
                                    latestRequestedSeekMs!!.coerceAtLeast(0L)
                                }
                                else -> effectiveStartPosMs
                            }
                        }

                        var publishedPosMs = postPlaySeekMs
                        if (postPlaySeekMs > 1_500L || (seekOccurredDuringPlay && postPlaySeekMs >= 0L)) {
                            awaitReadyForPostPlaySeek(device, controlClient, isStale) { desiredRemotePlaying }
                            if (isStale()) return
                            var targetToSendAfterDelay: Long? = null
                            synchronized(sessionStateLock) {
                                if (seekSequenceCounter.get() == seekSeqBeforeDelay) {
                                    targetToSendAfterDelay = postPlaySeekMs
                                } else if (pendingTrackSeekGen == gen && pendingTrackSeekMs != null) {
                                    val updatedTarget = pendingTrackSeekMs!!.coerceAtLeast(0L)
                                    targetToSendAfterDelay = updatedTarget
                                    pendingTrackSeekMs = null
                                    pendingTrackSeekGen = -1L
                                    publishedPosMs = updatedTarget
                                } else if (latestRequestedSeekGen == gen && latestRequestedSeekMs != null) {
                                    // A newer direct user seek already fired during the 250ms window; do not overwrite it.
                                    publishedPosMs = latestRequestedSeekMs!!.coerceAtLeast(0L)
                                }
                            }
                            val targetAfterDelay = targetToSendAfterDelay
                            if (targetAfterDelay != null && !isStale()) {
                                controlClient.seekRelTime(device, targetAfterDelay)
                            }
                        }
                        if (isStale()) return
                        if (reconcilePauseRequestedDuringPlay(device, isStale, publishedPosMs, snapshot.durationMs)) {
                            synchronized(sessionStateLock) {
                                if (!isStale()) { rendererMediaConfirmed = true; pendingHandoffSnapshot = null }
                            }
                            return
                        }
                        synchronized(sessionStateLock) {
                            if (isStale()) return
                            if (latestRequestedSeekGen == gen && latestRequestedSeekMs != null &&
                                seekSequenceCounter.get() != seekSeqBeforeDelay
                            ) {
                                publishedPosMs = latestRequestedSeekMs!!.coerceAtLeast(0L)
                            }
                            rendererMediaConfirmed = true
                            pendingHandoffSnapshot = null
                            playCommandConfirmedGen = gen
                            playCommandSentBootMs = monotonicBootElapsedMs()
                            playCommandStartPosMs = publishedPosMs
                            consecutiveStoppedPolls = 0
                            _castStateFlow.update {
                                it.copy(
                                    transportState = DlnaTransportState.PLAYING,
                                    remotePositionMs = publishedPosMs,
                                    statusMessage = localized(CoreCommonR.string.dlna_status_playing_on, device.friendlyName)
                                )
                            }
                        }
                        withContext(Dispatchers.Main) {
                            if (!isStale()) {
                                host.onDlnaPlaybackStateChanged(
                                    isPlaying = true,
                                    positionMs = publishedPosMs,
                                    durationMs = snapshot.durationMs
                                )
                            }
                        }
                        if (!isStale()) {
                            scheduleNextTrackPrequeue(device, expectedConnectionGen, gen)
                            nudgePolling()
                        }
                    } else {
                        if (effectiveStartPosMs > 1_500L && seekSequenceCounter.get() == seekSeqAtUriLoaded) {
                            val seekRes = controlClient.seekRelTime(device, effectiveStartPosMs)
                            if (seekRes.isFailure && seekSequenceCounter.get() == seekSeqAtUriLoaded) {
                                pendingPausedSeekMs = effectiveStartPosMs
                            }
                        }
                        synchronized(sessionStateLock) {
                            if (!isStale()) {
                                rendererMediaConfirmed = true
                                pendingHandoffSnapshot = null
                                _castStateFlow.update {
                                    it.copy(transportState = DlnaTransportState.PAUSED_PLAYBACK)
                                }
                            }
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            NPLogger.e(TAG, "castSongInternal failed", e)
            if (!isStale()) {
                failCastGeneration(gen, expectedConnectionGen, device, e.message ?: "DLNA cast error")
            }
        }
    }

    fun playRemote() {
        val device: DlnaDevice
        val expectedConnGen: Long
        val expectedTrackGen: Long
        synchronized(sessionStateLock) {
            val state = _castStateFlow.value
            device = state.activeDevice ?: return
            desiredRemotePlaying = true
            userPausedOrStopped = false
            hasStartedPlayingInGeneration = false
            playCommandConfirmedGen = -1L
            playCommandSentBootMs = 0L
            consecutiveStoppedPolls = 0
            consecutiveEndPausedPolls = 0
            if (!rendererMediaConfirmed) {
                pendingHandoffSnapshot = pendingHandoffSnapshot?.copy(wasPlaying = true)
            }
            if (state.connectionStatus == DlnaConnectionStatus.CONNECTING) {
                pendingConnectCastRequest = pendingConnectCastRequest?.copy(autoPlay = true)
                return
            }
            expectedConnGen = connectionGenerationCounter.get()
            expectedTrackGen = trackGenerationCounter.get()
        }
        lockController.acquireCastLocks(forceRenew = true)
        val expectedUdn = device.udn
        scope.launch {
            val current = _castStateFlow.value
            if (current.currentSnapshot == null ||
                currentTrackUriLoadedGen != expectedTrackGen ||
                current.transportState == DlnaTransportState.NO_MEDIA_PRESENT
            ) {
                if (castJob?.isActive == true) {
                    // castSongInternal is already running and will observe desiredRemotePlaying = true
                    return@launch
                }
                val song = playerHost?.currentSong() ?: return@launch
                val resumeMs = current.remotePositionMs.takeIf { it > 0L }
                    ?: (playerHost?.currentPositionMs() ?: 0L)
                castJob = scope.launch {
                    castSongInternal(
                        song = song,
                        startPositionMs = resumeMs,
                        autoPlay = true,
                        preassignedGen = null,
                        expectedConnectionGen = expectedConnGen
                    )
                }
                return@launch
            }
            transportMutex.withLock {
                if (!isCurrentSessionAndTrack(expectedConnGen, expectedTrackGen, expectedUdn)) return@launch
                controlClient.play(device)
            }.onSuccess {
                if (!isCurrentSessionAndTrack(expectedConnGen, expectedTrackGen, expectedUdn)) return@onSuccess
                val pendingSeek = pendingPausedSeekMs
                if (pendingSeek != null) {
                    pendingPausedSeekMs = null
                    val prePausedSeekSeq = seekSequenceCounter.get()
                    val seekStale = { !isCurrentSessionAndTrack(expectedConnGen, expectedTrackGen, expectedUdn) }
                    awaitReadyForPostPlaySeek(device, controlClient, seekStale) { desiredRemotePlaying }
                    if (!seekStale() && seekSequenceCounter.get() == prePausedSeekSeq) {
                        controlClient.seekRelTime(device, pendingSeek)
                    }
                }
                if (!isCurrentSessionAndTrack(expectedConnGen, expectedTrackGen, expectedUdn)) return@onSuccess
                val playStale = { !isCurrentSessionAndTrack(expectedConnGen, expectedTrackGen, expectedUdn) }
                val current = _castStateFlow.value
                if (reconcilePauseRequestedDuringPlay(device, playStale, current.remotePositionMs, current.remoteDurationMs)) return@onSuccess
                synchronized(sessionStateLock) {
                    if (isCurrentSessionAndTrack(expectedConnGen, expectedTrackGen, expectedUdn)) {
                        playCommandConfirmedGen = expectedTrackGen
                        playCommandSentBootMs = monotonicBootElapsedMs()
                        playCommandStartPosMs = _castStateFlow.value.remotePositionMs.coerceAtLeast(0L)
                        consecutiveStoppedPolls = 0
                    }
                }
                _castStateFlow.update { it.copy(transportState = DlnaTransportState.PLAYING, errorMessage = null) }
                withContext(Dispatchers.Main) {
                    if (isCurrentSessionAndTrack(expectedConnGen, expectedTrackGen, expectedUdn)) {
                        playerHost?.onDlnaPlaybackStateChanged(
                            isPlaying = true,
                            positionMs = _castStateFlow.value.remotePositionMs,
                            durationMs = _castStateFlow.value.remoteDurationMs
                        )
                    }
                }
                if (isCurrentSessionAndTrack(expectedConnGen, expectedTrackGen, expectedUdn)) {
                    scheduleNextTrackPrequeue(device, expectedConnGen, expectedTrackGen)
                    nudgePolling()
                }
            }.onFailure { err ->
                if (isCurrentSessionAndTrack(expectedConnGen, expectedTrackGen, expectedUdn)) {
                    _castStateFlow.update { it.copy(errorMessage = err.message) }
                }
            }
        }
    }

    // Play 还在往返时用户按了暂停：那次 pause 可能因渲染器尚未进入 PLAYING 而失败，这里补发并按暂停发布
    private suspend fun reconcilePauseRequestedDuringPlay(device: DlnaDevice, isStale: () -> Boolean, positionMs: Long, durationMs: Long): Boolean {
        if (desiredRemotePlaying || isStale()) return false
        controlClient.pause(device)
        if (isStale()) return true
        _castStateFlow.update { it.copy(transportState = DlnaTransportState.PAUSED_PLAYBACK, remotePositionMs = positionMs) }
        withContext(Dispatchers.Main) {
            if (!isStale()) playerHost?.onDlnaPlaybackStateChanged(isPlaying = false, positionMs = positionMs, durationMs = durationMs)
        }
        nudgePolling()
        return true
    }

    fun pauseRemote() {
        val device: DlnaDevice
        val expectedConnGen: Long
        val expectedTrackGen: Long
        synchronized(sessionStateLock) {
            val state = _castStateFlow.value
            device = state.activeDevice ?: return
            desiredRemotePlaying = false
            userPausedOrStopped = true
            lastUserPauseAtMs = monotonicBootElapsedMs()
            consecutiveEndPausedPolls = 0
            if (!rendererMediaConfirmed) {
                pendingHandoffSnapshot = pendingHandoffSnapshot?.copy(wasPlaying = false)
            }
            if (state.connectionStatus == DlnaConnectionStatus.CONNECTING) {
                pendingConnectCastRequest = pendingConnectCastRequest?.copy(autoPlay = false)
                return
            }
            expectedConnGen = connectionGenerationCounter.get()
            expectedTrackGen = trackGenerationCounter.get()
        }
        // 暂停期间不需要低延迟 Wi-Fi 和唤醒锁，继续持有只会耗电；恢复播放时 playRemote 会重新获取
        lockController.releaseCastLocks()
        val expectedUdn = device.udn
        scope.launch {
            if (currentTrackUriLoadedGen != expectedTrackGen) {
                // castSongInternal will observe desiredRemotePlaying = false upon URI load
                return@launch
            }
            controlClient.pause(device).onSuccess {
                if (!isCurrentSessionAndTrack(expectedConnGen, expectedTrackGen, expectedUdn)) return@onSuccess
                _castStateFlow.update { it.copy(transportState = DlnaTransportState.PAUSED_PLAYBACK) }
                withContext(Dispatchers.Main) {
                    if (isCurrentSessionAndTrack(expectedConnGen, expectedTrackGen, expectedUdn)) {
                        playerHost?.onDlnaPlaybackStateChanged(
                            isPlaying = false,
                            positionMs = _castStateFlow.value.remotePositionMs,
                            durationMs = _castStateFlow.value.remoteDurationMs
                        )
                    }
                }
            }.onFailure { err ->
                if (isCurrentSessionAndTrack(expectedConnGen, expectedTrackGen, expectedUdn)) {
                    _castStateFlow.update { it.copy(errorMessage = err.message) }
                }
            }
        }
    }

    fun seekRemote(positionMs: Long) {
        val target = positionMs.coerceAtLeast(0L)
        val device: DlnaDevice
        val expectedConnGen: Long
        val activeTrackGen: Long
        synchronized(sessionStateLock) {
            val state = _castStateFlow.value
            device = state.activeDevice ?: return
            seekSequenceCounter.incrementAndGet()
            pendingPausedSeekMs = null
            lastPlayingPositionMs = target
            val nowBootMs = monotonicBootElapsedMs()
            lastPlayingSampleMonoMs = if (target > 0L) nowBootMs else 0L
            if (playCommandConfirmedGen == trackGenerationCounter.get()) {
                playCommandStartPosMs = target
                playCommandSentBootMs = nowBootMs
            }
            consecutiveEndPausedPolls = 0
            _castStateFlow.update { it.copy(remotePositionMs = target) }
            if (!rendererMediaConfirmed) {
                pendingHandoffSnapshot = pendingHandoffSnapshot?.copy(positionMs = target)
            }
            if (state.connectionStatus == DlnaConnectionStatus.CONNECTING) {
                pendingConnectCastRequest = pendingConnectCastRequest?.copy(startPositionMs = target)
                return
            }
            expectedConnGen = connectionGenerationCounter.get()
            activeTrackGen = trackGenerationCounter.get()
            latestRequestedSeekMs = target
            latestRequestedSeekGen = activeTrackGen

            // If current track is still preparing/buffering before SetAVTransportURI, defer seek until loaded
            if (currentTrackUriLoadedGen != activeTrackGen || state.currentSnapshot == null) {
                pendingTrackSeekMs = target
                pendingTrackSeekGen = activeTrackGen
                return
            }
        }
        val expectedUdn = device.udn

        scope.launch {
            controlClient.seekRelTime(device, target).onFailure { err ->
                if (!isCurrentSessionAndTrack(expectedConnGen, activeTrackGen, expectedUdn)) return@onFailure
                if (!desiredRemotePlaying || _castStateFlow.value.transportState == DlnaTransportState.PAUSED_PLAYBACK) {
                    pendingPausedSeekMs = target
                } else {
                    _castStateFlow.update { it.copy(errorMessage = err.message) }
                }
            }
        }
    }

    fun setRemoteVolume(volume: Int) {
        val device = _castStateFlow.value.activeDevice ?: return
        val connGen = connectionGenerationCounter.get()
        val clamped = DlnaCastStateMachine.clampRemoteVolume(volume)
        pendingVolumeCommand = PendingVolumeCommand(
            deviceUdn = device.udn,
            connectionGen = connGen,
            volume = clamped
        )
        _castStateFlow.update { it.copy(remoteVolume = clamped) }
        scope.launch {
            volumeMutex.withLock {
                val cmd = pendingVolumeCommand ?: return@withLock
                if (cmd.deviceUdn != device.udn || cmd.connectionGen != connGen) {
                    // Belongs to a newer device/session; leave untouched for that worker
                    return@withLock
                }
                pendingVolumeCommand = null
                if (_castStateFlow.value.activeDevice?.udn != device.udn ||
                    connectionGenerationCounter.get() != connGen
                ) {
                    return@withLock
                }
                controlClient.setVolume(device, cmd.volume).onFailure { err ->
                    if (connectionGenerationCounter.get() == connGen &&
                        _castStateFlow.value.activeDevice?.udn == device.udn
                    ) {
                        _castStateFlow.update { it.copy(errorMessage = err.message) }
                    }
                }
            }
        }
    }

    fun release() {
        if (!initialized) return
        discoveryJob?.cancel()
        connectJob?.cancel()
        castJob?.cancel()
        nextPrequeueJob?.cancel()
        pollJob?.cancel()
        switchToLocalPlayback(resumeLocalPlayback = false)
        mediaServer.stop()
        lockController.releaseAll()
    }

    private fun startPollingLoop(device: DlnaDevice, connectionGen: Long) {
        pollJob?.cancel()
        rendererReachability.reset()
        pollJob = scope.launch {
            while (isActive &&
                connectionGenerationCounter.get() == connectionGen &&
                _castStateFlow.value.activeDevice?.udn == device.udn
            ) {
                val activeTrackGen = trackGenerationCounter.get()
                val transport = controlClient.getTransportState(device).getOrNull()
                val posInfo = controlClient.getPositionInfo(device).getOrNull()
                val vol = if (_castStateFlow.value.volumeSupported) {
                    controlClient.getVolume(device).getOrNull()
                } else null

                if (connectionGenerationCounter.get() != connectionGen) break
                val nowMonoMs = monotonicBootElapsedMs()
                val elapsedSinceLastPlayingMs = elapsedSinceLastPlayingSampleMs(lastPlayingPositionMs, lastPlayingSampleMonoMs, nowMonoMs)
                val playCmdSentForGen = (playCommandConfirmedGen == activeTrackGen)
                val elapsedSincePlayCmdMs = if (playCmdSentForGen && playCommandSentBootMs > 0L) (nowMonoMs - playCommandSentBootMs).coerceAtLeast(0L) else 0L
                val soapReachable = transport != null || posInfo != null || vol != null
                if (rendererReachability.record(soapReachable, nowMonoMs, mediaServer.lastPeerActivityBootMs)) {
                    handleRendererUnreachable(device, connectionGen)
                    break
                }
                val startupGrace = isStartupPauseGraceActive(hasStartedPlayingInGeneration, playCmdSentForGen, elapsedSincePlayCmdMs)
                val confirmedMidPause = rendererMediaConfirmed && isMidTrackPause(transport, posInfo?.positionMs, posInfo?.durationMs, startupGrace, lastPlayingPositionMs, elapsedSinceLastPlayingMs, playCmdSentForGen, playCommandStartPosMs, elapsedSincePlayCmdMs)
                lockController.followTransport(transport, desiredRemotePlaying, confirmedMidPause)
                if (shouldAdoptExternalResume(transport, currentTrackUriLoadedGen == activeTrackGen, userPausedOrStopped, desiredRemotePlaying, nowMonoMs, lastUserPauseAtMs)) {
                    synchronized(sessionStateLock) { desiredRemotePlaying = true; userPausedOrStopped = false }
                }

                if (transport != null && currentTrackUriLoadedGen == activeTrackGen) {
                    val pendingNext = queuedNext
                    if (pendingNext != null &&
                        pendingNext.forGenerationId == activeTrackGen &&
                        pendingNext.sentToRenderer &&
                        posInfo != null &&
                        DlnaCastStateMachine.matchesNextTrackUri(
                            reportedTrackUri = posInfo.trackUri,
                            expectedNextUrl = pendingNext.streamUrl,
                            expectedNextPath = pendingNext.streamPath
                        )
                    ) {
                        if (transport == DlnaTransportState.PLAYING ||
                            transport == DlnaTransportState.TRANSITIONING
                        ) {
                            promoteGaplessNextTrack(device, connectionGen, pendingNext, posInfo, vol)
                            lastObservedTransportState = transport
                            withTimeoutOrNull(DLNA_POLL_INTERVAL_MS) { pollNudgeChannel.receive() }
                            continue
                        } else if (!userPausedOrStopped && transport == DlnaTransportState.PAUSED_PLAYBACK) {
                            // 渲染器切入 NextURI（封面与元数据已加载）却停在 00:00 暂停态：补发 Play 并晋升为当前曲目
                            val resumed = transportMutex.withLock {
                                connectionGenerationCounter.get() == connectionGen && controlClient.play(device).isSuccess
                            }
                            if (resumed) promoteGaplessNextTrack(device, connectionGen, pendingNext, posInfo, vol)
                            else dispatchTrackEndedFromPoll(connectionGen, activeTrackGen)
                            withTimeoutOrNull(DLNA_POLL_INTERVAL_MS) { pollNudgeChannel.receive() }
                            continue
                        } else if (!userPausedOrStopped &&
                            (transport == DlnaTransportState.STOPPED ||
                                transport == DlnaTransportState.NO_MEDIA_PRESENT)
                        ) {
                            // Renderer advanced TrackURI to NextURI at EOF and halted instead of playing
                            dispatchTrackEndedFromPoll(connectionGen, activeTrackGen)
                            withTimeoutOrNull(DLNA_POLL_INTERVAL_MS) { pollNudgeChannel.receive() }
                            continue
                        }
                    }

                    val stoppedLike = transport == DlnaTransportState.STOPPED ||
                        transport == DlnaTransportState.NO_MEDIA_PRESENT
                    if (stoppedLike) consecutiveStoppedPolls++ else consecutiveStoppedPolls = 0

                    val posMs = posInfo?.positionMs ?: _castStateFlow.value.remotePositionMs
                    val durMs = posInfo?.durationMs?.takeIf { it > 0L }
                        ?: _castStateFlow.value.currentSnapshot?.durationMs
                        ?: _castStateFlow.value.remoteDurationMs
                    if (transport == DlnaTransportState.PLAYING && posMs > 0L) {
                        lastPlayingPositionMs = posMs
                        lastPlayingSampleMonoMs = nowMonoMs
                    }
                    if (!userPausedOrStopped &&
                        (hasStartedPlayingInGeneration || playCmdSentForGen) &&
                        transport == DlnaTransportState.PAUSED_PLAYBACK &&
                        DlnaCastStateMachine.isPausedAtTrackEnd(
                            positionMs = posMs,
                            durationMs = durMs,
                            lastPlayingPositionMs = lastPlayingPositionMs,
                            elapsedSinceLastPlayingPollMs = elapsedSinceLastPlayingMs,
                            playCommandSentInGeneration = playCmdSentForGen,
                            playCommandStartPositionMs = playCommandStartPosMs,
                            elapsedSincePlayCommandMs = elapsedSincePlayCmdMs
                        )
                    ) {
                        consecutiveEndPausedPolls++
                    } else {
                        consecutiveEndPausedPolls = 0
                    }

                    val decision = DlnaCastStateMachine.evaluatePoll(
                        DlnaCastStateMachine.PollObservation(
                            previousState = lastObservedTransportState,
                            currentState = transport,
                            positionMs = posMs,
                            durationMs = durMs,
                            userPausedOrStopped = userPausedOrStopped,
                            generationId = activeTrackGen,
                            activeGenerationId = trackGenerationCounter.get(),
                            hasStartedPlayingInGeneration = hasStartedPlayingInGeneration,
                            consecutiveStoppedPolls = consecutiveStoppedPolls,
                            lastPlayingPositionMs = lastPlayingPositionMs,
                            consecutiveEndPausedPolls = consecutiveEndPausedPolls,
                            elapsedSinceLastPlayingPollMs = elapsedSinceLastPlayingMs,
                            playCommandSentInGeneration = playCmdSentForGen,
                            playCommandStartPositionMs = playCommandStartPosMs,
                            elapsedSincePlayCommandMs = elapsedSincePlayCmdMs
                        )
                    )
                    if (decision !is DlnaCastStateMachine.PollDecision.KeepPolling ||
                        transport == DlnaTransportState.TRANSITIONING
                    ) {
                        lastObservedTransportState = transport
                    }

                    when (decision) {
                        is DlnaCastStateMachine.PollDecision.SyncPlayback -> {
                            if (decision.markStartedPlaying) {
                                val firstStart = !hasStartedPlayingInGeneration
                                hasStartedPlayingInGeneration = true
                                rendererMediaConfirmed = true
                                pendingHandoffSnapshot = null
                                if (firstStart || (queuedNext?.forGenerationId != activeTrackGen)) {
                                    scheduleNextTrackPrequeue(device, connectionGen, activeTrackGen)
                                }
                            }
                            _castStateFlow.update {
                                it.copy(
                                    transportState = transport,
                                    remotePositionMs = decision.positionMs,
                                    remoteDurationMs = decision.durationMs,
                                    remoteVolume = vol ?: it.remoteVolume
                                )
                            }
                            withContext(Dispatchers.Main) {
                                if (isCurrentSessionAndTrack(connectionGen, activeTrackGen, device.udn)) {
                                    playerHost?.onDlnaPlaybackStateChanged(
                                        isPlaying = decision.isPlaying,
                                        positionMs = decision.positionMs,
                                        durationMs = decision.durationMs
                                    )
                                }
                            }
                        }
                        is DlnaCastStateMachine.PollDecision.TrackEnded -> {
                            dispatchTrackEndedFromPoll(connectionGen, decision.generationId)
                        }
                        DlnaCastStateMachine.PollDecision.KeepPolling -> {
                            if (vol != null) {
                                _castStateFlow.update { it.copy(remoteVolume = vol) }
                            }
                        }
                    }
                } else if (vol != null && connectionGenerationCounter.get() == connectionGen) {
                    _castStateFlow.update { it.copy(remoteVolume = vol) }
                }
                withTimeoutOrNull(dlnaPollIntervalMs(userPausedOrStopped, desiredRemotePlaying)) { pollNudgeChannel.receive() }
            }
        }
    }

    private suspend fun dispatchTrackEndedFromPoll(connectionGen: Long, endedGen: Long) {
        hasStartedPlayingInGeneration = false
        playCommandConfirmedGen = -1L
        playCommandSentBootMs = 0L
        playCommandStartPosMs = 0L
        consecutiveStoppedPolls = 0
        consecutiveEndPausedPolls = 0
        lastPlayingPositionMs = 0L
        lastPlayingSampleMonoMs = 0L
        nextPrequeueJob?.cancel()
        clearQueuedNext()
        _castStateFlow.update { it.copy(transportState = DlnaTransportState.STOPPED) }
        withContext(Dispatchers.Main) {
            if (connectionGenerationCounter.get() == connectionGen) {
                playerHost?.onDlnaTrackEnded(endedGen)
            }
        }
    }

    private fun scheduleNextTrackPrequeue(device: DlnaDevice, connGen: Long, forTrackGen: Long) {
        val existing = queuedNext
        if (existing != null &&
            existing.forGenerationId == forTrackGen &&
            (existing.sentToRenderer || existing.rejectedByRenderer)
        ) {
            return
        }
        val targetQueueRev = queueRevisionCounter.get()
        val target = DlnaPrequeueGate.Target(connGen, forTrackGen, targetQueueRev)
        if (!prequeueGate.tryBegin(target, jobActive = nextPrequeueJob?.isActive == true)) return
        nextPrequeueJob?.cancel()
        val isCancelled = {
            connGen != connectionGenerationCounter.get() ||
                forTrackGen != trackGenerationCounter.get() ||
                targetQueueRev != queueRevisionCounter.get() ||
                userPausedOrStopped
        }
        // 预取只是 gapless 优化，失败不能把异常抛到 SupervisorJob 外导致进程崩溃
        val prequeueErrorHandler = CoroutineExceptionHandler { _, e -> NPLogger.w(TAG, "Next-track prequeue failed", e) }
        nextPrequeueJob = scope.launch(prequeueErrorHandler) {
            val jobCancelled = { !isActive || isCancelled() }
            delay(1_200L)
            if (isCancelled()) return@launch
            val host = playerHost ?: return@launch
            val nextSong = withContext(Dispatchers.Main) { host.peekNextAutoTrack() } ?: return@launch
            if (isCancelled()) return@launch
            val urlResolution = host.resolveSongUrlForDlna(nextSong, forPrequeue = true)
            if (isCancelled() || urlResolution !is DlnaUrlResolution.Success) return@launch
            val options = _castStateFlow.value.optionsFor(device.udn)
            val outcome = sourceResolver.prepareForCast(
                song = nextSong,
                generationId = forTrackGen,
                urlResult = urlResolution.result,
                requestedLosslessQuality = isRequestedLosslessForSong(nextSong),
                device = device,
                options = options,
                isCancelled = jobCancelled,
                stagingTag = "${forTrackGen}_next"
            )
            if (isCancelled() || outcome !is LosslessSourceResolver.ResolutionOutcome.Ready) {
                if (outcome is LosslessSourceResolver.ResolutionOutcome.Ready) {
                    outcome.use { runCatching { it.streamContent.ephemeralFileToDeleteOnUnregister?.delete() } }
                }
                return@launch
            }
            outcome.use {
                if (!shouldSendGaplessNextUriToRenderer(device)) {
                    // 本地磁盘缓存已预热完毕；跳过发送 SetNextAVTransportURI，避免部分固件播放中途被重置或曲尾停在 00:00 暂停态
                    runCatching { outcome.streamContent.ephemeralFileToDeleteOnUnregister?.delete() }
                    nextUriMutex.withLock {
                        if (!isCancelled()) {
                            queuedNext = QueuedNextTrack.notSent(
                                connGen, forTrackGen, targetQueueRev, nextSong,
                                outcome.snapshot, outcome.qualityReport, urlResolution.result.audioInfo
                            )
                        }
                    }
                    return@launch
                }
                val lanIp = DlnaLanAddressResolver.resolveLanIpv4ForTarget(device.host) ?: run {
                    runCatching { outcome.streamContent.ephemeralFileToDeleteOnUnregister?.delete() }
                    return@launch
                }
                val nextStreamPath = mediaServer.registerStream(
                    extension = outcome.streamExtension,
                    content = outcome.streamContent
                )
                var streamHandedOff = false
                try {
                    val nextCoverPath = outcome.coverBytes?.let(mediaServer::registerArtwork)
                    val nextSnapshot = outcome.snapshot.copy(
                        streamPath = nextStreamPath,
                        coverPath = nextCoverPath
                    )
                    val nextStreamUrl = mediaServer.buildUrl(lanIp, nextStreamPath)
                    val nextCoverUrl = nextCoverPath?.let { mediaServer.buildUrl(lanIp, it) }
                    val nextDidl = DidlLiteBuilder.buildDidlLite(nextSnapshot, nextStreamUrl, nextCoverUrl)
                    nextUriMutex.withLock nextLock@{
                        if (isCancelled()) return@nextLock
                        val sendRes = transportMutex.withLock {
                            if (isCancelled()) return@nextLock
                            controlClient.setNextAvTransportUri(device, nextStreamUrl, nextDidl)
                        }
                        if (isCancelled()) {
                            if (sendRes.isSuccess && connGen == connectionGenerationCounter.get()) {
                                transportMutex.withLock {
                                    if (connGen == connectionGenerationCounter.get()) {
                                        runCatching { controlClient.setNextAvTransportUri(device, "", "") }
                                    }
                                }
                            }
                            return@nextLock
                        }
                        if (sendRes.isSuccess) {
                            queuedNext = QueuedNextTrack.accepted(
                                connGen, forTrackGen, targetQueueRev, nextSong, nextSnapshot, outcome.qualityReport,
                                urlResolution.result.audioInfo, nextStreamUrl, nextStreamPath, nextCoverPath, nextDidl
                            )
                            streamHandedOff = true
                        } else {
                            queuedNext = QueuedNextTrack.notSent(
                                connGen, forTrackGen, targetQueueRev, nextSong, nextSnapshot, outcome.qualityReport,
                                urlResolution.result.audioInfo, nextStreamUrl, nextCoverPath, nextDidl
                            )
                        }
                    }
                } finally {
                    if (!streamHandedOff) {
                        mediaServer.unregisterStream(nextStreamPath)
                    }
                }
            }
        }.also { job ->
            job.invokeOnCompletion { cause ->
                if (cause !is CancellationException && !isCancelled()) prequeueGate.markFinished(target)
            }
        }
    }

    private suspend fun promoteGaplessNextTrack(
        device: DlnaDevice,
        connectionGen: Long,
        observedNext: QueuedNextTrack,
        posInfo: UpnpControlClient.PositionInfo,
        vol: Int?
    ) {
        val newGen = nextUriMutex.withLock {
            val currentQueued = queuedNext
            if (connectionGenerationCounter.get() != connectionGen ||
                currentQueued !== observedNext ||
                currentQueued.queueRevision != queueRevisionCounter.get() ||
                currentQueued.forGenerationId != trackGenerationCounter.get()
            ) {
                return
            }
            val gen = trackGenerationCounter.incrementAndGet()
            currentTrackUriLoadedGen = gen
            val oldPath = activeStreamPath
            activeStreamPath = observedNext.streamPath
            queuedNext = null
            if (oldPath != null && oldPath != observedNext.streamPath) {
                mediaServer.unregisterStream(oldPath)
            }
            gen
        }
        consecutiveStoppedPolls = 0
        consecutiveEndPausedPolls = 0
        val promotedNowMs = monotonicBootElapsedMs()
        lastPlayingPositionMs = posInfo.positionMs.coerceAtLeast(0L)
        lastPlayingSampleMonoMs = if (lastPlayingPositionMs > 0L) promotedNowMs else 0L
        playCommandConfirmedGen = newGen
        playCommandSentBootMs = promotedNowMs
        playCommandStartPosMs = lastPlayingPositionMs
        hasStartedPlayingInGeneration = true
        rendererMediaConfirmed = true
        pendingHandoffSnapshot = null
        val durMs = posInfo.durationMs.takeIf { it > 0L } ?: observedNext.snapshot.durationMs
        _castStateFlow.update {
            it.copy(
                currentGenerationId = newGen,
                currentSnapshot = observedNext.snapshot,
                qualityReport = observedNext.qualityReport,
                transportState = DlnaTransportState.PLAYING,
                remotePositionMs = posInfo.positionMs.coerceAtLeast(0L),
                remoteDurationMs = durMs,
                remoteVolume = vol ?: it.remoteVolume,
                statusMessage = localized(CoreCommonR.string.dlna_status_playing_on, device.friendlyName)
            )
        }
        withContext(Dispatchers.Main) {
            if (isCurrentSessionAndTrack(connectionGen, newGen, device.udn)) {
                playerHost?.onDlnaGaplessTransitionedToNext(observedNext.song, observedNext.audioInfo)
                playerHost?.onDlnaPlaybackStateChanged(
                    isPlaying = true,
                    positionMs = posInfo.positionMs.coerceAtLeast(0L),
                    durationMs = durMs
                )
            }
        }
        scheduleNextTrackPrequeue(device, connectionGen, newGen)
    }

    private fun clearQueuedNext() {
        val old = queuedNext
        queuedNext = null
        val path = old?.streamPath?.takeIf { it.isNotBlank() }
        if (path != null && path != activeStreamPath) {
            mediaServer.unregisterStream(path)
        }
        // 部分渲染器在 Stop/SetURI 后仍保留 NextURI，不清掉会播放旧曲目或请求已注销的地址（410）
        val device = _castStateFlow.value.activeDevice
        if (old?.sentToRenderer == true && device != null && old.connectionGen == connectionGenerationCounter.get()) {
            scope.launch {
                nextUriMutex.withLock {
                    if (old.connectionGen == connectionGenerationCounter.get() && queuedNext == null) {
                        transportMutex.withLock {
                            if (old.connectionGen == connectionGenerationCounter.get() && queuedNext == null) {
                                runCatching { controlClient.setNextAvTransportUri(device, "", "") }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun subscribeGenaIfAvailable(device: DlnaDevice, connectionGen: Long, callbackPath: String) {
        genaRenewal.subscribeInitial(
            device = device,
            callbackPath = callbackPath,
            controlClient = controlClient,
            mediaServer = mediaServer,
            sessionLock = sessionStateLock,
            isCurrentConnection = { connectionGenerationCounter.get() == connectionGen },
            isActiveSid = { sid -> activeGenaSid == sid },
            onSubscribed = { eventSubUrl, sid ->
                activeGenaSid = sid
                activeGenaEventSubUrl = eventSubUrl
            }
        )
    }

    private fun handleGenaNotify(values: Map<String, String>) {
        rendererReachability.reset()
        val transportRaw = values["TransportState"]
        val volumeRaw = values["Volume"]?.toIntOrNull()
        val parsedTransport = transportRaw?.let(controlClient::parseTransportState)
        _castStateFlow.update { state ->
            state.copy(
                transportState = parsedTransport ?: state.transportState,
                remoteVolume = volumeRaw?.let(DlnaCastStateMachine::clampRemoteVolume) ?: state.remoteVolume
            )
        }
        if (parsedTransport != null) nudgePolling()
    }

    private fun handleLanAvailable() {
        if (_castStateFlow.value.isDiscovering) refreshDiscovery()
        val active = _castStateFlow.value.activeDevice ?: return
        activeBoundNetwork = lockController.resolveLanNetworkForHost(active.host)
        if (_castStateFlow.value.connectionStatus == DlnaConnectionStatus.ERROR) {
            _castStateFlow.update { it.copy(connectionStatus = DlnaConnectionStatus.CONNECTED, errorMessage = null) }
        }
        nudgePolling()
    }

    private suspend fun handleRendererUnreachable(device: DlnaDevice, connectionGen: Long) {
        NPLogger.w(TAG, "Renderer unreachable, ending cast session: ${device.friendlyName}")
        withContext(Dispatchers.Main) {
            if (connectionGen != connectionGenerationCounter.get()) return@withContext
            // 切回本机但保持暂停，避免设备掉线后手机外放突然出声
            switchToLocalPlayback(resumeLocalPlayback = true, forceLocalPaused = true)
            playerHost?.onDlnaCastError(localized(CoreCommonR.string.dlna_err_renderer_unreachable, device.friendlyName))
        }
    }

    private fun handleLanLost(lostNetwork: android.net.Network?) {
        val state = _castStateFlow.value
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
        _castStateFlow.update { it.copy(connectionStatus = DlnaConnectionStatus.ERROR, errorMessage = msg) }
        playerHost?.onDlnaCastError(msg)
    }

    private fun localized(resId: Int, vararg args: Any): String {
        if (!initialized) return ""
        val context = LanguageManager.applyLanguage(app)
        return if (args.isEmpty()) context.getString(resId) else context.getString(resId, *args)
    }

    private fun retireActiveTransportMedia(
        device: DlnaDevice?,
        expectedTrackGen: Long,
        expectedConnGen: Long
    ) {
        var prevPath: String? = null
        val shouldStopRenderer: Boolean
        synchronized(sessionStateLock) {
            shouldStopRenderer = trackGenerationCounter.get() == expectedTrackGen &&
                connectionGenerationCounter.get() == expectedConnGen
            if (shouldStopRenderer) {
                prevPath = activeStreamPath
                activeStreamPath = null
                clearQueuedNext()
                currentTrackUriLoadedGen = -1L
                playCommandConfirmedGen = -1L
                playCommandSentBootMs = 0L
                playCommandStartPosMs = 0L
                pendingPausedSeekMs = null
                // 被拦截或失败后已无可播内容，保留播放意图会让保活一直续 WakeLock/WifiLock
                desiredRemotePlaying = false
                userPausedOrStopped = true
            }
        }
        mediaServer.unregisterStream(prevPath)
        if (shouldStopRenderer) lockController.releaseCastLocks()
        if (shouldStopRenderer && device != null) {
            runCatching { controlClient.stop(device) }
        }
    }

    private suspend fun failCastGeneration(
        gen: Long,
        expectedConnectionGen: Long,
        device: DlnaDevice?,
        message: String
    ) {
        if (gen != trackGenerationCounter.get() ||
            expectedConnectionGen != connectionGenerationCounter.get()
        ) {
            return
        }
        retireActiveTransportMedia(device, gen, expectedConnectionGen)
        synchronized(sessionStateLock) {
            if (gen != trackGenerationCounter.get() ||
                expectedConnectionGen != connectionGenerationCounter.get()
            ) {
                return
            }
            _castStateFlow.update {
                it.copy(
                    currentSnapshot = null,
                    transportState = DlnaTransportState.STOPPED,
                    remotePositionMs = 0L,
                    remoteDurationMs = 0L,
                    errorMessage = message,
                    statusMessage = null
                )
            }
        }
        withContext(Dispatchers.Main) {
            if (gen == trackGenerationCounter.get() &&
                expectedConnectionGen == connectionGenerationCounter.get()
            ) {
                playerHost?.onDlnaPlaybackStateChanged(isPlaying = false, positionMs = 0L, durationMs = 0L)
                playerHost?.onDlnaCastError(message)
            }
        }
    }

    private fun isCurrentSessionAndTrack(expectedConnGen: Long, expectedTrackGen: Long, expectedUdn: String): Boolean =
        connectionGenerationCounter.get() == expectedConnGen &&
            trackGenerationCounter.get() == expectedTrackGen &&
            _castStateFlow.value.activeDevice?.udn == expectedUdn

    private fun ensureDefaultDeviceOptions(devices: List<DlnaDevice>) {
        val additions = collectMissingDeviceOptions(devices, _castStateFlow.value.deviceOptionsByUdn.keys, prefsStore)
        if (additions.isNotEmpty()) _castStateFlow.update { it.copy(deviceOptionsByUdn = it.deviceOptionsByUdn + additions) }
    }
}
