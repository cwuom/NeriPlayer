package moe.ouom.neriplayer.lanltw.session

import android.content.Context
import android.net.ConnectivityManager
import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.common.concurrent.RequestGeneration
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.lan.*
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.lanltw.core.*
import moe.ouom.neriplayer.lanltw.discovery.LanDiscovery
import moe.ouom.neriplayer.lanltw.media.LanSessionPresentation
import moe.ouom.neriplayer.lanltw.playback.*
import moe.ouom.neriplayer.lanltw.protocol.LanQueueAssembler
import moe.ouom.neriplayer.lanltw.protocol.LanQueueTransfer
import moe.ouom.neriplayer.lanltw.transport.*
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** App-owned facade; all room/session mutations are serialized on Dispatchers.Main. */
class LanSessionManager(
    private val context: Context, http: OkHttpClient, private val playback: LanPlaybackPort,
    private val cloudActive: () -> Boolean, private val saveNudge: (Int) -> Unit,
    private val loadPermissions: suspend () -> LanPermissions = { LanPermissions() },
    private val savePermissions: (LanPermissions) -> Unit = {},
    private val clock: LanClock = LanClock { SystemClock.elapsedRealtimeNanos() / 1_000_000.0 }
) {
    private data class InitialPlayback(val track: ListenTogetherTrack, val position: Double, val playing: Boolean)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val lifecycle = Mutex()
    private val requests = RequestGeneration()
    private val connections = RequestGeneration()
    private val sourceRequests = RequestGeneration()
    private var sourceJob: Job? = null
    private var resolvingSource = false
    private var queueSender: LanQueueSender? = null
    private var connectionInbox: Channel<Pair<LanMessage, Double>>? = null
    private var connectionReceiver: Job? = null
    @VisibleForTesting
    internal fun connectionReceiverForTest(): Job = checkNotNull(connectionReceiver)

    private val serverQueueSenders = mutableMapOf<String, LanQueueSender>()
    private val queueReceiver = LanQueueAssembler()
    private val deferredQueueControls = ArrayDeque<LanMessage>()
    private val initialQueueHandoff = LanInitialQueueHandoff<InitialPlayback>()
    private var fullTransferGeneration: Long? = null
    private var fullTransferMediaId: String? = null
    private var lastWireProgressAt = Double.NEGATIVE_INFINITY
    private var lastWireProgressBytes = -1L
    private val transferProgressGate = LanTransferProgressGate()
    private val clientHttp = http.newBuilder().proxy(java.net.Proxy.NO_PROXY).connectTimeout(5, TimeUnit.SECONDS).readTimeout(0, TimeUnit.MILLISECONDS)
        .callTimeout(0, TimeUnit.MILLISECONDS).pingInterval(0, TimeUnit.SECONDS).build()
    private val keepAlive = LanKeepAlive(context)
    private val presentation = LanSessionPresentation(http, File(context.cacheDir, "lan-local"))
    val discovery = LanDiscovery(context)
    private val mutable = MutableStateFlow(LanSessionState())
    val state: StateFlow<LanSessionState> = mutable.asStateFlow()
    private var sessionScope: CoroutineScope? = null
    private var server: LanWebSocketServer? = null
    private var mediaServer: moe.ouom.neriplayer.lanltw.media.LanMediaServer? = null
    private var engine: LanRoomEngine? = null
    private val serverQueueIngress = LanQueueIngress(clock,
        isMember = { peer -> engine?.snapshot()?.members?.any { it.id == peer } == true },
        send = ::transportQueueMessage,
        dispatch = { peer, message -> engine?.request(peer, message) })
    private var client: LanWebSocketClient? = null
    @VisibleForTesting
    internal fun cancelClientSocketForTest() = checkNotNull(client).cancelSocketForTest()

    private var estimator: LanNtpEstimator? = null
    private var scheduler: LanPlaybackScheduler? = null
    private var offset = 0.0
    private var heartbeat: Job? = null
    private var reconnect: Job? = null
    private var connected = false
    private var sleepingOutput = false
    private var attempts = 0
    @VisibleForTesting
    internal fun setReconnectAttemptsForTest(value: Int) { attempts = value }

    private var pendingPlaybackRevision = -1L
    private var targetUrl = ""
    private var hello = LanMessage("HELLO")
    @VisibleForTesting
    internal fun reconnectRoomIdForTest(): String? = hello.roomId

    @Volatile private var responseAt = 0.0
    private var probeCounter = 0
    private val pendingProbes = linkedMapOf<Pair<Int, Int>, Double>()
    fun audioDiagnostics(): String = (playback as? LanScheduledAudioPort)?.audioDiagnostics() ?: "[]"
    fun restoreNudge(value: Int) { if (!state.value.active) mutable.value = state.value.copy(nudgeMs = value.coerceIn(-2000, 2000)) }
    fun host(name: String) = replaceSession {
        mutable.update { it.copy(hosting = true) }
        val track = playback.currentTrack() ?: error("SOURCE")
        val initial = InitialPlayback(track, playback.positionSeconds(), playback.isPlaying())
        val initialQueue = playback.currentQueue()
        NPLogger.i("LAN-Session", "stage=host-start playing=${initial.playing} queue=${initialQueue?.entries?.size ?: 0}")
        initialQueue?.let(LanQueueTransfer::validateInitial)
        mutable.update { it.copy(preparing = initial.playing) }
        requireStart(name)
        val id = UUID.randomUUID().toString()
        val token = UUID.randomUUID().toString()
        val child = checkNotNull(sessionScope)
        val ticket = requests.capture()
        val files = moe.ouom.neriplayer.lanltw.media.LanMediaServer()
        mediaServer = files
        withContext(Dispatchers.IO) { files.start(30_000, true) }
        playback.hostMediaServer(files)
        val transport = LanWebSocketServer(id, token, clock,
            onJoin = { peer, nickname, host, volume -> child.launch { if (ticket.isCurrent) {
                serverQueueSenders[peer] = LanQueueSender(child, { message ->
                    transportQueueMessage(peer, message); true
                }) { server?.disconnect(peer) }
                if (!host && engine?.snapshot()?.members?.none { it.host } == true) {
                    NPLogger.w("LAN-Session", "stage=member-rejected peer=${peer.take(8)} reason=HOST_NOT_READY")
                    server?.disconnect(peer)
                } else if (engine?.join(peer, nickname, host, volume) != true) {
                    NPLogger.w("LAN-Session", "stage=member-rejected peer=${peer.take(8)} host=$host members=${engine?.snapshot()?.members?.size}")
                    server?.disconnect(peer)
                } else NPLogger.i("LAN-Session", "stage=member-joined peer=${peer.take(8)} host=$host members=${engine?.snapshot()?.members?.size}")
            } } },
            onMessage = { peer, message -> child.launch { if (ticket.isCurrent) {
                if (message.type == "LAN_LOAD_FAILED" || message.type == "LAN_STREAM_FAILED") NPLogger.w("LAN-Session",
                    "stage=member-load-failed peer=${peer.take(8)} type=${message.type} code=${message.code} generation=${message.loadGeneration}")
                if (message.type == "LAN_QUEUE_ACK") message.queueAck?.let { serverQueueSenders[peer]?.acknowledge(it) }
                else if (message.type == "NTP_REQUEST") engine?.observe(peer, message.clientRTT, message.clientCompensationMs)
                else if (!serverQueueIngress.receive(peer, message)) engine?.request(peer, message)
            } } },
            onLeave = { peer -> child.launch { if (ticket.isCurrent) {
                val wasHost = engine?.snapshot()?.members?.any { it.id == peer && it.host } == true
                serverQueueSenders.remove(peer)?.close()
                serverQueueIngress.remove(peer)
                files.revoke(peer)
                engine?.leave(peer)
                NPLogger.i("LAN-Session", "stage=member-left peer=${peer.take(8)} host=$wasHost members=${engine?.snapshot()?.members?.size}")
                if (wasHost) lost()
            } } },
            onFatal = { scope.launch { if (ticket.isCurrent) leave("NETWORK") } })
        server = transport
        engine = LanRoomEngine(id, name.trim(), clock, loadPermissions(),
            diagnostic = { NPLogger.w("LAN-Session", it) }) { peer, message ->
            val outgoing = if (message.type == "WELCOME") message.copy(mediaPort = files.listeningPort, mediaToken = files.grant(peer)) else message
            sendServerMessage(peer, outgoing)
        }
        withContext(Dispatchers.IO) { transport.start() }
        val port = withTimeout(6000) { transport.ready.await() }
        mutable.update { it.copy(port = port) }
        NPLogger.i("LAN-Session", "stage=host-ready port=$port mediaPort=${files.listeningPort}")
        child.launch {
            val address = try {
                withContext(Dispatchers.IO) { lanHostAddress(context.getSystemService(ConnectivityManager::class.java)) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                NPLogger.w("LAN-Session", "stage=host-address-failed port=$port", error)
                return@launch
            }
            if (address.isEmpty()) NPLogger.w("LAN-Session", "stage=host-address-missing port=$port")
            if (ticket.isCurrent) mutable.update { it.copy(address = address) }
        }
        discovery.advertise(id, name.trim(), port) { scope.launch { if (ticket.isCurrent) reportError("DISCOVERY") } }
        child.launch { while (isActive) {
            delay(2500)
            transport.expireHandshakes()
            serverQueueIngress.expire()
            engine?.tick()?.forEach { peer ->
                NPLogger.w("LAN-Session", "stage=member-expired peer=${peer.take(8)} reason=NO_HEARTBEAT")
                serverQueueIngress.remove(peer); transport.disconnect(peer)
            }
            keepAlive.renew()
        } }
        targetUrl = "http://127.0.0.1:$port/ws"
        hello = LanMessage("HELLO", protocolVersion = LAN_PROTOCOL_VERSION, roomId = id, name = name.trim(), hostToken = token)
        initialQueueHandoff.begin(initial, initialQueue?.let(::initialQueueEdit))
        connect()
    }
    private fun initialQueueEdit(queue: LanQueueState): LanQueueEdit? {
        if (queue.entries.isEmpty()) return null
        return LanQueueEdit("INITIAL", tracks = queue.entries.map { it.track },
            currentIndex = queue.entries.indexOfFirst { it.id == queue.currentId }.coerceAtLeast(0),
            repeatMode = queue.repeatMode, shuffleEnabled = queue.shuffleEnabled, requestId = UUID.randomUUID().toString())
    }
    fun join(address: String, roomId: String?, name: String) = replaceSession {
        requireStart(name)
        val url = (if (address.contains("://")) address.replace("ws://", "http://") else "http://$address").toHttpUrlOrNull() ?: error("ADDRESS")
        if (url.scheme != "http" || url.username.isNotEmpty() || url.password.isNotEmpty()) error("ADDRESS")
        targetUrl = url.newBuilder().encodedPath("/ws").query(null).fragment(null).build().toString()
        hello = LanMessage("HELLO", protocolVersion = LAN_PROTOCOL_VERSION, roomId = roomId, name = name.trim())
        mutable.value = state.value.copy(address = url.host, port = url.port)
        NPLogger.i("LAN-Session", "stage=join-start target=${url.host}:${url.port} discovered=${roomId != null}")
        connect()
    }
    private suspend fun requireStart(name: String) {
        if (name.isBlank() || name.trim().length > 24) error("NAME")
        if (cloudActive()) error("CLOUD_ACTIVE")
        if (!playback.supported()) error("OUTPUT")
        val progressTicket = requests.capture()
        playback.watchTransferProgress { received, total, stillCurrent -> transferProgressGate.dispatch(scope, stillCurrent) {
            if (progressTicket.isCurrent) {
                mutable.update { it.copy(receivedBytes = received, totalBytes = total) }
                reportTransferProgress(received, total)
            }
        } }
        playback.watchAudioFailure { code -> scope.launch { if (progressTicket.isCurrent) audioFailed(code) } }
        playback.watchHostTrackEnd { next, last ->
            if (progressTicket.isCurrent && connected && state.value.hosting) sendTrackFinished(next, last)
        }
        playback.watchRelayInvalidation { mediaId, reason -> scope.launch {
            if (progressTicket.isCurrent && state.value.hosting && connected) {
                val command = if (reason == "LOCAL_STORAGE") "LAN_STREAM_FAILED" else "LAN_RENEW_STREAM"
                send(LanMessage(command, mediaId = mediaId, code = reason))
            }
        } }
        playback.watchPlaybackRefill { mediaId ->
            val current = state.value
            val plan = current.room?.playback
            val player = scheduler ?: return@watchPlaybackRefill
            val activePlan = progressTicket.isCurrent && connected && !playback.isPlaying() && !current.audioSuspended &&
                plan?.playing == true && player.playbackRevision == plan.revision && player.mediaId == mediaId
            if (activePlan) send(LanMessage("SYNC", mediaId = mediaId, revision = player.playbackRevision,
                trackTimeSeconds = playback.positionSeconds(), bufferedUntilSeconds = playback.bufferedUntilSeconds))
        }
        playback.begin(::requestPlayback) { leave("SERVICE_STOPPED") }
        playback.watchQueueCommands { edit -> if (progressTicket.isCurrent) {
            initialQueueHandoff.offer(edit)?.let(::requestQueueEdit)
        } }
        (playback as? LanScheduledAudioPort)?.let { it.initializeAudio(); it.resetAudioClock() }
        playback.watchMediaVolume { value ->
            val self = state.value.selfId
            val previous = state.value.room?.members?.find { it.id == self }?.volume
            if (connected && self != null && previous != null && kotlin.math.abs(value - previous) > .001f) {
                send(LanMessage("LAN_MEMBER_VOLUME", clientId = self, volume = value))
            }
        }
    }
    private fun replaceSession(block: suspend () -> Unit) {
        val ticket = requests.advance()
        scope.launch {
            lifecycle.withLock {
                stopResources()
                if (!ticket.isCurrent) return@withLock
                try {
                    sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
                    mutable.value = LanSessionState(phase = "CONNECTING", nudgeMs = state.value.nudgeMs)
                    if (playback !is LanScheduledAudioPort) estimator = LanNtpEstimator().also { it.reset() }
                    keepAlive.acquire()
                    scheduler = LanPlaybackScheduler(checkNotNull(sessionScope), playback, clock, { offset },
                        { state.value.nudgeMs }, { state.value.synced }, ::send, ::reportError, ::clearError, ::resolvePresentation,
                        onUnseekableAction = { audioFailed(LAN_AUDIO_NOT_SEEKABLE) },
                        interrupted = { state.value.audioSuspended && !sleepingOutput && !state.value.hosting })
                    block()
                } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
                    NPLogger.w("LAN-Session", "stage=start-failed hosting=${state.value.hosting} code=TIMEOUT", timeout)
                    stopResources(); mutable.value = LanSessionState(nudgeMs = state.value.nudgeMs, error = "NETWORK")
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) {
                    NPLogger.w("LAN-Session", "stage=start-failed hosting=${state.value.hosting}", error)
                    stopResources()
                    mutable.value = LanSessionState(nudgeMs = state.value.nudgeMs,
                        error = error.message?.takeIf { it in ERRORS } ?: "NETWORK")
                }
            }
        }
    }
    private fun connect() {
        val connectionTicket = connections.advance()
        val child = sessionScope ?: return
        val ticket = requests.capture()
        closeConnectionInbox()
        val incoming = Channel<Pair<LanMessage, Double>>(128)
        connectionInbox = incoming
        connectionReceiver = child.launch {
            try { for ((m, receivedAt) in incoming) { if (ticket.isCurrent && connectionTicket.isCurrent) receive(m, receivedAt) } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                NPLogger.w("LAN-Session", "stage=receive-failed current=${ticket.isCurrent && connectionTicket.isCurrent}", error)
                if (ticket.isCurrent && connectionTicket.isCurrent) leave("NETWORK")
            }
        }
        val transport = LanWebSocketClient(clientHttp, clock)
        queueSender?.close()
        queueReceiver.clear(); deferredQueueControls.clear()
        queueSender = LanQueueSender(child, transport::send) { code ->
            if (ticket.isCurrent && connectionTicket.isCurrent) {
                if (code == "NETWORK") lost() else queueSendFailed(code)
            }
        }
        client?.close(); client = transport
        transport.connect(targetUrl, hello.copy(volume = playback.mediaVolume()), onOpen = {}, onMessage = { m, time ->
            // 在传输层收到回包时更新心跳，避免后续消息排队影响超时判断
            if (ticket.isCurrent && connectionTicket.isCurrent) responseAt = time
            if (!incoming.trySend(m to time).isSuccess) scope.launch { if (ticket.isCurrent && connectionTicket.isCurrent && client === transport) {
                NPLogger.w("LAN-Session", "stage=inbox-overflow type=${m.type}")
                lost()
            } }
        }, onFailure = { scope.launch { incoming.close(); if (ticket.isCurrent && connectionTicket.isCurrent && client === transport) lost() } },
            onRoomClosed = { scope.launch {
                incoming.close()
                if (ticket.isCurrent && connectionTicket.isCurrent && client === transport) {
                    NPLogger.i("LAN-Session", "stage=room-closed-by-host")
                    leave()
                }
            } })
        child.launch { delay(6000); if (!connected && client === transport) {
            NPLogger.w("LAN-Session", "stage=connect-timeout attempts=$attempts")
            lost()
        } }
    }
    private suspend fun receive(m: LanMessage, receivedAt: Double) {
        if (deferQueueControl(m)) return
        when (m.type) {
            "WELCOME" -> welcome(m)
            "ROOM_EVENT" -> roomEvent(m)
            "NTP_RESPONSE" -> ntp(m, receivedAt)
            "LAN_HOLD" -> holdPlayback(m)
            "LAN_ARM_PLAYBACK" -> { clearTransferProgress(); if (!state.value.audioSuspended || sleepingOutput) scheduler?.arm(m) else rejectSuspendedPlayback(m) }
            "SCHEDULED_ACTION" -> { clearTransferProgress(); if (!state.value.audioSuspended || sleepingOutput || m.scheduledAction?.type != "PLAY") scheduler?.schedule(m) else rejectSuspendedPlayback(m) }
            "LAN_TRACK_BOUNDARY" -> receiveTrackBoundary(m)
            "LAN_PAUSED_STATE" -> stayPaused(m)
            "LAN_ERROR" -> if (m.intent == "QUEUE_EDIT") queueError(m.code ?: "INVALID") else roomError(m.code ?: "NETWORK")
            "LIVENESS_PING" -> send(LanMessage("LIVENESS_PONG"))
            "LAN_HOST_PLAY" -> if (state.value.hosting &&
                (m.queueRevision == null || (m.loadGeneration ?: -1) >= (state.value.room?.playback?.revision ?: 0))) publishStream(m)
            "LAN_HOST_STEP" -> if (state.value.hosting) playback.step(if (m.trackTimeSeconds == -1.0) -1 else 1)
            "LAN_PRESENTATION" -> scheduler?.presentation(m)
            "LAN_QUEUE_STATE" -> receiveQueueState(m)
            "LAN_QUEUE_CHUNK" -> receiveQueueChunk(m, receivedAt)
            "LAN_QUEUE_ACK" -> m.queueAck?.let { queueSender?.acknowledge(it) }
            "LAN_QUEUE_EDIT_RESULT" -> m.queueEditResult?.let(::queueEditResult)
        }
    }
    private fun rejectSuspendedPlayback(message: LanMessage) {
        send(LanMessage("LAN_LOAD_FAILED", revision = message.revision, loadGeneration = message.loadGeneration,
            mediaId = message.streamResource?.mediaId, code = "AUDIO_SUSPENDED"))
    }
    private fun holdPlayback(message: LanMessage) {
        val generation = message.revision ?: return
        if (generation < (scheduler?.playbackRevision ?: -1)) return
        clearTransferProgress()
        deferredQueueControls.removeAll { control ->
            (control.revision ?: control.loadGeneration ?: control.event?.revision ?: Long.MAX_VALUE) < generation
        }
        if (resolvingSource) {
            sourceRequests.advance()
            sourceJob?.cancel()
            resolvingSource = false
        }
        scheduler?.hold(message)
    }
    private fun queueError(code: String) {
        NPLogger.w("LAN-Session", "stage=queue-edit-rejected code=$code queueRevision=${state.value.room?.queue?.revision}")
        mutable.update { it.copy(error = if (code == "SOURCE") "QUEUE_SOURCE" else code,
            preparing = it.preparing && it.room?.playback?.track != null) }
    }

    private fun roomError(code: String) {
        if (code == "VERSION") { leave(code); return }
        if (canRetryPlayback(code)) {
            clearTransferProgress()
            sourceRequests.advance()
            sourceJob?.cancel()
            resolvingSource = false
            scheduler?.close()
        }
        reportError(code)
    }
    private fun audioFailed(code: String) {
        if (!state.value.active) return
        if (code == "SLEEP_TIMER") {
            if (state.value.audioSuspended) return
            mutable.update { it.copy(audioSuspended = true) }
            NPLogger.i("LAN-Session", "stage=output-muted reason=SLEEP_TIMER hosting=${state.value.hosting}")
            sleepingOutput = true
            playback.muteHostForSleep(true)
            return
        }
        if (code == "AUDIO_SUSPENDED") { interruptPlayback(); return }
        if (code in FATAL_AUDIO_ERRORS) { leave(code); return }
        val player = scheduler
        val mediaId = player?.mediaId
        val revision = player?.playbackRevision
        scheduler?.close()
        reportError(code)
        if (mediaId != null && revision != null && revision >= 0) send(LanMessage("LAN_LOAD_FAILED",
            revision = revision, loadGeneration = revision, mediaId = mediaId, code = code))
    }
    private fun interruptPlayback() {
        val current = state.value
        if (current.audioSuspended && !sleepingOutput) return
        val roomMayPlay = current.room?.playback?.let { it.playing || it.preparing } ?: (current.hosting && current.preparing)
        if (!roomMayPlay && !playback.isPlaying() && scheduler?.playScheduled != true) return
        val preparingOutput = current.preparing || current.room?.playback?.preparing == true || scheduler?.playScheduled == true
        val mediaId = scheduler?.mediaId
        val revision = scheduler?.playbackRevision
        sleepingOutput = false
        mutable.update { it.copy(audioSuspended = true) }
        NPLogger.i("LAN-Session", "stage=output-suspended hosting=${current.hosting} preparing=$preparingOutput revision=$revision")
        scheduler?.interruptPlayback()
        if (current.hosting && connected) send(LanMessage("PAUSE"))
        else if (connected && preparingOutput && mediaId != null && revision != null && revision >= 0) {
            send(LanMessage("LAN_LOAD_FAILED", revision = revision, loadGeneration = revision,
                mediaId = mediaId, code = "AUDIO_SUSPENDED"))
        }
    }
    /**
     * 系统在装载时没让本机出声，房间起播时没有算上它。要当成中断记下来，不然通话结束后界面像在播放，
     * 却没有声音，按播放反而会暂停整个房间。旧版房主这时会让整个房间停下，不用记
     */
    private fun stayPaused(message: LanMessage) {
        clearTransferProgress()
        if (state.value.error == "AUDIO_SUSPENDED" && state.value.roomPlays) {
            sleepingOutput = false
            mutable.update { it.copy(audioSuspended = true) }
        }
        scheduler?.paused(message)
    }
    private val LanSessionState.roomPlays: Boolean get() = room?.playback?.let { it.playing || it.playAfterPreparation } == true
    private fun roomEvent(m: LanMessage) {
        val event = m.event ?: return
        event.room?.let(::updateRoom)
        if (event.type == "LOAD_AUDIO_SOURCE") {
            mutable.value = state.value.copy(preparing = true, receivedBytes = 0, totalBytes = 0)
            val resource = event.streamResource
            NPLogger.i("LAN-Session", "stage=load-source generation=${event.loadGeneration} track=${event.track?.stableKey} " +
                "mime=${resource?.mimeType} bytes=${resource?.byteLength} complete=${resource?.completeFile() != null}")
            if (playback.completeSourcePreparation && resource?.completeFile() != null) {
                beginTransferProgress(event.loadGeneration, resource.mediaId)
            } else clearTransferProgress()
            scheduler?.load(m.copy(track = event.track, trackTimeSeconds = event.trackTimeSeconds,
                loadGeneration = event.loadGeneration, revision = event.revision, streamResource = event.streamResource))
        }
    }
    private fun welcome(m: LanMessage) {
        val room = m.room
        if (m.protocolVersion != LAN_PROTOCOL_VERSION || room == null || m.clientId == null) {
            NPLogger.w("LAN-Session", "stage=welcome-rejected remoteVersion=${m.protocolVersion} localVersion=$LAN_PROTOCOL_VERSION hasRoom=${room != null}")
            leave("VERSION"); return
        }
        NPLogger.i("LAN-Session", "stage=connected attempts=$attempts members=${room.members.size} revision=${room.playback.revision} playing=${room.playback.playing}")
        hello = hello.copy(roomId = room.id)
        setMediaEndpoint(m)
        connected = true; attempts = 0; reconnect?.cancel(); responseAt = clock.nowMs()
        pendingPlaybackRevision = -1
        mutable.value = state.value.copy(phase = "SYNCING", selfId = m.clientId, room = room, error = null,
            preparing = room.playback.preparing, pendingPlayback = null)
        updateRoom(room)
        heartbeat?.cancel()
        heartbeat = sessionScope?.launch {
            val liveness = LanPeerLiveness(15_000.0)
            while (isActive) {
                if (liveness.check(clock.nowMs(), responseAt) == LanPeerLiveness.Status.EXPIRED) {
                    NPLogger.w("LAN-Session", "stage=heartbeat-expired silentMs=${(clock.nowMs() - responseAt).toLong()}")
                    lost(); return@launch
                }
                // 时钟探测的回包同时确认连接仍可用
                val group = probeCounter++
                probe(group, 0); delay(25); probe(group, 1)
                delay(if (state.value.synced) 2475 else 25)
            }
        }
        resumeInitialQueue()
    }
    private fun resumeInitialQueue() {
        val upload = initialQueueHandoff.unconfirmedUpload
        if (upload != null) {
            // 房主的引擎保留已提交结果，确认回包丢失时无需重复初始化
            val confirmed = engine?.initialQueueResult(checkNotNull(upload.requestId))
            if (confirmed == null) requestQueueEdit(upload) else initialQueueHandoff.acknowledge(confirmed)
        }
        settleInitialQueue()
    }
    private fun setMediaEndpoint(m: LanMessage) {
        val port = m.mediaPort ?: return
        val token = m.mediaToken ?: return
        playback.mediaEndpoint(targetUrl, port, token)
        presentation.setEndpoint(targetUrl, port, token)
    }
    private fun probe(group: Int, index: Int) {
        if (index == 0 && group % 24 == 0) keepAlive.renew()
        val now = clock.nowMs(); pendingProbes[group to index] = now
        while (pendingProbes.size > 128) pendingProbes.remove(pendingProbes.keys.first())
        send(LanMessage("NTP_REQUEST", t0 = now, probeGroupId = group, probeGroupIndex = index, clientRTT = state.value.rttMs,
            clientCompensationMs = ((playback as? LanScheduledAudioPort)?.outputLatencyMs.orZero() + state.value.nudgeMs).coerceAtLeast(0.0), clientNudgeMs = state.value.nudgeMs.toDouble()))
    }
    private suspend fun ntp(m: LanMessage, receivedAt: Double) {
        val sent = pendingProbes.remove((m.probeGroupId ?: return) to (m.probeGroupIndex ?: return)) ?: return
        val t1 = m.t1 ?: return; val t2 = m.t2 ?: return
        if (m.t0 != sent || t2 < t1) return
        val connection = connections.capture()
        val result = (if (playback is LanScheduledAudioPort) playback.receiveProbe(m, receivedAt) else estimator?.response(m, receivedAt)) ?: return
        if (!connection.isCurrent) return
        val firstSync = result.synced && !state.value.synced
        // 每轮对时都会走到这里，只在同步状态翻转时记录
        if (firstSync) NPLogger.i("LAN-Session", "stage=clock-synced offsetMs=${result.offset} rttMs=${result.rtt}")
        else if (!result.synced && state.value.synced) NPLogger.w("LAN-Session", "stage=clock-unsynced offsetMs=${result.offset} rttMs=${result.rtt}")
        offset = result.offset
        if (result.synced) (playback as? LanScheduledAudioPort)?.updateAudioClock(offset, receivedAt)
        mutable.value = state.value.copy(synced = result.synced, rttMs = result.rtt, phase = if (result.synced) "CONNECTED" else "SYNCING")
        if (firstSync) send(LanMessage("SYNC", intent = LAN_SYNC_CLOCK))
    }
    private fun updateRoom(room: LanRoom) {
        if (room.id != (state.value.room?.id ?: room.id)) return
        if (room.playback.track != null) initialQueueHandoff.playbackObserved()
        mutable.update {
            val newPreparation = room.playback.preparing && room.playback.revision != it.room?.playback?.revision
            val requested = it.pendingPlayback
            val confirmed = requested != null && room.playback.revision > pendingPlaybackRevision &&
                if (requested) room.playback.playing || room.playback.playAfterPreparation
                else !room.playback.playing && !room.playback.preparing
            it.copy(room = room.copy(queue = it.room?.queue),
                preparing = newPreparation || room.playback.preparing || (it.preparing && room.playback.playing),
                pendingPlayback = if (confirmed) null else requested)
        }
        if (state.value.pendingPlayback == null) pendingPlaybackRevision = -1
        val member = room.members.find { it.id == state.value.selfId }
        if (member != null) scheduler?.gain(member.volume.coerceIn(0f, 1f))
    }
    private fun closeConnectionInbox() {
        connectionInbox?.close(); connectionInbox = null
        connectionReceiver?.cancel(); connectionReceiver = null
    }

    @VisibleForTesting
    internal fun loseConnectionForTest() = lost()

    private fun lost() {
        if (sessionScope == null || reconnect?.isActive == true) return
        NPLogger.w("LAN-Session", "stage=connection-lost phase=${state.value.phase} hosting=${state.value.hosting} attempts=$attempts")
        connections.advance(); connected = false; heartbeat?.cancel(); scheduler?.close(); client?.close(); pendingProbes.clear()
        closeConnectionInbox()
        sourceRequests.advance(); sourceJob?.cancel(); sourceJob = null; resolvingSource = false
        initialQueueHandoff.connectionLost()
        playback.queueConnectionLost()
        pendingPlaybackRevision = -1
        clearTransferProgress()
        queueSender?.close(); queueSender = null; queueReceiver.clear(); deferredQueueControls.clear()
        mutable.value = state.value.copy(phase = "RECONNECTING", synced = false, error = "NETWORK", pendingPlayback = null)
        reconnect = sessionScope?.launch {
            if (attempts < 32) attempts++
            keepAlive.renew()
            estimator?.reset(); (playback as? LanScheduledAudioPort)?.resetAudioClock(); offset = 0.0
            val base = (1000 * Math.pow(1.1, (attempts - 1).toDouble())).coerceAtMost(10000.0)
            NPLogger.i("LAN-Session", "stage=reconnect attempt=$attempts baseDelayMs=${base.toLong()}")
            delay((base * (1 + Random.nextDouble() * .15)).toLong())
            connect()
        }
    }
    fun requestPlayback(intent: String, track: ListenTogetherTrack?, position: Double) {
        if (!connected) { reportError("NETWORK"); return }
        val command = if (intent == "TOGGLE") playPauseIntent(state.value, scheduler?.playScheduled == true) else intent
        sendPlaybackRequest(command, track, position)
    }
    private fun requestQueueEdit(edit: LanQueueEdit) {
        if (!connected) { playback.queueConnectionLost(); reportError("NETWORK"); return }
        if (queueSender?.offer(LanMessage("LAN_QUEUE_EDIT", queueEdit = edit)) != true) {
            edit.requestId?.let { id ->
                playback.queueEditResult(LanQueueEditResult(id, state.value.room?.queue?.revision ?: 0, "NETWORK"))
            }
            reportError("NETWORK")
        }
    }
    private fun queueEditResult(result: LanQueueEditResult) {
        if (initialQueueHandoff.acknowledge(result)) settleInitialQueue()
        else playback.queueEditResult(result)
    }
    private fun queueSendFailed(code: String) {
        reportError(code)
        NPLogger.w("LAN-Session", "stage=queue-send-failed code=$code initialUpload=${initialQueueHandoff.unconfirmedUpload != null}")
        val requestId = initialQueueHandoff.unconfirmedUpload?.requestId ?: return
        val revision = engine?.snapshot()?.queue?.revision ?: 0
        queueEditResult(LanQueueEditResult(requestId, revision, code))
    }

    private fun sendServerMessage(peer: String, message: LanMessage) {
        if (message.type == "LAN_QUEUE_STATE") {
            if (serverQueueSenders[peer]?.offer(message) != true) server?.disconnect(peer)
            return
        }
        val stripped = message.copy(room = message.room?.copy(queue = null),
            event = message.event?.let { it.copy(room = it.room?.copy(queue = null)) })
        val queue = engine?.snapshot()?.queue
        val outgoing = LanQueueControlAdmission.reference(stripped, queue)
        transportQueueMessage(peer, outgoing)
    }
    private fun transportQueueMessage(peer: String, message: LanMessage) { server?.sendTo(peer, message) }

    private fun deferQueueControl(message: LanMessage): Boolean {
        return when (LanQueueControlAdmission.decide(message, state.value.room?.queue)) {
            LanQueueControlAdmission.Decision.APPLY -> false
            LanQueueControlAdmission.Decision.STALE -> true
            LanQueueControlAdmission.Decision.WAIT -> {
                if (deferredQueueControls.size >= 16) {
                    NPLogger.w("LAN-Session", "stage=queue-control-overflow type=${message.type} queueRevision=${state.value.room?.queue?.revision}")
                    reportError("NETWORK")
                } else deferredQueueControls.addLast(message)
                true
            }
        }
    }

    private suspend fun receiveQueueChunk(message: LanMessage, receivedAt: Double) {
        val chunk = message.queueChunk ?: return
        if (chunk.kind != "STATE") { reportError("INVALID"); return }
        val received = queueReceiver.accept("server", chunk, receivedAt)
        received.error?.let { reportError(it); return }
        received.ack?.let { send(LanMessage("LAN_QUEUE_ACK", queueAck = it)) }
        received.message?.let { receiveQueueState(it) }
    }

    private suspend fun receiveQueueState(message: LanMessage) {
        val queue = message.queueState ?: return
        val room = state.value.room ?: return
        if (queue.revision < (room.queue?.revision ?: -1)) return
        mutable.update { it.copy(room = it.room?.copy(queue = queue)) }
        playback.sharedQueue(queue)
        settleInitialQueue()
        val pending = deferredQueueControls.toList()
        deferredQueueControls.clear()
        for (control in pending) receive(control, clock.nowMs())
    }

    private fun settleInitialQueue() {
        if (!connected) return
        val confirmed = initialQueueHandoff.takeReady(state.value.room?.queue?.revision ?: 0)
        confirmed.edit?.let(::requestQueueEdit)
        confirmed.initial?.let(::startInitialPlayback)
    }

    private fun startInitialPlayback(initial: InitialPlayback) {
        val authority = engine ?: return
        val room = authority.snapshot()
        val queue = room.queue
        val expectedId = authority.initialQueueCommit?.currentId
        if (room.playback.track != null || (queue != null && (expectedId == null || queue.currentId != expectedId))) {
            initialQueueHandoff.playbackObserved()
            return
        }
        val startPlaying = initial.playing && (!state.value.audioSuspended || sleepingOutput)
        val track = initial.track.forPlaybackRequest()
        send(LanMessage("PLAY", intent = if (startPlaying) "START" else "START_PAUSED", track = track,
            audioSource = track.stableKey, trackTimeSeconds = initial.position, queueRevision = queue?.revision ?: 0,
            queueCurrentId = expectedId))
    }

    private fun ListenTogetherTrack.forPlaybackRequest() =
        copy(streamUrl = null, streamUrls = emptyList(), mediaUri = null, coverUrl = null)

    private fun sendPlaybackRequest(intent: String, track: ListenTogetherTrack?, position: Double) {
        if (intent == "PLAY_PAUSE" && state.value.audioSuspended) {
            // 主控的暂停回包可能仍在路上，恢复时必须重新请求全员播放
            if (state.value.roomPlays && (!state.value.hosting || sleepingOutput)) {
                if (sleepingOutput) resumeLocalOutput() else sync()
                return
            }
            resumeLocalOutput()
        }
        if (intent == "PLAY_PAUSE" && syncUnseekableGuest()) return
        if (intent == "STEP") {
            send(LanMessage("LAN_REQUEST_STEP", audioSource = state.value.room?.playback?.track?.stableKey, trackTimeSeconds = position))
            return
        }
        if (intent == "NEXT" && track == null) {
            NPLogger.w("LAN-Session", "stage=request-track-missing code=SOURCE revision=${state.value.room?.playback?.revision}")
            reportError("SOURCE")
            return
        }
        if (intent == "PAUSE") {
            markPendingPlayback(false)
            send(LanMessage("PAUSE", audioSource = state.value.room?.playback?.track?.stableKey, trackTimeSeconds = playback.positionSeconds()))
            return
        }
        val target = if (intent == "NEXT") track else state.value.room?.playback?.track ?: track
        val clean = target?.forPlaybackRequest()
        val command = if (intent == "PLAY_PAUSE" && canRetryPlayback(state.value.error)) "RETRY" else intent
        if (intent == "PLAY_PAUSE") markPendingPlayback(true)
        send(LanMessage("PLAY", audioSource = clean?.stableKey, intent = command, track = clean, trackTimeSeconds = position))
    }

    private fun markPendingPlayback(playing: Boolean) {
        pendingPlaybackRevision = state.value.room?.playback?.revision ?: -1
        mutable.update { it.copy(pendingPlayback = playing, error = null) }
    }
    private fun sendTrackFinished(next: ListenTogetherTrack?, lastInPlaylist: Boolean) {
        val player = scheduler ?: return
        val mediaId = player.mediaId ?: return
        val key = state.value.room?.playback?.track?.stableKey ?: return
        send(LanMessage("LAN_TRACK_FINISHED", audioSource = key, mediaId = mediaId, revision = player.playbackRevision,
            track = next?.copy(coverUrl = null), lastInPlaylist = lastInPlaylist))
    }
    private fun receiveTrackBoundary(message: LanMessage) {
        val current = state.value
        val plan = current.room?.playback ?: return
        if (current.hosting || plan.revision != message.revision || plan.track?.stableKey != message.audioSource) return
        message.lastInPlaylist?.let(playback::roomTrackEnded)
    }
    private fun syncUnseekableGuest(): Boolean {
        val current = state.value
        if (current.hosting || current.error != LAN_AUDIO_NOT_SEEKABLE) return false
        val plan = current.room?.playback ?: return false
        if (!plan.playing && plan.positionSeconds == 0.0) return false
        sync()
        return true
    }

    private fun publishStream(message: LanMessage) {
        val target = message.track ?: return
        val generation = message.loadGeneration ?: return
        val ticket = sourceRequests.advance()
        sourceJob?.cancel()
        resolvingSource = true
        mutable.update { it.copy(preparing = true, receivedBytes = 0, totalBytes = 0, error = null) }
        if (playback.completeSourcePreparation) {
            beginTransferProgress(generation, null)
            send(LanMessage("LAN_SOURCE_PREPARING", loadGeneration = generation, completeAudio = true))
        }
        sourceJob = sessionScope?.launch {
            val startedAt = clock.nowMs()
            NPLogger.i("LAN-Session", "stage=prepare-start generation=$generation")
            val source = try {
                playback.prepareSharedSource(target, refresh = true)
            } catch (_: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                if (ticket.isCurrent) {
                    NPLogger.w("LAN-Session", "stage=prepare-failed generation=$generation code=LOAD_TIMEOUT elapsedMs=${clock.nowMs() - startedAt}")
                    send(LanMessage("LAN_STREAM_FAILED", loadGeneration = generation, code = "LOAD_TIMEOUT"))
                }
                return@launch
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (!ticket.isCurrent) return@launch
                val code = error.message?.takeIf(::canRetryPlayback) ?: "SOURCE"
                NPLogger.w("LAN-Session", "stage=prepare-failed generation=$generation code=$code " +
                    "exception=${error.javaClass.simpleName} cause=${error.cause?.javaClass?.simpleName} elapsedMs=${clock.nowMs() - startedAt}")
                send(LanMessage("LAN_STREAM_FAILED", loadGeneration = generation, code = code))
                return@launch
            } finally {
                if (ticket.isCurrent) resolvingSource = false
            }
            if (!ticket.isCurrent) return@launch
            NPLogger.i("LAN-Session", "stage=prepare-complete generation=$generation elapsedMs=${clock.nowMs() - startedAt}")
            send(LanMessage("LAN_STREAM_PUBLISHED", loadGeneration = generation, streamResource = source.streamResource))
            publishStreamPresentation(source)
        }
    }
    private suspend fun publishStreamPresentation(source: LanPreparedSource) {
        val mediaId = source.streamResource.mediaId
        try {
            flow {
                source.presentation?.let { emit(it) }
                emitAll(playback.sharedPresentationUpdates(source.track, mediaId))
            }.distinctUntilChanged().collect { value ->
                val resource = publishPresentation(value) ?: return@collect
                currentCoroutineContext().ensureActive()
                send(LanMessage("LAN_PRESENTATION_PUBLISHED", mediaId = mediaId, presentationResource = resource))
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { NPLogger.fallback("LAN-Session", "stage=presentation-updates-stopped track=${source.track.stableKey}", error) }
    }
    private fun beginTransferProgress(generation: Long?, mediaId: String?) {
        transferProgressGate.advance()
        fullTransferGeneration = generation
        fullTransferMediaId = mediaId
        lastWireProgressAt = Double.NEGATIVE_INFINITY
        lastWireProgressBytes = -1
    }
    private fun clearTransferProgress() {
        transferProgressGate.advance()
        fullTransferGeneration = null
        fullTransferMediaId = null
        lastWireProgressAt = Double.NEGATIVE_INFINITY
        lastWireProgressBytes = -1
    }
    private fun reportTransferProgress(received: Long, total: Long) {
        val generation = fullTransferGeneration ?: return
        if (!connected || received <= lastWireProgressBytes) return
        val now = clock.nowMs()
        val completed = total > 0 && received == total
        if (!completed && now - lastWireProgressAt < 250.0) return
        lastWireProgressAt = now
        lastWireProgressBytes = received
        send(LanMessage("LAN_TRANSFER_PROGRESS", loadGeneration = generation, mediaId = fullTransferMediaId,
            receivedBytes = received, totalBytes = total))
    }
    private suspend fun publishPresentation(value: LanSharedPresentation): LanFileResource? {
        val files = mediaServer ?: return null
        return try { presentation.publish(files, value) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { NPLogger.fallback("LAN-Session", "stage=presentation-publish-failed", error); null }
    }
    private suspend fun resolvePresentation(resource: LanFileResource): LanSharedPresentation? =
        withTimeoutOrNull(5000) {
            try { presentation.resolve(resource) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { NPLogger.fallback("LAN-Session", "stage=presentation-fetch-failed bytes=${resource.byteLength}", error); null }
        }

    fun setPermissions(value: LanPermissions) {
        if (!connected || !state.value.hosting) return
        savePermissions(value)
        send(LanMessage("LAN_PERMISSIONS", permissions = value))
    }
    fun setVolume(value: Float, member: String? = null) = send(LanMessage(if (member == null) "SET_GLOBAL_VOLUME" else "LAN_MEMBER_VOLUME", clientId = member, volume = value.coerceIn(0f, 1f)))
    fun nudge(delta: Int) {
        val previous = state.value.nudgeMs; val next = (previous + delta).coerceIn(-2000, 2000)
        if (next == previous) return
        mutable.value = state.value.copy(nudgeMs = next); saveNudge(next); scheduler?.nudgeChanged(next - previous)
    }
    fun sync() {
        resumeLocalOutput()
        // 这次中断已经过去。原因还留着的话，路上那条旧的暂停状态到了，会被 stayPaused 当成新的中断
        mutable.update { if (it.error == "AUDIO_SUSPENDED") it.copy(error = null) else it }
        scheduler?.resetRecovery()
        send(LanMessage("SYNC"))
    }
    private fun resumeLocalOutput() {
        if (state.value.audioSuspended) playback.muteHostForSleep(false)
        sleepingOutput = false
        mutable.update { it.copy(audioSuspended = false) }
    }
    fun reportError(code: String) {
        if (code != "LOADING") {
            NPLogger.w("LAN-Session", "stage=error code=$code phase=${state.value.phase} hosting=${state.value.hosting} " +
                "revision=${scheduler?.playbackRevision} synced=${state.value.synced}")
            pendingPlaybackRevision = -1
        }
        mutable.update {
            if (code == "LOADING") it.copy(error = null, preparing = true)
            else it.copy(error = code, preparing = false, pendingPlayback = null)
        }
    }
    fun clearError() { mutable.update { it.copy(error = null, preparing = false, receivedBytes = 0, totalBytes = 0) } }
    private fun send(message: LanMessage) { if (client?.send(message) != true && state.value.active) lost() }
    fun leave(error: String? = null) {
        if (state.value.active) NPLogger.i("LAN-Session", "stage=leave code=$error phase=${state.value.phase} hosting=${state.value.hosting}")
        requests.advance()
        scope.launch { lifecycle.withLock { stopResources(); mutable.value = LanSessionState(nudgeMs = state.value.nudgeMs, error = error) } }
    }
    private suspend fun stopResources() {
        sleepingOutput = false
        pendingPlaybackRevision = -1
        clearTransferProgress()
        initialQueueHandoff.clear()
        queueSender?.close(); queueSender = null; queueReceiver.clear(); deferredQueueControls.clear()
        closeConnectionInbox()
        serverQueueSenders.values.forEach(LanQueueSender::close); serverQueueSenders.clear()
        serverQueueIngress.clear()
        sourceRequests.advance(); sourceJob?.cancel(); sourceJob = null; resolvingSource = false
        connections.advance(); connected = false; sessionScope?.cancel(); sessionScope = null; heartbeat = null; reconnect = null
        client?.close(); client = null; scheduler?.close(); scheduler = null
        presentation.clear()
        discovery.unregister(); keepAlive.release(); playback.end()
        val oldServer = server; server = null; engine = null
        val oldMediaServer = mediaServer; mediaServer = null
        val oldEstimator = estimator; estimator = null; pendingProbes.clear(); offset = 0.0; attempts = 0
        withContext(NonCancellable) { withContext(Dispatchers.IO) {
            oldServer?.destroyRoom(); oldServer?.stop(1500); oldMediaServer?.stop()
        }; oldEstimator?.close() }
    }
    private fun Double?.orZero(): Double = this ?: 0.0
    companion object {
        private val ERRORS = setOf("SERVICE_STOPPED", "NAME", "ADDRESS", "SOURCE", "OUTPUT", "CLOUD_ACTIVE", "AUDIO_SUSPENDED", "AUDIO_ENGINE", "MEMORY_LIMIT", "AUDIO_FORMAT", "QUEUE_LIMIT")
        private val RETRYABLE_ERRORS = setOf("SOURCE", "AUDIO_SUSPENDED", "AUDIO_DURATION", "AUDIO_CONTENT", "LOAD_TIMEOUT", "MEMORY_LIMIT",
            "FULL_AUDIO_REQUIRED", "AUDIO_FORMAT", "SOURCE_CHANGED", "LOCAL_READ", "LOCAL_STORAGE", "LOCAL_TRANSFER", LAN_AUDIO_NOT_SEEKABLE)
        fun canRetryPlayback(error: String?): Boolean = error in RETRYABLE_ERRORS
        fun playPauseIntent(state: LanSessionState, scheduled: Boolean = false): String {
            val plan = state.room?.playback
            val playRequested = state.pendingPlayback ?: (scheduled || plan?.playing == true || plan?.playAfterPreparation == true)
            return if (playRequested && !state.audioSuspended && !canRetryPlayback(state.error)) "PAUSE" else "PLAY_PAUSE"
        }
        private val FATAL_AUDIO_ERRORS = setOf("OUTPUT", "AUDIO_ENGINE", "SERVICE_STOPPED")
    }
}
