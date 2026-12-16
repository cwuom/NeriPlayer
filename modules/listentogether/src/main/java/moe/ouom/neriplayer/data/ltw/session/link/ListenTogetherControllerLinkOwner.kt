package moe.ouom.neriplayer.data.ltw.session.link

import moe.ouom.neriplayer.data.ltw.session.membership.resolveListenTogetherSessionRole
import moe.ouom.neriplayer.data.ltw.session.state.normalized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherStreamResolution
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.ltw.mapping.withStreamUrls
import moe.ouom.neriplayer.data.ltw.playback.authoritativeStreamUrlsForCurrentTrack
import moe.ouom.neriplayer.data.ltw.playback.ListenTogetherAuthoritativeStreamAvailability
import moe.ouom.neriplayer.data.ltw.playback.currentStableKey
import moe.ouom.neriplayer.data.ltw.playback.currentTrack
import moe.ouom.neriplayer.data.ltw.playback.normalizedDirectStreamUrl
import moe.ouom.neriplayer.data.ltw.playback.shouldDeferControllerLinkResolution
import moe.ouom.neriplayer.data.ltw.playback.shouldPublishControllerLinkUnavailable
import moe.ouom.neriplayer.data.ltw.playback.shouldRequestListenTogetherControllerLink
import moe.ouom.neriplayer.data.ltw.playback.shouldRetryControllerLinkResolution
import moe.ouom.neriplayer.data.model.ltw.session.ListenTogetherConnectionState
import moe.ouom.neriplayer.data.model.ltw.message.event.ListenTogetherEvent
import moe.ouom.neriplayer.data.model.ltw.room.ListenTogetherRoomState
import moe.ouom.neriplayer.data.model.ltw.room.ListenTogetherRoomStatuses
import moe.ouom.neriplayer.data.model.ltw.session.ListenTogetherSessionState
import moe.ouom.neriplayer.data.model.ltw.message.socket.ListenTogetherSocketEnvelope
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.common.units.SECOND_MS
import kotlin.time.Duration.Companion.milliseconds

interface ListenTogetherLinkSessionPort {
    fun sessionState(): ListenTogetherSessionState
    fun roomState(): ListenTogetherRoomState?
    fun publish(event: ListenTogetherEvent, reason: String, noteSync: Boolean): Boolean
    fun publishControllerHeartbeat(reason: String)
}

interface ListenTogetherLinkPlaybackPort {
    fun currentSong(): SongItem?
    fun stableKey(song: SongItem): String?
    fun playbackPositionMs(): Long
    fun playbackResolutionPending(): Boolean
    suspend fun resolveShareableStreamUrls(song: SongItem): ListenTogetherStreamResolution
    fun hasUsableLocalDirectStream(track: ListenTogetherTrack): Boolean
}

interface ListenTogetherLinkEventPort {
    fun requestLink(
        stableKey: String,
        currentIndex: Int,
        track: ListenTogetherTrack,
        forceRefresh: Boolean
    ): ListenTogetherEvent

    fun linkReady(
        stableKey: String,
        positionMs: Long,
        streamUrlsOverride: List<String>
    ): ListenTogetherEvent?

    fun linkUnavailable(stableKey: String): ListenTogetherEvent?
}

data class ListenTogetherControllerLinkTiming(
    val requestThrottleMs: Long = 4 * SECOND_MS,
    val playbackResolutionPollMs: Long = 200L,
    val playbackResolutionPollCount: Int = 40,
    val resolutionRetryDelayMs: Long = 2 * SECOND_MS,
    val resolutionAttempts: Int = 3
)

