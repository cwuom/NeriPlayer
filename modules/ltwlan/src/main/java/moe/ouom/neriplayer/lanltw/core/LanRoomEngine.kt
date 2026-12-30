package moe.ouom.neriplayer.lanltw.core

import moe.ouom.neriplayer.data.model.lan.*
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.lanltw.media.LanPresentationCodec
import moe.ouom.neriplayer.lanltw.protocol.LanCodec

/** Single-owner state machine. The transport never owns playback state. */
class LanRoomEngine(
    val roomId: String, private val roomName: String, private val clock: LanClock,
    initialPermissions: LanPermissions = LanPermissions(),
    private val diagnostic: (String) -> Unit = {},
    private val send: (String, LanMessage) -> Unit
) {
    internal data class InitialQueueCommit(val result: LanQueueEditResult, val currentId: String?)
    private data class Peer(var member: LanMember, var timing: LanPeerTiming = LanPeerTiming(), var seen: Double,
        val liveness: LanPeerLiveness = LanPeerLiveness(60_000.0), var silence: Silence = Silence.NONE) {
        val silent: Boolean get() = silence != Silence.NONE
    }
    /** 没有声音的成员不参与起播：只跳过这一次，或者一直跳过，直到它自己恢复 */
    private enum class Silence { NONE, THIS_START, UNTIL_RESUMED }
    private data class Preparation(val track: ListenTogetherTrack, val position: Double, val playing: Boolean,
        val generation: Long, var deadline: Double, val readyMembers: MutableSet<String> = mutableSetOf(),
        val outputReadyMembers: MutableSet<String> = mutableSetOf(), var armed: Boolean = false,
        val createdAt: Double = 0.0, var transferBudget: LanAudioTransferBudget? = null)
    private val peers = linkedMapOf<String, Peer>()
    private var permissions = initialPermissions
    private var globalVolume = 1f
    private var hostEstablished = false
    private var playback = LanPlayback()
    private var awaitingSource: Preparation? = null
    private var loading: Preparation? = null
    private var revision = 0L
    private var currentStream: LanStreamResource? = null
    private var currentPresentation: LanFileResource? = null
    private var sourceFailure: String? = null
    private var lastRelayRenewal: Pair<String, Double>? = null
    private val queue = LanRoomQueue()
    internal var initialQueueCommit: InitialQueueCommit? = null
        private set
    private var lastTransferBroadcastAt = Double.NEGATIVE_INFINITY
    private fun pendingPreparation() = awaitingSource ?: loading
    private fun displayedPlayback(): LanPlayback = pendingPreparation()?.let {
        LanPlayback(it.track, it.position, false, revision = it.generation, preparing = true, playAfterPreparation = it.playing)
    } ?: playback
    fun snapshot() = LanRoom(roomId, roomName, peers.values.map(::displayedMember), permissions, globalVolume, displayedPlayback(), queue.state)
    // 起播不等静音的成员，界面上也不该写着“正在等待”它
    private fun displayedMember(peer: Peer): LanMember =
        if (peer.silent) peer.member.copy(ready = true, outputReady = true) else peer.member
    internal fun initialQueueResult(requestId: String): LanQueueEditResult? =
        initialQueueCommit?.result?.takeIf { it.requestId == requestId }
            ?: queue.state?.let { LanQueueEditResult(requestId, it.revision, "STALE") }

    fun join(id: String, name: String, host: Boolean, initialVolume: Float = 1f): Boolean {
        if (peers.size >= 16 || name.isBlank() || name.length > 24) return false
        if (host && hostId() != null) return false
        peers[id] = Peer(LanMember(id, name, host, volume = LanRoomPolicy.volume(initialVolume) ?: 0f), seen = clock.nowMs())
        if (host && !hostEstablished) {
            globalVolume = peers.getValue(id).member.volume
            hostEstablished = true
        }
        send(id, LanMessage("WELCOME", protocolVersion = LAN_PROTOCOL_VERSION, clientId = id, room = snapshot()))
        sendQueue(id)
        prepareJoinedPlayback()
        return true
    }
    private fun prepareJoinedPlayback() {
        val pending = loading
        if (pending != null) restartLoading(pending.track, pending.position, pending.playing)
        else if (playback.playing) restartLoading(checkNotNull(playback.track), controlPosition(playback), true)
        else broadcastState()
    }
    fun leave(id: String) {
        if (peers.remove(id) == null) return
        val current = displayedPlayback()
        val track = current.track
        if (track != null) hold(track, controlPosition(current), ++revision)
        else { loading = null; awaitingSource = null }
        broadcastState()
    }
    fun observe(id: String, rtt: Double?, compensation: Double?) {
        val peer = peers[id] ?: return
        peer.seen = clock.nowMs()
        peer.timing.reportRtt(rtt)
        peer.timing.reportCompensation(compensation)
        peer.member = peer.member.copy(rttMs = peer.timing.rtt)
    }

    fun request(id: String, m: LanMessage) {
        val peer = peers[id] ?: return
        peer.seen = clock.nowMs()
        val publication = streamHandlers[m.type]
        if (publication != null) {
            if (peer.member.host) publication(m) else reject(id, "DENIED")
            return
        }
        queueHandlers[m.type]?.let { it(id, peer.member.host, m); return }
        requestControl(id, peer.member.host, m)
    }
    private val streamHandlers: Map<String, (LanMessage) -> Unit> = mapOf(
        "LAN_STREAM_PUBLISHED" to ::streamPublished,
        "LAN_STREAM_FAILED" to ::streamFailed,
        "LAN_RENEW_STREAM" to ::renewStream,
        "LAN_TRACK_FINISHED" to ::streamFinished,
        "LAN_SOURCE_PREPARING" to ::sourcePreparing,
        "LAN_PRESENTATION_PUBLISHED" to ::presentationPublished
    )
    private val queueHandlers: Map<String, (String, Boolean, LanMessage) -> Unit> = mapOf(
        "LAN_QUEUE_EDIT" to ::requestQueueEdit,
        "LAN_TRANSFER_PROGRESS" to { id, _, message -> transferProgress(id, message) }
    )
    private fun requestControl(id: String, host: Boolean, m: LanMessage) {
        when (m.type) {
            "PLAY" -> requestPlay(id, host, m)
            "PAUSE" -> requestPause(id, host)
            "SYNC" -> sync(id, m)
            "AUDIO_SOURCE_READY" -> ready(id, m)
            "LAN_OUTPUT_READY" -> outputReady(id, m)
            "LAN_LOAD_FAILED" -> loadFailed(id, m)
            "LAN_REQUEST_STEP" -> requestStep(id, host, m)
            else -> configure(id, host, m)
        }
    }
    fun tick(): List<String> {
        val now = clock.nowMs()
        val expired = peers.toList().mapNotNull { (id, peer) ->
            when (peer.liveness.check(now, peer.seen)) {
                LanPeerLiveness.Status.PROBE -> { send(id, LanMessage("LIVENESS_PING")); null }
                LanPeerLiveness.Status.EXPIRED -> id
                LanPeerLiveness.Status.HEALTHY -> null
            }
        }
        expired.forEach(::leave)
        pendingPreparation()?.takeIf(::preparationExpired)?.let(::expirePreparation)
        broadcastState()
        return expired
    }
    private fun expirePreparation(pending: Preparation) {
        fail(pending.track, pending.position, "LOAD_TIMEOUT")
    }
    private fun preparationExpired(pending: Preparation): Boolean =
        clock.nowMs() >= (pending.transferBudget?.deadline() ?: pending.deadline)
    private fun loadFailed(id: String, message: LanMessage) {
        // 起播已经不等它，它再报失败也不影响别人；再回一次暂停状态，它又会报一次失败
        if (peers.getValue(id).silent) return
        val pending = loading
        if (pending != null) {
            if (!matchesLoad(pending, message) || (message.revision != null && message.revision != pending.generation)) return
            if (fallsSilent(id, message)) startWithout(id, pending)
            else fail(pending.track, pending.position, streamError(message.code))
            return
        }
        failCommittedPlayback(id, message)
    }
    /**
     * 来电或拔掉耳机的成员没有声音，不会和别人错开，房间不必陪它停下；房主没了声音仍要停。
     * 带修订号的回报说明成员记着这次中断，恢复时会告诉房主；不带的是系统在装载时没让出声，旧版应用自己没有记下，下次起播再问它
     */
    private fun fallsSilent(id: String, message: LanMessage): Boolean {
        val peer = peers.getValue(id)
        if (message.code != "AUDIO_SUSPENDED" || peer.member.host) return false
        peer.silence = if (message.revision == null) Silence.THIS_START else Silence.UNTIL_RESUMED
        return true
    }
    private fun clockOfSilentMember(id: String, request: LanMessage): Boolean =
        request.intent == LAN_SYNC_CLOCK && peers.getValue(id).silent
    private fun returnsFromSilence(id: String): Boolean {
        val peer = peers.getValue(id)
        return peer.silent.also { peer.silence = Silence.NONE }
    }
    private fun startWithout(id: String, pending: Preparation) {
        if (preparationExpired(pending)) return expirePreparation(pending)
        pending.transferBudget?.ready(id)
        if (!pending.armed) finishLoadingIfReady()
        if (!startIfOutputsReady(pending)) broadcastState()
    }
    private fun participants(): Set<String> = peers.filterValues { !it.silent }.keys
    private fun failCommittedPlayback(id: String, message: LanMessage) {
        val track = playback.track ?: return
        if (!playback.playing || !matchesPlayback(message)) return
        if (fallsSilent(id, message)) send(id, pausedState())
        else fail(track, controlPosition(playback), streamError(message.code))
    }
    private fun matchesPlayback(message: LanMessage): Boolean =
        message.revision == playback.revision && message.loadGeneration == playback.revision && matchesCurrentStream(message)
    private fun streamError(code: String?) = code?.takeIf {
        it in setOf("AUDIO_SUSPENDED", "AUDIO_DURATION", "AUDIO_CONTENT", "AUDIO_FORMAT", "MEMORY_LIMIT", "FULL_AUDIO_REQUIRED", "LOAD_TIMEOUT",
            "SOURCE_CHANGED", "LOCAL_READ", "LOCAL_STORAGE", "LOCAL_TRANSFER", LAN_AUDIO_NOT_SEEKABLE)
    } ?: "SOURCE"
    private fun requestPlay(id: String, host: Boolean, m: LanMessage) {
        val current = displayedPlayback()
        val intent = m.intent ?: "PLAY_PAUSE"
        if (intent == "START" || intent == "START_PAUSED") {
            requestInitialPlayback(id, host, current, m)
            return
        }
        if (!rejoinsPlayingRoom(id, intent, current)) controlPlayback(id, host, m, intent, current)
    }
    private fun controlPlayback(id: String, host: Boolean, m: LanMessage, intent: String, current: LanPlayback) {
        val command = if (intent == "RETRY") m.copy(intent = "PLAY_PAUSE") else m
        val decision = LanRoomPolicy.play(host, permissions, current, controlPosition(current), command)
        val error = decision.error
        if (error != null) return reject(id, error)
        val track = requireNotNull(decision.track)
        if (!acceptTrackIntent(id, host, intent, track)) return
        applyPlayIntent(id, intent, track, decision.position)
    }
    /** 静音的成员按播放就是恢复了声音；房间还在放时带上它重新对齐，和“重新同步”一样不需要播放权限 */
    private fun rejoinsPlayingRoom(id: String, intent: String, current: LanPlayback): Boolean {
        if (intent !in setOf("PLAY_PAUSE", "RETRY") || !returnsFromSilence(id)) return false
        prepareJoinedPlayback()
        return current.playing || current.playAfterPreparation
    }
    private fun acceptTrackIntent(id: String, host: Boolean, intent: String, track: ListenTogetherTrack): Boolean {
        if (intent != "NEXT" || selectQueueTrack(track, host)) return true
        reject(id, "SOURCE", "track-selection")
        return false
    }
    private fun requestInitialPlayback(id: String, host: Boolean, current: LanPlayback, message: LanMessage) {
        if (!host || current.track != null) return reject(id, "DENIED")
        if (!matchesInitialSelection(message)) return reject(id, "STALE")
        val decision = LanRoomPolicy.play(true, permissions, current, 0.0, message.copy(intent = "NEXT"))
        val track = decision.track ?: return reject(id, decision.error ?: "SOURCE")
        requestHostStream(id, track, LanRoomPolicy.initialPosition(track, message.trackTimeSeconds), playing = message.intent == "START")
    }
    private fun matchesInitialSelection(message: LanMessage): Boolean {
        val expectedRevision = message.queueRevision ?: return true
        val current = queue.state ?: return expectedRevision == 0L && message.queueCurrentId == null
        return current.revision >= expectedRevision && matchesInitialOccurrence(message)
    }
    private fun matchesInitialOccurrence(message: LanMessage): Boolean {
        val selected = queue.currentEntry() ?: return false
        return selected.id == message.queueCurrentId && selected.track.stableKey == message.track?.stableKey
    }
    private fun applyPlayIntent(id: String, intent: String, track: ListenTogetherTrack, position: Double) {
        if (intent in setOf("PLAY_PAUSE", "RETRY") && resumePending()) return
        if (intent in setOf("PLAY_PAUSE", "SEEK") && canReuseStream()) {
            if (intent == "SEEK") startSeek(track, position) else resumePlayback(track, position)
            return
        }
        requestHostStream(id, track, position, shouldPlay(intent))
    }
    private fun shouldPlay(intent: String): Boolean = intent != "SEEK" || (pendingPreparation()?.playing ?: playback.playing)
    private fun resumePending(): Boolean {
        val pending = pendingPreparation() ?: return false
        if (pending.playing) return true
        val resumed = pending.copy(playing = true)
        if (awaitingSource != null) awaitingSource = resumed else loading = resumed
        broadcastState()
        return true
    }
    private fun canReuseStream(): Boolean = awaitingSource == null && currentStream != null
    private fun startSeek(track: ListenTogetherTrack, position: Double) {
        restartLoading(track, position, shouldPlay("SEEK"))
    }
    private fun resumePlayback(track: ListenTogetherTrack, position: Double) {
        if (!playback.playing) restartLoading(track, position, true)
    }
    private fun requestHostStream(id: String, track: ListenTogetherTrack, position: Double, playing: Boolean) {
        val owner = hostId() ?: return reject(id, "STALE")
        val pending = Preparation(track, position, playing, ++revision, clock.nowMs() + 45_000, createdAt = clock.nowMs())
        hold(track, position, pending.generation)
        currentStream = null; currentPresentation = null
        awaitingSource = pending; sourceFailure = null
        broadcastState()
        send(owner, LanMessage("LAN_HOST_PLAY", track = track, loadGeneration = pending.generation))
    }
    private fun awaitedPublication(message: LanMessage): Preparation? =
        awaitingSource?.takeIf { it.generation == message.loadGeneration }

    private fun streamPublished(m: LanMessage) {
        val pending = awaitedPublication(m) ?: return
        if (fullPreparationExpired(pending)) return expirePreparation(pending)
        val stream = m.streamResource?.takeIf(LanStreamResource::valid)
        if (stream == null) return fail(pending.track, pending.position, "FULL_AUDIO_REQUIRED")
        if (stream.sha256 != null && stream.completeFile() == null) return fail(pending.track, pending.position, "FULL_AUDIO_REQUIRED")
        currentStream = stream.copy(presentation = null)
        currentPresentation = validatedPresentation(stream.presentation)
        startLoading(pending.copy(deadline = bufferingDeadline()))
    }
    private fun startLoading(pending: Preparation) {
        awaitingSource = null
        val prepared = completeLoadingPreparation(pending)
        loading = prepared
        sendToParticipants(loadMessage(prepared))
        broadcastState()
    }
    private fun completeLoadingPreparation(pending: Preparation): Preparation {
        val complete = currentStream?.completeFile() ?: return pending.copy(transferBudget = null)
        peers.values.forEach { it.member = it.member.copy(receivedBytes = 0, totalBytes = complete.byteLength) }
        return pending.copy(transferBudget = LanAudioTransferBudget(clock.nowMs(), participants()))
    }
    private fun restartLoading(track: ListenTogetherTrack, position: Double, playing: Boolean) {
        val pending = Preparation(track, position, playing, ++revision, bufferingDeadline(), createdAt = clock.nowMs())
        hold(track, position, pending.generation)
        sourceFailure = null
        startLoading(pending)
    }
    private fun bufferingDeadline(): Double = clock.nowMs() + PREPARATION_TIMEOUT_MS
    private fun sourcePreparing(message: LanMessage) {
        val pending = awaitedPublication(message) ?: return
        if (message.completeAudio != true || pending.transferBudget != null) return
        pending.transferBudget = LanAudioTransferBudget(pending.createdAt, listOfNotNull(hostId()))
    }
    private fun transferProgress(id: String, message: LanMessage) {
        val pending = pendingPreparation() ?: return
        if (pending.armed || !matchesTransfer(id, pending, message)) return
        val counts = advanceTransferProgress(id, pending, message) ?: return
        updateTransferMember(id, counts.first, counts.second)
        broadcastTransferProgress()
    }
    private fun advanceTransferProgress(id: String, pending: Preparation, message: LanMessage): Pair<Long, Long>? {
        val budget = pending.transferBudget ?: return null
        val bytes = message.receivedBytes ?: return null
        val total = message.totalBytes ?: return null
        if (!budget.report(id, bytes, total, clock.nowMs())) return null
        return bytes to total
    }
    private fun updateTransferMember(id: String, received: Long, total: Long) {
        peers[id]?.let { it.member = it.member.copy(receivedBytes = received, totalBytes = total) }
    }
    private fun matchesTransfer(id: String, pending: Preparation, message: LanMessage): Boolean {
        if (pending.generation != message.loadGeneration) return false
        return if (pending === awaitingSource) matchesSourceTransfer(id, message) else matchesMemberTransfer(pending, message)
    }
    private fun matchesSourceTransfer(id: String, message: LanMessage) = id == hostId() && message.mediaId == null
    private fun matchesMemberTransfer(pending: Preparation, message: LanMessage) =
        currentStream?.sha256 != null && matchesLoad(pending, message)
    private fun broadcastTransferProgress() {
        val now = clock.nowMs()
        if (now - lastTransferBroadcastAt < 250.0) return
        lastTransferBroadcastAt = now
        broadcastState()
    }
    private fun streamFailed(m: LanMessage) {
        val pending = awaitedPublication(m)
        if (pending != null) {
            fail(pending.track, pending.position, streamError(m.code))
            return
        }
        val plan = publishedPlayback(m) ?: return
        val track = plan.track ?: return
        fail(track, controlPosition(plan), streamError(m.code))
    }
    private fun renewStream(message: LanMessage) {
        val plan = publishedPlayback(message) ?: return
        val track = plan.track ?: return
        val position = controlPosition(plan)
        if (!allowRelayRenewal(track.stableKey)) {
            fail(track, position, "SOURCE_CHANGED")
            return
        }
        requestHostStream(checkNotNull(hostId()), track, position, loading?.playing ?: plan.playing)
    }
    private fun allowRelayRenewal(trackKey: String): Boolean {
        val now = clock.nowMs()
        val previous = lastRelayRenewal
        if (previous?.first == trackKey && now - previous.second < 60_000.0) return false
        lastRelayRenewal = trackKey to now
        return true
    }
    private fun presentationPublished(m: LanMessage) {
        val plan = publishedPlayback(m) ?: return
        val resource = validatedPresentation(m.presentationResource) ?: return
        currentPresentation = resource
        broadcast(LanMessage("LAN_PRESENTATION", track = plan.track, mediaId = m.mediaId, presentationResource = resource))
    }
    private fun publishedPlayback(m: LanMessage): LanPlayback? =
        if (awaitingSource == null && matchesCurrentStream(m)) displayedPlayback() else null

    private fun streamFinished(m: LanMessage) {
        val plan = completedPlayback(m) ?: return
        val track = plan.track ?: return
        if (track.stableKey != m.audioSource) return
        m.lastInPlaylist?.let { last ->
            broadcast(LanMessage("LAN_TRACK_BOUNDARY", audioSource = track.stableKey,
                mediaId = m.mediaId, revision = plan.revision, lastInPlaylist = last))
        }
        if (!advanceAfterEnd(m.track, plan)) publishPlan(track, position = 0.0, playing = false, generation = ++revision)
    }

    private fun completedPlayback(message: LanMessage): LanPlayback? {
        val plan = publishedPlayback(message) ?: return null
        if (!plan.playing || message.revision != plan.revision) return null
        return plan
    }

    private fun advanceAfterEnd(next: ListenTogetherTrack?, plan: LanPlayback): Boolean {
        val entry = if (queue.state != null) queue.nextAfterEnd() else null
        val target = if (queue.state != null) entry?.track else next
        if (target == null) return false
        val owner = hostId() ?: return false
        val decision = LanRoomPolicy.play(true, permissions, plan, 0.0, LanMessage("PLAY", intent = "NEXT", track = target))
        val clean = decision.track ?: return false
        if (entry != null) {
            queue.edit(LanQueueEdit("SELECT", queue.state!!.revision, targetId = entry.id), host = true, allowed = true)
            broadcastQueue()
        }
        requestHostStream(owner, clean, position = 0.0, playing = true)
        return true
    }

    private fun validatedPresentation(resource: LanFileResource?): LanFileResource? =
        resource?.takeIf(::validPresentation)
    private fun validPresentation(resource: LanFileResource): Boolean =
        resource.mimeType == "application/json" && resource.valid(LanPresentationCodec.MAX_BYTES)
    private fun loadMessage(pending: Preparation) = LanMessage("ROOM_EVENT",
        event = LanRoomEvent("LOAD_AUDIO_SOURCE",
            track = pending.track, trackTimeSeconds = pending.position, loadGeneration = pending.generation,
            revision = pending.generation, streamResource = currentStream),
        presentationResource = currentPresentation)
    private fun hostId(): String? = peers.entries.firstOrNull { it.value.member.host }?.key
    private fun requestStep(id: String, host: Boolean, m: LanMessage) {
        if (!host && !permissions.seek) return reject(id, "DENIED")
        if (m.audioSource != displayedPlayback().track?.stableKey) return reject(id, "STALE")
        if (m.trackTimeSeconds !in listOf(-1.0, 1.0)) return reject(id, "INVALID")
        val owner = hostId() ?: return reject(id, "STALE")
        send(owner, LanMessage("LAN_HOST_STEP", trackTimeSeconds = m.trackTimeSeconds))
    }
    private fun requestPause(id: String, host: Boolean) {
        if (!host && !permissions.playPause) return reject(id, "DENIED")
        val current = displayedPlayback()
        val track = current.track ?: return
        hold(track, controlPosition(current), ++revision)
        broadcastState()
    }
    private fun requestQueueEdit(id: String, host: Boolean, message: LanMessage) {
        val edit = message.queueEdit ?: return reject(id, "INVALID")
        val previous = displayedPlayback()
        val result = queue.edit(edit, host, permissions.seek)
        result.error?.let {
            acknowledgeQueueEdit(id, edit, queue.state?.revision ?: 0, it)
            reject(id, it, "queue-validation", result.sourceIssue)
            sendQueue(id)
            return
        }
        result.state?.let {
            applyQueueChange(id, edit, result, it, previous)
            acknowledgeQueueEdit(id, edit, it.revision)
        }
    }
    private fun acknowledgeQueueEdit(id: String, edit: LanQueueEdit, queueRevision: Long, code: String? = null) {
        val requestId = edit.requestId?.takeIf(LanCodec::validQueueRequestId) ?: return
        val result = LanQueueEditResult(requestId, queueRevision, code)
        if (edit.type == "INITIAL" && code == null) initialQueueCommit = InitialQueueCommit(result, queue.state?.currentId)
        send(id, LanMessage("LAN_QUEUE_EDIT_RESULT", queueEditResult = result))
    }
    private fun applyQueueChange(id: String, edit: LanQueueEdit, result: LanQueueChange, state: LanQueueState, previous: LanPlayback) {
        broadcastQueue()
        if (edit.type == "INITIAL") { broadcastState(); return }
        if (state.entries.isEmpty()) { clearQueuePlayback(); return }
        if (result.pause) { requestPause(id, host = true); return }
        applyQueueSelection(id, result, state, previous)
    }
    private fun applyQueueSelection(id: String, result: LanQueueChange, state: LanQueueState, previous: LanPlayback) {
        if (!result.play && !result.currentChanged) { broadcastState(); return }
        val track = state.entries.firstOrNull { it.id == state.currentId }?.track ?: return
        requestHostStream(id, track, 0.0, queueSelectionShouldPlay(result, previous))
    }
    private fun queueSelectionShouldPlay(result: LanQueueChange, previous: LanPlayback) =
        result.play || previous.playing || previous.playAfterPreparation
    private fun clearQueuePlayback() {
        loading = null; awaitingSource = null; sourceFailure = null
        playback = LanPlayback(revision = ++revision)
        peers.values.forEach { it.member = it.member.copy(ready = false, outputReady = false) }
        broadcast(LanMessage("LAN_HOLD", revision = revision, loadGeneration = revision, mediaId = currentStream?.mediaId))
        currentStream = null; currentPresentation = null
        broadcastState()
    }
    private fun selectQueueTrack(track: ListenTogetherTrack, host: Boolean): Boolean {
        if (queue.state == null) return true
        val old = queue.state
        if (!queue.selectTrack(track, allowAppend = host)) return false
        if (old != queue.state) broadcastQueue()
        return true
    }
    private fun sendQueue(id: String) { queue.state?.let { send(id, LanMessage("LAN_QUEUE_STATE", queueState = it)) } }
    private fun broadcastQueue() { queue.state?.let { broadcast(LanMessage("LAN_QUEUE_STATE", queueState = it)) } }
    private fun ready(id: String, m: LanMessage) {
        val pending = loading ?: return
        if (!awaitsLoad(id, pending, m)) return
        if (fullPreparationExpired(pending)) return expirePreparation(pending)
        pending.transferBudget?.ready(id)
        val changed = pending.readyMembers.add(id)
        peers[id]?.let { it.member = it.member.copy(ready = true) }
        if (pending.armed && changed) send(id, armMessage(pending)) else finishLoadingIfReady()
        broadcastState()
    }
    private fun outputReady(id: String, m: LanMessage) {
        val pending = matchingOutputPreparation(id, m) ?: return
        if (preparationExpired(pending)) return expirePreparation(pending)
        val peer = peers[id] ?: return
        val compensation = listOfNotNull(m.clientCompensationMs, m.clientNudgeMs).filter(Double::isFinite).maxOrNull()
        peer.timing.reportCompensation(compensation)
        pending.outputReadyMembers.add(id)
        peer.member = peer.member.copy(outputReady = true)
        if (!startIfOutputsReady(pending)) broadcastState()
    }
    private fun startIfOutputsReady(pending: Preparation): Boolean {
        if (!pending.armed || !participants().all(pending.outputReadyMembers::contains)) return false
        loading = null
        publishPlan(pending.track, pending.position, true, pending.generation, committed = true)
        return true
    }
    private fun matchingOutputPreparation(id: String, message: LanMessage): Preparation? {
        val pending = loading ?: return null
        if (!pending.armed || id !in pending.readyMembers || message.revision != pending.generation || !matchesLoad(pending, message)) return null
        return pending
    }
    /** 静音的成员也可能把中断前的那次装载做完，起播已经不等它 */
    private fun awaitsLoad(id: String, pending: Preparation, m: LanMessage) =
        matchesLoad(pending, m) && !peers.getValue(id).silent
    private fun matchesLoad(pending: Preparation, m: LanMessage): Boolean =
        m.loadGeneration == pending.generation && matchesCurrentStream(m)
    private fun fullPreparationExpired(pending: Preparation) =
        pending.transferBudget != null && preparationExpired(pending)
    private fun matchesCurrentStream(m: LanMessage): Boolean = m.mediaId != null && m.mediaId == currentStream?.mediaId
    private fun fail(track: ListenTogetherTrack, position: Double, code: String) {
        val retryPosition = if (code == LAN_AUDIO_NOT_SEEKABLE) 0.0 else position
        hold(track, retryPosition, ++revision)
        sourceFailure = code; currentStream = null; currentPresentation = null
        broadcast(LanMessage("LAN_ERROR", code = code))
        broadcastState()
    }
    private fun hold(track: ListenTogetherTrack, position: Double, generation: Long) {
        loading = null; awaitingSource = null
        playback = LanPlayback(track, position, false, clock.nowMs(), generation)
        peers.values.forEach {
            it.member = it.member.copy(ready = false, outputReady = false, receivedBytes = 0, totalBytes = 0)
            if (it.silence == Silence.THIS_START) it.silence = Silence.NONE
        }
        broadcast(LanMessage("LAN_HOLD", revision = generation, loadGeneration = generation,
            mediaId = currentStream?.mediaId, track = track, trackTimeSeconds = position))
    }
    private fun finishLoadingIfReady() {
        val pending = loading ?: return
        if (!hostReady(pending) || !participants().all(pending.readyMembers::contains)) return
        if (!pending.playing) {
            loading = null
            publishPlan(pending.track, pending.position, false, pending.generation)
            return
        }
        if (pending.armed) return
        pending.transferBudget = null
        pending.armed = true
        pending.deadline = bufferingDeadline()
        sendToParticipants(armMessage(pending))
    }
    private fun armMessage(pending: Preparation) =
        LanMessage("LAN_ARM_PLAYBACK", scheduledAction = LanAction("PLAY", pending.track.stableKey,
            pending.position, pending.track), revision = pending.generation, loadGeneration = pending.generation,
            mediaId = currentStream?.mediaId, streamResource = currentStream, presentationResource = currentPresentation)
    private fun hostReady(pending: Preparation): Boolean =
        hostId()?.let(pending.readyMembers::contains) == true

    private fun publishPlan(track: ListenTogetherTrack, position: Double, playing: Boolean, generation: Long,
        committed: Boolean = false) {
        val at = executeAt(committed)
        if (generation != playback.revision) {
            peers.values.forEach { it.member = it.member.copy(ready = false, outputReady = false) }
        }
        playback = LanPlayback(track, position, playing, at, generation)
        val action = scheduledAction(playback, position, at).copy(loadGeneration = generation.takeIf { committed })
        sendToParticipants(action)
        // 静音的成员停在起播位置，换歌后也能显示正确的歌曲，不会一直显示准备中
        peers.filterValues { it.silent }.keys.forEach { send(it, pausedState()) }
        broadcastState()
    }
    private fun scheduledAction(plan: LanPlayback, position: Double, at: Double): LanMessage {
        val track = checkNotNull(plan.track)
        val action = if (plan.playing) "PLAY" else "PAUSE"
        return LanMessage("SCHEDULED_ACTION", scheduledAction = LanAction(action, track.stableKey, position, track),
            serverTimeToExecute = at, revision = plan.revision, streamResource = currentStream, presentationResource = currentPresentation)
    }
    private fun pausedState() = LanMessage("LAN_PAUSED_STATE", track = playback.track, trackTimeSeconds = playback.positionSeconds,
        revision = playback.revision, streamResource = currentStream, presentationResource = currentPresentation)
    private fun sync(id: String, request: LanMessage) {
        if (staleRefill(request) || clockOfSilentMember(id, request)) return
        val returns = returnsFromSilence(id)
        sourceFailure?.let { reject(id, it); return }
        if (awaitingSource != null) return
        loading?.let { pending ->
            syncPreparingMember(id, request, pending, returns)
            return
        }
        val track = playback.track ?: return
        if (playback.playing) restartLoading(track, controlPosition(playback), true) else syncPausedMember(id, track)
    }
    private fun syncPausedMember(id: String, track: ListenTogetherTrack) {
        if (currentStream != null) send(id, pausedState())
        // 主控重连后，上一轮解析可能已取消，不能向成员发送空音源
        else if (hostId() != null) requestHostStream(id, track, playback.positionSeconds, false)
    }
    private fun syncPreparingMember(id: String, request: LanMessage, pending: Preparation, returns: Boolean) {
        if (returns || request.intent == "REPREPARE") {
            restartLoading(pending.track, pending.position, pending.playing)
            return
        }
        pending.readyMembers.remove(id)
        pending.outputReadyMembers.remove(id)
        peers[id]?.let { it.member = it.member.copy(ready = false, outputReady = false) }
        send(id, loadMessage(pending))
        broadcastState()
    }

    private fun staleRefill(request: LanMessage): Boolean {
        return (request.revision != null && request.revision != revision) ||
            (request.mediaId != null && !matchesCurrentStream(request))
    }

    private fun configure(id: String, host: Boolean, m: LanMessage) {
        if (m.type == "LIVENESS_PONG") return
        if (!host && !memberMayConfigure(id, m)) return reject(id, "DENIED")
        val error = applyConfiguration(m)
        if (error != null) reject(id, error) else broadcastState()
    }
    private fun memberMayConfigure(id: String, m: LanMessage): Boolean = when (m.type) {
        "SET_GLOBAL_VOLUME" -> permissions.volume
        "LAN_MEMBER_VOLUME" -> peers[m.clientId]?.member?.let { permissions.allowsMemberDeviceVolume(id, it) } == true
        else -> false
    }
    private val configurationHandlers: Map<String, (LanMessage) -> String?> = mapOf(
        "LAN_PERMISSIONS" to { setPermissions(it.permissions) },
        "SET_GLOBAL_VOLUME" to { setGlobalVolume(it.volume) },
        "LAN_MEMBER_VOLUME" to { setMemberVolume(it.clientId, it.volume) }
    )
    private fun applyConfiguration(m: LanMessage): String? {
        val handler = configurationHandlers[m.type] ?: return "UNSUPPORTED"
        return handler(m)
    }
    private fun setPermissions(value: LanPermissions?): String? {
        if (value == null) return "INVALID"
        permissions = value; return null
    }
    private fun setGlobalVolume(value: Float?): String? {
        val volume = LanRoomPolicy.volume(value) ?: return "INVALID"
        globalVolume = volume
        peers.values.forEach { it.member = it.member.copy(volume = volume) }
        return null
    }
    private fun setMemberVolume(id: String?, value: Float?): String? {
        val peer = peers[id] ?: return "STALE"
        val volume = LanRoomPolicy.volume(value) ?: return "INVALID"
        peer.member = peer.member.copy(volume = volume)
        return null
    }
    private fun controlPosition(plan: LanPlayback): Double = if (plan.playing)
        LanSchedule.position(plan.positionSeconds, plan.executeAtMs, maxOf(clock.nowMs(), plan.executeAtMs)) else plan.positionSeconds
    private fun executeAt(committed: Boolean = false): Double {
        var maxRtt = 0.0
        var maxCompensation = 0.0
        for (peer in peers.values) {
            maxRtt = maxOf(maxRtt, peer.member.rttMs)
            maxCompensation = maxOf(maxCompensation, peer.timing.compensation)
        }
        val delay = LanSchedule.executionDelay(maxRtt, maxCompensation)
        val safeDelay = if (committed) maxOf(delay, 1000.0, maxCompensation + 600.0) else delay
        return clock.nowMs() + safeDelay
    }
    private fun reject(id: String, code: String, stage: String = "control", detail: String? = null) {
        if (code == "SOURCE") diagnostic("stage=$stage code=SOURCE revision=$revision${detail?.let { " $it" }.orEmpty()}")
        send(id, LanMessage("LAN_ERROR", code = code, intent = "QUEUE_EDIT".takeIf { stage == "queue-validation" }))
    }
    private fun sendToParticipants(message: LanMessage) = participants().forEach { send(it, message) }
    private fun broadcast(message: LanMessage) = peers.keys.toList().forEach { send(it, message) }
    private fun broadcastState() { val state = snapshot(); broadcast(LanMessage("ROOM_EVENT", event = LanRoomEvent("CLIENT_CHANGE", clients = state.members, room = state))) }

    private companion object {
        const val PREPARATION_TIMEOUT_MS = 30_000.0
    }
}
