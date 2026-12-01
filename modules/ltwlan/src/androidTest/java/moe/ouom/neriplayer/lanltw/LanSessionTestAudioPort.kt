package moe.ouom.neriplayer.lanltw

import kotlin.math.ceil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import moe.ouom.neriplayer.data.model.lan.LanMessage
import moe.ouom.neriplayer.lanltw.core.LanClock
import moe.ouom.neriplayer.lanltw.core.LanNtpEstimator
import moe.ouom.neriplayer.lanltw.playback.LanScheduledAudioPort

// 验证真实传输的握手，不模拟 AudioTrack 或证明实际出声对齐
internal abstract class LanSessionTestAudioPort(private val clock: LanClock) : LanScheduledAudioPort {
    private data class Arm(val revision: Long, val mediaId: String)
    data class PendingCommit(val message: LanMessage, val localDeadlineMs: Double)
    private val estimator = LanNtpEstimator()
    private var generation = 0L
    private var armed: Arm? = null
    val armCount = MutableStateFlow(0)
    val commitCount = MutableStateFlow(0)
    var armResult = true
    var commitResult = true
    var armGate: CompletableDeferred<Unit>? = null
    var commitGate: CompletableDeferred<Unit>? = null
    var commitEntered: CompletableDeferred<PendingCommit>? = null
    var commitCancelled: CompletableDeferred<Double>? = null
    override val outputLatencyMs = 0.0

    protected abstract fun playFixture()
    protected abstract fun pauseFixture()
    protected abstract fun seekFixture(position: Double)

    override suspend fun initializeAudio() = Unit
    override suspend fun resetAudioClock() = estimator.reset()
    override suspend fun receiveProbe(message: LanMessage, receivedAt: Double) = estimator.response(message, receivedAt)

    override suspend fun armAudio(message: LanMessage, offsetMs: Double, nudgeMs: Int): Boolean {
        val identity = identity(message) ?: return false
        val action = message.scheduledAction?.takeIf { it.type == "PLAY" } ?: return false
        val ticket = ++generation
        armed = null
        pauseFixture()
        seekFixture(action.trackTimeSeconds)
        armCount.value++
        armGate?.await()
        if (!armResult || generation != ticket) return false
        armed = identity
        return true
    }

    override suspend fun commitAudio(message: LanMessage, offsetMs: Double, nudgeMs: Int): Boolean {
        val identity = identity(message) ?: return false
        val action = message.scheduledAction?.takeIf { it.type == "PLAY" } ?: return false
        if (identity != armed) return false
        val ticket = generation
        val deadline = (message.serverTimeToExecute ?: return false) - offsetMs - nudgeMs
        commitEntered?.complete(PendingCommit(message, deadline))
        try {
            commitGate?.await()
        } catch (cancelled: CancellationException) {
            commitCancelled?.complete(clock.nowMs())
            throw cancelled
        }
        if (!commitResult || clock.nowMs() > deadline) return false
        awaitDeadline(deadline)
        if (generation != ticket || armed != identity) return false
        seekFixture(action.trackTimeSeconds)
        armed = null
        commitCount.value++
        playFixture()
        return true
    }

    override suspend fun scheduleAudio(message: LanMessage, offsetMs: Double, nudgeMs: Int): Boolean {
        val action = message.scheduledAction?.takeIf { it.type == "PAUSE" } ?: return false
        val ticket = ++generation
        armed = null
        awaitDeadline((message.serverTimeToExecute ?: return false) - offsetMs - nudgeMs)
        if (generation != ticket) return false
        pauseFixture()
        seekFixture(action.trackTimeSeconds)
        return true
    }

    override fun cancelAudioSchedule() {
        generation++
        armed = null
        pauseFixture()
    }

    override fun changeAudioNudge(value: Int, delta: Int) = Unit

    private suspend fun awaitDeadline(deadline: Double) {
        while (clock.nowMs() < deadline) delay(ceil(deadline - clock.nowMs()).toLong().coerceAtLeast(1))
    }

    private fun identity(message: LanMessage): Arm? {
        val revision = message.revision ?: return null
        val mediaId = message.streamResource?.mediaId ?: return null
        if (message.loadGeneration != revision || (message.mediaId != null && message.mediaId != mediaId)) return null
        return Arm(revision, mediaId)
    }
}
