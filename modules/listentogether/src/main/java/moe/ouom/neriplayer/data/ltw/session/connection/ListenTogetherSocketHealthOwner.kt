package moe.ouom.neriplayer.data.ltw.session.connection

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.api.ltw.ws.LISTEN_TOGETHER_SOCKET_RESPONSE_TIMEOUT_MS
import moe.ouom.neriplayer.api.ltw.ws.shouldReconnectListenTogetherSocket
import moe.ouom.neriplayer.data.model.ltw.session.ListenTogetherConnectionState
import moe.ouom.neriplayer.data.model.ltw.session.ListenTogetherSessionState
import kotlin.time.Duration.Companion.milliseconds

const val LISTEN_TOGETHER_SOCKET_KEEP_ALIVE_INTERVAL_MS = 20_000L

interface ListenTogetherSocketHealthPort {
    fun session(): ListenTogetherSessionState
    fun reconnectEnabled(): Boolean
    fun sendPing(sentAtElapsedMs: Long): Boolean
    fun sendLegacyPing(): Boolean
    fun scheduleReconnect(reason: String)
    fun connectWebSocket()
    fun updateBackgroundKeepAlive(reason: String)
}

class ListenTogetherSocketHealthOwner(
    private val scope: CoroutineScope,
    private val port: ListenTogetherSocketHealthPort,
    private val elapsedRealtimeMs: () -> Long,
    private val wallTimeMs: () -> Long
) {
    private class ClockSample(val wallOffsetMs: Long, val elapsedOffsetMs: Long, val roundTrip: Boolean)

    private var keepAliveJob: Job? = null
    private var foregroundProbeJob: Job? = null
    private var pingSentAtWallMs = 0L
    private var pingSentAtElapsedMs = 0L
    private var clockSyncPingSupported: Boolean? = null
    @Volatile
    var lastMessageAtElapsedMs = 0L
        private set
    @Volatile
    private var clock: ClockSample? = null
    private var connectionStartedAtMs = 0L
    val serverClockOffsetMs: Long get() = clock?.wallOffsetMs ?: 0L
    @Volatile
    var pendingRefreshAfterReconnect = false

    fun noteMessage() {
        lastMessageAtElapsedMs = elapsedRealtimeMs()
    }

    internal fun serverNowMs(): Long {
        val sample = clock ?: return wallTimeMs()
        return elapsedRealtimeMs() + sample.elapsedOffsetMs
    }

    internal fun onSocketOpened() {
        resetClock()
        noteMessage()
    }

    fun clearLastMessage() {
        lastMessageAtElapsedMs = 0L
    }

    fun sendPing(): Boolean {
        val sentAtElapsedMs = elapsedRealtimeMs()
        if (pingSentAtElapsedMs <= 0L || lastMessageAtElapsedMs > pingSentAtElapsedMs) {
            pingSentAtElapsedMs = sentAtElapsedMs
            pingSentAtWallMs = wallTimeMs()
        }
        return if (clockSyncPingSupported == false) port.sendLegacyPing() else port.sendPing(sentAtElapsedMs)
    }

    fun onPong(serverNowMs: Long?, echoedSentAtElapsedMs: Long?) {
        val nowElapsedMs = elapsedRealtimeMs()
        val nowWallMs = wallTimeMs()
        val echoedElapsedMs = validEchoedElapsed(echoedSentAtElapsedMs)
        val sentAtElapsedMs = echoedElapsedMs ?: pingSentAtElapsedMs
        val sentAtWallMs = sentWallTimeForPong(echoedElapsedMs, nowWallMs, nowElapsedMs)
        updateOffset(serverNowMs, sentAtWallMs, sentAtElapsedMs, nowWallMs, nowElapsedMs, "pong")
    }

    private fun sentWallTimeForPong(echoedElapsedMs: Long?, nowWallMs: Long, nowElapsedMs: Long): Long =
        echoedElapsedMs?.let { nowWallMs - (nowElapsedMs - it) } ?: pingSentAtWallMs

    private fun validEchoedElapsed(value: Long?): Long? = value?.takeIf { it > 0L }

    fun onServerMessage(serverNowMs: Long?, reason: String) {
        updateOffset(serverNowMs, 0L, 0L, wallTimeMs(), elapsedRealtimeMs(), reason)
    }

    fun onRoundTrip(serverNowMs: Long?, sentAtWallMs: Long, sentAtElapsedMs: Long, reason: String) {
        updateOffset(serverNowMs, sentAtWallMs, sentAtElapsedMs, wallTimeMs(), elapsedRealtimeMs(), reason)
    }

    // HTTP 回包和新连接可能同时到达，旧连接的样本不能在重置后重新生效
    @Synchronized
    private fun updateOffset(
        serverNowMs: Long?,
        sentAtWallMs: Long,
        sentAtElapsedMs: Long,
        nowWallMs: Long,
        nowElapsedMs: Long,
        reason: String
    ) {
        val hasRoundTrip = sentAtWallMs > 0L && sentAtElapsedMs > 0L
        val previous = clock
        // one-way samples omit the network delay, so they only seed the offset before the first round trip
        if (!hasRoundTrip && previous?.roundTrip == true) return
        val sample = offsetSample(serverNowMs, hasRoundTrip, sentAtWallMs, sentAtElapsedMs, nowWallMs, nowElapsedMs, reason)
            ?: return
        clock = blend(previous, sample)
        NPLogger.d(TAG, "updateServerClockOffsetFromRoundTrip(): reason=$reason, offset=$serverClockOffsetMs, sample=${sample.wallOffsetMs}")
    }

    private fun blend(previous: ClockSample?, sample: ClockSample): ClockSample {
        if (previous == null || sample.roundTrip && !previous.roundTrip) return sample
        return ClockSample(
            blendedOffset(previous.wallOffsetMs, sample.wallOffsetMs),
            blendedOffset(previous.elapsedOffsetMs, sample.elapsedOffsetMs),
            sample.roundTrip
        )
    }

    private fun blendedOffset(previous: Long, sample: Long): Long {
        if (previous == 0L) return sample
        return (previous * 7 + sample * 3) / 10
    }

    private fun offsetSample(
        serverNowMs: Long?,
        hasRoundTrip: Boolean,
        sentAtWallMs: Long,
        sentAtElapsedMs: Long,
        nowWallMs: Long,
        nowElapsedMs: Long,
        reason: String
    ): ClockSample? {
        if (serverNowMs == null || serverNowMs <= 0L) return null
        if (!hasRoundTrip) return ClockSample(serverNowMs - nowWallMs, serverNowMs - nowElapsedMs, false)
        if (sentAtElapsedMs < connectionStartedAtMs) return null
        val rtt = nowElapsedMs - sentAtElapsedMs
        if (rtt < 0L) return null
        if (rtt > MAX_RTT_MS) {
            NPLogger.w(TAG, "updateServerClockOffsetFromRoundTrip(): ignore stale sample, reason=$reason, rtt=$rtt")
            return null
        }
        // 在单调时钟上平滑偏移，系统校时不会混入下一次位置估计
        return ClockSample(serverNowMs - sentAtWallMs - rtt / 2, serverNowMs - sentAtElapsedMs - rtt / 2, true)
    }

    fun handleUnsupportedPing(errorMessage: String): Boolean {
        if (!errorMessage.contains("unsupported event type: np_ping", ignoreCase = true)) return false
        clockSyncPingSupported = false
        NPLogger.d(TAG, "socketKeepAlive(): np_ping unsupported, fallback to legacy ping")
        port.sendLegacyPing()
        return true
    }

    fun markPongSupported() {
        clockSyncPingSupported = true
    }

    fun resetProtocolSupport() {
        clockSyncPingSupported = null
    }

    fun resetConnectionTiming() {
        lastMessageAtElapsedMs = 0L
        resetClock()
        resetProtocolSupport()
    }

    @Synchronized
    private fun resetClock() {
        pingSentAtWallMs = 0L
        pingSentAtElapsedMs = 0L
        connectionStartedAtMs = elapsedRealtimeMs()
        clock = null
    }

    fun startKeepAlive() {
        if (keepAliveJob?.isActive == true) return
        NPLogger.d(TAG, "startSocketKeepAlive()")
        keepAliveJob = scope.launch {
            while (isActive) {
                delay((keepAliveTick()).milliseconds)
            }
        }
    }

    private fun keepAliveTick(): Long {
        val session = port.session()
        if (session.connectionState != ListenTogetherConnectionState.CONNECTED) return STATE_RECHECK_INTERVAL_MS
        if (shouldReconnectListenTogetherSocket(
                reconnectEnabled = port.reconnectEnabled(),
                connectionState = session.connectionState,
                lastMessageAtElapsedMs = lastMessageAtElapsedMs,
                lastPingSentAtElapsedMs = pingSentAtElapsedMs,
                nowElapsedMs = elapsedRealtimeMs(),
                responseTimeoutMs = LISTEN_TOGETHER_SOCKET_RESPONSE_TIMEOUT_MS
            )
        ) {
            NPLogger.w(TAG, "socketKeepAlive(): response timeout, scheduling reconnect")
            pendingRefreshAfterReconnect = true
            port.scheduleReconnect("socket_keep_alive_response_timeout")
            return LISTEN_TOGETHER_SOCKET_KEEP_ALIVE_INTERVAL_MS
        }
        if (!sendPing()) {
            NPLogger.w(TAG, "socketKeepAlive(): send failed")
            pendingRefreshAfterReconnect = true
            port.scheduleReconnect("socket_keep_alive_send_failed")
        }
        port.updateBackgroundKeepAlive("socket_keep_alive")
        return LISTEN_TOGETHER_SOCKET_KEEP_ALIVE_INTERVAL_MS
    }

    fun stopKeepAlive() {
        NPLogger.d(TAG, "stopSocketKeepAlive()")
        keepAliveJob?.cancel()
        keepAliveJob = null
    }

    fun scheduleForegroundProbe(roomId: String?, probeStartedAtElapsedMs: Long) {
        foregroundProbeJob?.cancel()
        foregroundProbeJob = scope.launch {
            delay(FOREGROUND_PROBE_TIMEOUT_MS.milliseconds)
            val session = port.session()
            if (!shouldReconnectListenTogetherForegroundSocket(
                    reconnectEnabled = port.reconnectEnabled(),
                    connectionState = session.connectionState,
                    expectedRoomId = roomId,
                    currentRoomId = session.roomId,
                    lastWebSocketMessageAtElapsedMs = lastMessageAtElapsedMs,
                    probeStartedAtElapsedMs = probeStartedAtElapsedMs
                )
            ) return@launch
            NPLogger.w(TAG, "scheduleForegroundSocketProbe(): no websocket response after foreground recovery")
            pendingRefreshAfterReconnect = true
            port.connectWebSocket()
        }
    }

    fun cancelForegroundProbe() {
        foregroundProbeJob?.cancel()
        foregroundProbeJob = null
    }

    private companion object {
        const val TAG = "NERI-ListenTogether"
        const val MAX_RTT_MS = 30_000L
        const val STATE_RECHECK_INTERVAL_MS = 10_000L
        const val FOREGROUND_PROBE_TIMEOUT_MS = 5_000L
    }
}
