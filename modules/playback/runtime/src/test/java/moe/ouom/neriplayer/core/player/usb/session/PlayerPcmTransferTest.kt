package moe.ouom.neriplayer.core.player.usb.session

import java.nio.ByteBuffer
import kotlinx.coroutines.flow.MutableStateFlow
import moe.ouom.neriplayer.core.player.usb.transport.UsbExclusiveIoGate
import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveNativeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerPcmTransferTest {
    private var nowMs = 10_000L
    private val native = FakeNative()
    private val gate = UsbExclusiveIoGate().apply { open() }
    private val reports = PlayerPcmReports { nowMs }
    private val state = MutableStateFlow(
        UsbExclusiveNativeState(opened = true, source = "player_pcm", handle = HANDLE, runtimeReport = "opened")
    )
    private val transfer = PlayerPcmTransfer(state, gate, reports, native) { nowMs }

    @Test
    fun `a full write reports progress twice a second and a full report every two seconds`() {
        assertEquals(SIZE, write())
        assertEquals(1, native.reportReads)
        assertEquals(native.completed, state.value.completedAudioFrames)
        assertEquals(RUNNING, state.value.runtimeReport)

        native.completed = 200L
        nowMs += 499L
        write()
        assertEquals(100L, state.value.completedAudioFrames)

        nowMs += 1L
        write()
        assertEquals(200L, state.value.completedAudioFrames)
        assertEquals(1, native.reportReads)

        nowMs += 1_500L
        write()
        assertEquals(2, native.reportReads)
    }

    @Test
    fun `a full queue is reported at once and its frames are kept`() {
        native.accepts = 0
        native.report = FULL_QUEUE

        assertEquals(0, write())

        assertEquals(FULL_QUEUE, state.value.runtimeReport)
        assertEquals(FULL_QUEUE, transfer.reportForWritePlanning(HANDLE))
        assertEquals(native.queued, state.value.queuedAudioFrames)
    }

    @Test
    fun `a full queue and a failing transport are logged apart`() {
        native.accepts = 0
        native.report = FULL_QUEUE
        repeat(2) { write() }
        assertFalse(reports.takeBackpressureLogTurn(nowMs))
        assertTrue(reports.takeShortWriteLogTurn(nowMs))

        nowMs += 5_000L
        native.report = FAILED
        repeat(2) { write() }
        assertFalse(reports.takeShortWriteLogTurn(nowMs))
        assertTrue(reports.takeBackpressureLogTurn(nowMs))
    }

    @Test
    fun `nothing is written while the gate is closed or another session is open`() {
        assertEquals(0, transfer.write(HANDLE + 1, buffer, 0, SIZE, 1f))
        assertFalse(transfer.drain(HANDLE + 1))
        state.value = state.value.copy(opened = false)
        assertEquals(0, write())
        state.value = state.value.copy(opened = true)
        gate.close()
        assertEquals(0, write())
        assertFalse(transfer.drain(HANDLE))

        assertEquals(0, native.writes)
        assertEquals(0, native.drains)
    }

    @Test
    fun `a session closed during the write is not brought back to life`() {
        native.duringWrite = { state.value = UsbExclusiveNativeState(runtimeReport = "closed") }

        write()

        assertEquals(UsbExclusiveNativeState(runtimeReport = "closed"), state.value)
    }

    @Test
    fun `progress of another session counts as nothing`() {
        assertEquals(native.completed, transfer.completedFrames(HANDLE))
        assertEquals(native.queued, transfer.queuedFrames(HANDLE))
        assertEquals(native.free, transfer.freeBytes(HANDLE))
        assertTrue(transfer.drain(HANDLE))

        assertEquals(0L, transfer.completedFrames(HANDLE + 1))
        assertEquals(0L, transfer.queuedFrames(HANDLE + 1))
        assertNull(transfer.freeBytes(HANDLE + 1))
    }

    @Test
    fun `writes are planned with the newest report of the same session`() {
        assertEquals("opened", transfer.reportForWritePlanning(HANDLE))
        reports.remember(HANDLE, RUNNING)
        assertEquals(RUNNING, transfer.reportForWritePlanning(HANDLE))
        reports.remember(HANDLE, " ")
        reports.remember(0L, "ignored")
        assertEquals(RUNNING, transfer.reportForWritePlanning(HANDLE))
        reports.remember(HANDLE + 1, "another session")
        assertEquals("opened", transfer.reportForWritePlanning(HANDLE))
        reports.clear()
        assertEquals("opened", transfer.reportForWritePlanning(HANDLE))
    }

    @Test
    fun `repeated problems are logged once per interval`() {
        assertTrue(reports.takeShortWriteLogTurn(nowMs))
        assertFalse(reports.takeShortWriteLogTurn(nowMs + 999L))
        assertTrue(reports.takeShortWriteLogTurn(nowMs + 1_000L))
        assertTrue(reports.takeBackpressureLogTurn(nowMs))
        assertFalse(reports.takeBackpressureLogTurn(nowMs + 4_999L))
        assertTrue(reports.takeBackpressureLogTurn(nowMs + 5_000L))
    }

    private val buffer = ByteBuffer.allocateDirect(SIZE)

    private fun write() = transfer.write(HANDLE, buffer, 0, SIZE, 1f)

    private class FakeNative : PlayerPcmNative {
        var accepts = SIZE
        var completed = 100L
        var queued = 50L
        var free = 4_096L
        var report = RUNNING
        var duringWrite: () -> Unit = {}
        var writes = 0
        var drains = 0
        var reportReads = 0

        override fun write(handle: Long, buffer: ByteBuffer, offset: Int, size: Int, volume: Float): Int {
            writes++
            duringWrite()
            return minOf(size, accepts)
        }

        override fun drain(handle: Long): Boolean {
            drains++
            return true
        }

        override fun completedFrames(handle: Long) = completed
        override fun queuedFrames(handle: Long) = queued
        override fun freeBytes(handle: Long) = free
        override fun runtimeReport(handle: Long) = report.also { reportReads++ }
    }

    private companion object {
        const val HANDLE = 7L
        const val SIZE = 1_024
        const val RUNNING = "source=player_pcm pcmLevel=1000/288000 running=true transportFailed=false lastError=none"
        const val FULL_QUEUE = "source=player_pcm pcmLevel=288000/288000 running=true transportFailed=false lastError=none"
        const val FAILED = "source=player_pcm pcmLevel=288000/288000 running=true transportFailed=true lastError=transfer_status=5"
    }
}