class ListenTogetherControllerLinkOwner(
    private val scope: CoroutineScope,
    private val session: ListenTogetherLinkSessionPort,
    private val playback: ListenTogetherLinkPlaybackPort,
    private val events: ListenTogetherLinkEventPort,
    private val timing: ListenTogetherControllerLinkTiming = ListenTogetherControllerLinkTiming(),
    private val elapsedRealtimeMs: () -> Long
) {
    private val availability = ListenTogetherAuthoritativeStreamAvailability()
    @Volatile
    private var resolveStableKey: String? = null
    @Volatile
    private var resolveJob: Job? = null
    @Volatile
    private var lastRequestedStableKey: String? = null
    @Volatile
    private var lastRequestedAtMs: Long = 0L

    fun cancelPending() {
        resolveJob?.cancel()
        resolveJob = null
        resolveStableKey = null
    }

    fun clear() {
        cancelPending()
        availability.clear()
        lastRequestedStableKey = null
        lastRequestedAtMs = 0L
    }

    fun isUnavailable(roomId: String?, stableKey: String?): Boolean =
        availability.isUnavailable(roomId, stableKey)

    fun clearAvailability() {
        availability.clear()
    }

    private fun isController(snapshot: ListenTogetherSessionState): Boolean =
        resolveListenTogetherSessionRole(
            sessionUserId = snapshot.userUuid,
            fallbackRole = snapshot.role,
            state = session.roomState()
        ) == "controller"

    private fun isConnectedController(): Boolean {
        val snapshot = session.sessionState()
        return snapshot.connectionState == ListenTogetherConnectionState.CONNECTED &&
            isController(snapshot)
    }

    private fun controllerRoomWithSharing(): ListenTogetherRoomState? {
        if (!isConnectedController()) return null
        val room = session.roomState() ?: return null
        return room.takeIf { it.settings.normalized().shareAudioLinks }
    }

    private fun currentStableKey(): String? =
        playback.currentSong()?.let(playback::stableKey)

    private fun matchingCurrentStableKey(room: ListenTogetherRoomState): String? {
        val stableKey = currentStableKey() ?: return null
        return stableKey.takeIf { it == room.currentStableKey() }
    }

    fun maybePublishAfterAudioSharingEnabled(
        previousState: ListenTogetherRoomState?,
        currentState: ListenTogetherRoomState,
        reason: String
    ) {
        if (!audioSharingJustEnabled(previousState, currentState)) return
        val stableKey = matchingCurrentStableKey(currentState) ?: return
        resolveAndPublish(stableKey, "audio_links_enabled:$reason")
    }

    private fun audioSharingJustEnabled(
        previousState: ListenTogetherRoomState?,
        currentState: ListenTogetherRoomState
    ): Boolean = previousState?.settings.normalized().shareAudioLinks == false &&
        currentState.settings.normalized().shareAudioLinks

    fun reconcileAvailability(state: ListenTogetherRoomState) {
        availability.reconcile(
            roomId = state.roomId,
            stableKey = state.currentStableKey(),
            hasAuthoritativeStream = state.authoritativeStreamUrlsForCurrentTrack().isNotEmpty()
        )
    }

    fun markUnavailable(
        state: ListenTogetherRoomState,
        requestedStableKey: String?,
        signalId: String?
    ): Boolean {
        val stableKey = unavailableTarget(state, requestedStableKey) ?: return false
        val confirmed = availability.markUnavailable(state.roomId, stableKey, signalId)
        NPLogger.d(
            TAG,
            "markUnavailable(): roomId=${state.roomId}, stableKey=$stableKey, confirmed=$confirmed"
        )
        return !confirmed && availability.isAwaitingConfirmation(state.roomId, stableKey)
    }

    private fun unavailableTarget(
        state: ListenTogetherRoomState,
        requestedStableKey: String?
    ): String? {
        if (isController(session.sessionState())) return null
        val stableKey = state.currentStableKey() ?: return null
        if (!requestedTargetMatchesCurrent(requestedStableKey, stableKey)) return null
        if (state.authoritativeStreamUrlsForCurrentTrack().isNotEmpty()) return null
        return stableKey
    }

    private fun requestedTargetMatchesCurrent(requestedStableKey: String?, stableKey: String): Boolean {
        val requested = requestedStableKey?.trim() ?: return true
        if (requested.isEmpty()) return true
        return requested == stableKey
    }

    fun maybePublishCurrentLink(reason: String) {
        val roomState = controllerRoomWithSharing() ?: return
        val stableKey = matchingCurrentStableKey(roomState) ?: return
        resolveAndPublish(stableKey, reason)
    }

    fun onLinkRequested(message: ListenTogetherSocketEnvelope) {
        val snapshot = session.sessionState()
        if (!isController(snapshot)) return
        val stableKey = message.requestTrackStableKey ?: message.track?.stableKey ?: return
        NPLogger.d(TAG, "onLinkRequested(): stableKey=$stableKey, requester=${message.causedBy?.userUuid}")
        resolveAndPublish(stableKey, "request:${message.causedBy?.userUuid}")
    }

    fun onResolvedStreamUrlChanged(url: String?) {
        val streamUrl = normalizedDirectStreamUrl(url) ?: return
        val snapshot = session.sessionState()
        if (!hasConnectedSharingRoom(snapshot)) return
        val stableKey = currentStableKey()
        NPLogger.d(TAG, "onResolvedStreamUrlChanged(): roomId=${snapshot.roomId}, stableKey=$stableKey, url=${streamUrl.take(128)}")
        if (stableKey.isNullOrBlank()) {
            session.publishControllerHeartbeat("stream_url_resolved")
        } else {
            resolveAndPublish(stableKey, "stream_url_resolved")
        }
    }

    private fun hasConnectedSharingRoom(snapshot: ListenTogetherSessionState): Boolean =
        !snapshot.roomId.isNullOrBlank() && controllerRoomWithSharing() != null

    private fun publishReadyIfPossible(
        stableKey: String,
        reason: String,
        streamUrlsOverride: List<String> = emptyList()
    ): Boolean {
        if (controllerRoomWithSharing() == null) return false
        if (currentStableKey() != stableKey) return false
        val event = events.linkReady(
            stableKey = stableKey,
            positionMs = playback.playbackPositionMs().coerceAtLeast(0L),
            streamUrlsOverride = streamUrlsOverride
        ) ?: return false
        NPLogger.d(TAG, "publishReadyIfPossible(): reason=$reason, eventId=${event.eventId}, stableKey=$stableKey")
        return session.publish(event, "publish_link_ready:$reason", noteSync = true)
    }

    private fun publishUnavailable(stableKey: String, reason: String): Boolean {
        val event = unavailableEventForCurrentTrack(stableKey) ?: return false
        NPLogger.d(TAG, "publishUnavailable(): reason=$reason, eventId=${event.eventId}, stableKey=$stableKey")
        return session.publish(event, "publish_link_unavailable:$reason", noteSync = true)
    }

    private fun unavailableEventForCurrentTrack(stableKey: String): ListenTogetherEvent? {
        if (controllerRoomWithSharing()?.currentStableKey() != stableKey) return null
        return events.linkUnavailable(stableKey)
    }

    fun maybeRequest(
        state: ListenTogetherRoomState,
        causeType: String?,
        force: Boolean = false,
        bypassThrottle: Boolean = false
    ) {
        val targetTrack = requestTarget(state, force) ?: return
        val stableKey = targetTrack.stableKey
        if (!shouldRequestListenTogetherControllerLink(
                force = force,
                controllerLinkUnavailable = availability.isUnavailable(state.roomId, stableKey)
            )
        ) return
        val nowElapsedMs = elapsedRealtimeMs()
        if (requestIsThrottled(stableKey, nowElapsedMs, bypassThrottle)) {
            NPLogger.d(TAG, "maybeRequest(): throttled, stableKey=$stableKey, causeType=$causeType")
            return
        }
        val event = events.requestLink(
            stableKey = stableKey,
            currentIndex = state.currentIndex,
            track = targetTrack.withStreamUrls(emptyList()),
            forceRefresh = force
        )
        lastRequestedStableKey = stableKey
        lastRequestedAtMs = nowElapsedMs
        NPLogger.d(TAG, "maybeRequest(): causeType=$causeType, eventId=${event.eventId}, stableKey=$stableKey")
        session.publish(event, "request_controller_link:$causeType", noteSync = false)
    }

    private fun requestTarget(state: ListenTogetherRoomState, force: Boolean): ListenTogetherTrack? {
        if (!isConnectedListener()) return null
        if (!roomAllowsLinkRequest(state)) return null
        val target = state.currentTrack() ?: return null
        if (!force && targetHasDirectStream(target)) return null
        return target.takeIf { it.stableKey.isNotBlank() }
    }

    private fun roomAllowsLinkRequest(state: ListenTogetherRoomState): Boolean =
        state.settings.normalized().shareAudioLinks && state.roomStatus == ListenTogetherRoomStatuses.ACTIVE

    private fun targetHasDirectStream(target: ListenTogetherTrack): Boolean =
        target.hasDirectStream() || playback.hasUsableLocalDirectStream(target)

    private fun isConnectedListener(): Boolean {
        val snapshot = session.sessionState()
        return snapshot.connectionState == ListenTogetherConnectionState.CONNECTED && !isController(snapshot)
    }

    private fun requestIsThrottled(stableKey: String, nowElapsedMs: Long, bypassThrottle: Boolean): Boolean =
        !bypassThrottle && lastRequestedStableKey == stableKey &&
            nowElapsedMs - lastRequestedAtMs < timing.requestThrottleMs

    private fun ListenTogetherTrack.hasDirectStream(): Boolean =
        normalizedDirectStreamUrl(streamUrl) != null ||
            streamUrls.any { normalizedDirectStreamUrl(it) != null }

    fun resolveAndPublish(stableKey: String, reason: String) {
        if (controllerRoomWithSharing() == null) return
        val song = currentSongFor(stableKey) ?: return
        if (isResolving(stableKey)) return
        cancelPending()
        resolveStableKey = stableKey
        launchResolution(song, stableKey, reason)
    }

    private fun currentSongFor(stableKey: String): SongItem? {
        val song = playback.currentSong() ?: return null
        return song.takeIf { playback.stableKey(it) == stableKey }
    }

    private fun isResolving(stableKey: String): Boolean {
        val job = resolveJob ?: return false
        if (!job.isActive) return false
        return resolveStableKey == stableKey
    }

    private fun launchResolution(song: SongItem, stableKey: String, reason: String) {
        resolveJob = scope.launch {
            try {
                resolveLoop(song, stableKey, reason)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                NPLogger.w(TAG, "resolveAndPublish(): failed, stableKey=$stableKey, reason=$reason, error=${error.message}", error)
            } finally {
                if (resolveStableKey == stableKey) {
                    resolveStableKey = null
                    resolveJob = null
                }
            }
        }
    }

    private suspend fun resolveLoop(song: SongItem, stableKey: String, reason: String) {
        for (attempt in 0 until timing.resolutionAttempts) {
            if (!resolveAttempt(song, stableKey, reason, attempt)) return
        }
    }

    private suspend fun resolveAttempt(
        song: SongItem,
        stableKey: String,
        reason: String,
        attempt: Int
    ): Boolean {
        if (!awaitPlaybackResolution(stableKey)) return false
        if (currentStableKey() != stableKey) return false
        val resolution = playback.resolveShareableStreamUrls(song)
        if (resolution.streamUrls.isNotEmpty()) {
            publishResolvedStream(stableKey, reason, resolution.streamUrls)
            return false
        }
        return handleMissingStream(stableKey, reason, attempt, resolution)
    }

    private fun publishResolvedStream(stableKey: String, reason: String, streamUrls: List<String>) {
        if (currentStableKey() != stableKey) return
        publishReadyIfPossible(stableKey, "resolved:$reason", streamUrls)
    }

    private suspend fun handleMissingStream(
        stableKey: String,
        reason: String,
        attempt: Int,
        resolution: ListenTogetherStreamResolution
    ): Boolean {
        if (isPlaybackResolutionPending(stableKey)) return false
        if (shouldRetryControllerLinkResolution(
                attempt = attempt,
                maximumAttempts = timing.resolutionAttempts,
                hasShareableStream = false,
                playbackResolutionPending = false
            )
        ) {
            NPLogger.d(TAG, "resolveAndPublish(): retry, stableKey=$stableKey, attempt=${attempt + 1}/${timing.resolutionAttempts}, previewOnly=${resolution.isPreviewOnly}")
            delay(timing.resolutionRetryDelayMs.milliseconds)
            return true
        }
        if (shouldPublishControllerLinkUnavailable(
                attempt = attempt,
                maximumAttempts = timing.resolutionAttempts,
                hasShareableStream = false,
                playbackResolutionPending = false
            )
        ) publishMissingStream(stableKey, reason, resolution.isPreviewOnly)
        return false
    }

    private fun publishMissingStream(stableKey: String, reason: String, previewOnly: Boolean) {
        if (publishReadyIfPossible(stableKey, "current_stream_fallback:$reason")) return
        NPLogger.w(TAG, "resolveAndPublish(): no shareable stream, stableKey=$stableKey, previewOnly=$previewOnly, reason=$reason")
        publishUnavailable(stableKey, if (previewOnly) "preview_only:$reason" else "unavailable:$reason")
    }

    private fun isPlaybackResolutionPending(stableKey: String): Boolean =
        shouldDeferControllerLinkResolution(
            playbackResolutionPending = playback.playbackResolutionPending(),
            currentTrackStableKey = currentStableKey(),
            requestedStableKey = stableKey
        )

    private suspend fun awaitPlaybackResolution(stableKey: String): Boolean {
        repeat(timing.playbackResolutionPollCount) {
            if (!isPlaybackResolutionPending(stableKey)) return true
            delay(timing.playbackResolutionPollMs.milliseconds)
        }
        return !isPlaybackResolutionPending(stableKey)
    }

    private companion object {
        const val TAG = "NERI-ListenTogether"
    }
}
