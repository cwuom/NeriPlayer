package moe.ouom.neriplayer.core.player.dlna.session

import kotlinx.coroutines.flow.MutableStateFlow
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaCastState
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaConnectionStatus
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaDevice
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaTransportState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DlnaCastStateOwnersTest {
    @Test
    fun `facade reads casting state from the installed controller`() {
        val state = MutableStateFlow(DlnaCastState())
        val previous = DlnaCastManager.replaceForTest(DlnaCastController(state))
        try {
            assertFalse(DlnaCastManager.isCastingActive())
            state.value = DlnaCastState(
                activeDevice = DlnaDevice("uuid:test", "Renderer", "http://127.0.0.1/desc.xml", "127.0.0.1"),
                connectionStatus = DlnaConnectionStatus.CONNECTED
            )
            assertTrue(DlnaCastManager.isCastingActive())
        } finally {
            DlnaCastManager.replaceForTest(previous)
        }
    }

    @Test
    fun `connection and track generations advance independently`() {
        val session = DlnaCastSession()

        assertEquals(1L, session.nextConnectionGeneration())
        assertEquals(0L, session.trackGeneration)
        assertEquals(1L, session.nextTrackGeneration())
        assertEquals(2L, session.nextTrackGeneration())
        assertEquals(1L, session.connectionGeneration)

        val handoff = LocalHandoffSnapshot(5_000L, wasPlaying = true)
        session.saveHandoffSnapshot(handoff)
        assertEquals(handoff, session.pendingHandoffSnapshot)
        session.updateDesiredRemotePlaying(false)
        session.markRendererMediaConfirmed(true)
        session.saveHandoffSnapshot(null)
        session.updateCastState { it.copy(connectionStatus = DlnaConnectionStatus.CONNECTED) }

        assertFalse(session.desiredRemotePlaying)
        assertTrue(session.rendererMediaConfirmed)
        assertNull(session.pendingHandoffSnapshot)
        assertEquals(DlnaConnectionStatus.CONNECTED, session.castStateFlow.value.connectionStatus)
        assertEquals(0L, DlnaCastSession().connectionGeneration)
    }

    @Test
    fun `transport sample and play confirmation clear at track end`() {
        val progress = DlnaTransportProgress()

        progress.confirmPlayCommandGeneration(5L)
        progress.recordPlayCommandTime(2_000L)
        progress.recordPlayCommandStart(600L)
        progress.recordLastPlayingSample(700L, 2_100L)
        progress.recordStoppedPoll(true)
        progress.recordStoppedPoll(true)
        progress.recordEndPausedPoll()
        progress.observeTransportState(DlnaTransportState.STOPPED)
        assertEquals(2, progress.consecutiveStoppedPolls)
        assertEquals(1, progress.consecutiveEndPausedPolls)

        progress.recordStoppedPoll(false)
        progress.resetEndPausedPolls()
        progress.clearLastPlayingSample()
        progress.clearPlayCommand()

        assertEquals(0, progress.consecutiveStoppedPolls)
        assertEquals(0, progress.consecutiveEndPausedPolls)
        assertEquals(-1L, progress.playCommandConfirmedGen)
        assertEquals(0L, progress.playCommandSentBootMs)
        assertEquals(0L, progress.playCommandStartPosMs)
        assertEquals(0L, progress.lastPlayingPositionMs)
        assertEquals(0L, progress.lastPlayingSampleMonoMs)
        assertEquals(DlnaTransportState.STOPPED, progress.lastObservedTransportState)
    }

    @Test
    fun `failed seek restores pre-seek playing sample and clears rewind state`() {
        val progress = DlnaTransportProgress()

        // seek 前真实播放采样停在片头 1s，并已出现一次回绕候选
        progress.recordLastPlayingSample(1_000L, 5_000L)
        progress.recordPlayingRewindPoll(0L)
        assertEquals(1, progress.consecutivePlayingRewindPolls)

        // seek 发起：把未确认的目标位置（曲尾 179s）写入基线
        progress.recordLastPlayingPosition(179_000L)
        assertEquals(179_000L, progress.lastPlayingPositionMs)

        // seek 被渲染器拒绝：恢复 seek 前采样 + 清空回绕状态（seekRemote 失败回调的动作）
        progress.recordLastPlayingSample(1_000L, 5_000L)
        progress.resetPlayingRewindPolls()

        assertEquals(1_000L, progress.lastPlayingPositionMs)
        assertEquals(5_000L, progress.lastPlayingSampleMonoMs)
        assertEquals(0, progress.consecutivePlayingRewindPolls)
        assertEquals(-1L, progress.playingRewindCandidatePositionMs)
    }

    @Test
    fun `a pending track seek is read once and only for its own generation`() {
        val seek = DlnaSeekState()

        assertNull(seek.pendingTrackSeekFor(1L))
        seek.deferTrackSeek(9_000L, 2L)

        assertNull("another track's seek is not applied", seek.pendingTrackSeekFor(1L))
        assertEquals(9_000L, seek.pendingTrackSeekFor(2L))
        seek.clearPendingTrackSeek()
        assertNull(seek.pendingTrackSeekFor(2L))
    }

    @Test
    fun `pending seek consumption keeps the latest requested seek intact`() {
        val seek = DlnaSeekState()

        seek.nextSeekSequence()
        seek.recordLatestRequest(4_000L, 1L)
        seek.deferTrackSeek(4_000L, 1L)
        seek.deferPausedSeek(6_000L)

        assertEquals(4_000L, seek.pendingTrackSeekMs)
        assertEquals(1L, seek.pendingTrackSeekGen)
        seek.clearPendingTrackSeek()
        assertNull(seek.pendingTrackSeekMs)
        assertEquals(-1L, seek.pendingTrackSeekGen)
        assertEquals(4_000L, seek.latestRequestedSeekMs)
        assertEquals(1L, seek.latestRequestedSeekGen)
        assertEquals(6_000L, seek.pendingPausedSeekMs)
        assertEquals(1L, seek.seekSequence)

        seek.clearLatestRequest()
        seek.deferPausedSeek(null)
        assertNull(seek.latestRequestedSeekMs)
        assertEquals(-1L, seek.latestRequestedSeekGen)
        assertNull(seek.pendingPausedSeekMs)
    }

    @Test
    fun `pending seek suppresses rewind detection until target is observed or timeout expires`() {
        val seek = DlnaSeekState()

        assertFalse(seek.isSeekInFlight(1_000L))
        assertFalse(seek.matchesPendingSeekTarget(1_000L))

        val seq = seek.nextSeekSequence()
        seek.markSeekRequested(sequence = seq, targetMs = 179_000L, nowMonoMs = 1_000L)

        assertTrue(seek.isSeekInFlight(1_500L))
        // seek 刚发出时渲染器可能仍上报旧位置（例如 1000ms），不能视为已对齐目标
        assertFalse(seek.matchesPendingSeekTarget(1_000L))
        assertTrue(seek.matchesPendingSeekTarget(179_300L))

        // SOAP 仍在途（callTimeout 8s）时，即使超过原 3s 生效窗口也不能提前解除抑制
        assertTrue(seek.isSeekInFlight(5_000L))
        assertTrue(seek.isSeekInFlight(12_000L))

        // SOAP 成功返回后从成功时刻重新计时 3s 生效窗口
        seek.markSeekSoapCompleted(sequence = seq, nowMonoMs = 12_000L)
        assertTrue(seek.isSeekInFlight(14_500L))
        assertFalse(seek.isSeekInFlight(15_500L))
        assertFalse(seek.matchesPendingSeekTarget(179_300L))

        // 从未收到 SOAP 结果（响应丢失）→ 硬超时兜底自动解除
        val seqStale = seek.nextSeekSequence()
        seek.markSeekRequested(sequence = seqStale, targetMs = 0L, nowMonoMs = 20_000L)
        assertTrue(seek.isSeekInFlight(21_000L))
        // 旧序号的完成回调不能解除新 seek 的在途抑制
        seek.markSeekSoapCompleted(sequence = seq, nowMonoMs = 21_500L)
        assertTrue(seek.isSeekInFlight(22_000L))
        assertFalse(seek.isSeekInFlight(36_000L))

        // Seek 失败时显式解除抑制
        val seqFail = seek.nextSeekSequence()
        seek.markSeekRequested(sequence = seqFail, targetMs = 0L, nowMonoMs = 40_000L)
        assertTrue(seek.isSeekInFlight(40_100L))
        seek.clearPendingSeek()
        assertFalse(seek.isSeekInFlight(40_200L))
        assertFalse(seek.matchesPendingSeekTarget(0L))
        assertEquals(seqFail, seek.seekSequence)
    }

    @Test
    fun `overlapping failed seeks roll back to renderer observed progress`() {
        val progress = DlnaTransportProgress()
        val seek = DlnaSeekState()
        val guard = DlnaSeekGuard(progress, seek)

        // 渲染器真实进度停在 1s
        progress.recordLastPlayingSample(1_000L, 5_000L)
        // 第一次 seek 到 179s 只写入乐观 target，不能污染真实采样基线
        val first = guard.begin(179_000L, 6_000L, 1L)
        assertEquals(1_000L, progress.lastObservedPlayingPositionMs)
        // 第二次 seek 到 178s 若从 lastPlayingPositionMs 抓快照就会存下未确认的 179s
        val second = guard.begin(178_000L, 6_100L, 1L)
        assertEquals(1_000L, progress.lastObservedPlayingPositionMs)

        // 旧序号失败不得回滚；最新序号失败必须恢复到 1s 的真实采样
        guard.failed(first)
        assertEquals(178_000L, progress.lastPlayingPositionMs)
        guard.failed(second)
        assertEquals(1_000L, progress.lastPlayingPositionMs)
        assertEquals(5_000L, progress.lastPlayingSampleMonoMs)
        assertEquals(0, progress.consecutivePlayingRewindPolls)
        assertEquals(-1L, progress.playingRewindCandidatePositionMs)
        assertFalse(seek.isSeekInFlight(6_200L))
    }

    @Test
    fun `deferred paused seek arms rewind protection with the same bookkeeping`() {
        val progress = DlnaTransportProgress()
        val seek = DlnaSeekState()
        val guard = DlnaSeekGuard(progress, seek)

        // 暂停态 Seek 被拒绝后，失败回滚把基线恢复到曲尾 179s
        progress.recordLastPlayingSample(179_000L, 1_000L)
        // Play 成功后延期重试 seek 到 0s：必须像直接 seek 一样重新 arm 抑制并清零回绕候选
        val deferred = guard.begin(0L, 2_000L, 1L)
        assertEquals(0L, progress.lastPlayingPositionMs)
        assertEquals(0, progress.consecutivePlayingRewindPolls)
        assertTrue(seek.isSeekInFlight(2_100L))
        assertTrue(seek.matchesPendingSeekTarget(0L))
        assertEquals(0L, progress.playCommandStartPosMs)

        // 延期重试失败：恢复 179s 真实采样并解除抑制；0s/3s 后续采样不会把它拼成曲末回绕
        guard.failed(deferred)
        assertEquals(179_000L, progress.lastPlayingPositionMs)
        assertEquals(1_000L, progress.lastPlayingSampleMonoMs)
        assertFalse(seek.isSeekInFlight(2_200L))
    }

    @Test
    fun `valid zero observation is recorded for rollback without overwriting rewind source`() {
        val progress = DlnaTransportProgress()
        val seek = DlnaSeekState()
        val guard = DlnaSeekGuard(progress, seek)

        // 曲尾采样先冻结了回绕判定基线
        progress.recordLastPlayingSample(179_000L, 1_000L)
        // 成功 seek 到 0 后收到有效 PLAYING/00:00：只更新回滚基线
        progress.recordObservedZeroPosition(2_000L)
        assertEquals(0L, progress.lastObservedPlayingPositionMs)
        assertEquals(2_000L, progress.lastObservedPlayingSampleMonoMs)
        assertEquals(179_000L, progress.lastPlayingPositionMs)

        // 后续 seek 被拒：必须回滚到 0s，而不是旧的 179s
        val next = guard.begin(60_000L, 3_000L, 1L)
        guard.failed(next)
        assertEquals(0L, progress.lastPlayingPositionMs)
        assertEquals(2_000L, progress.lastPlayingSampleMonoMs)
        assertEquals(0, progress.consecutivePlayingRewindPolls)
    }
}
