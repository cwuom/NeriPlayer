package moe.ouom.neriplayer.core.player.lan.timing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LanPrerollClockTest {
    @Test fun liveNudgeCapabilityDoesNotDisappearDuringATemporaryQueueLeadShortage() {
        val clock = liveClock()
        val ticket = checkNotNull(clock.plan)
        clock.diagnosedPreroll(ticket, LanPrerollOutputDiagnostics(1_200.0, 28_800, 33_600, 0, 10.0, 10.0))
        assertTrue(clock.liveNudgeSupported(1, 1_200.0))
        assertTrue(clock.canWriteLiveNudge(ticket, 1_200.0))
        assertFalse(clock.canWriteLiveNudge(ticket, 1_200.1))
        clock.diagnosedPreroll(ticket, LanPrerollOutputDiagnostics(1_201.0, 28_848, 33_600, 0, 10.0, 10.0))

        assertTrue(clock.liveNudgeSupported(1, 1_201.0))
        assertFalse(clock.canWriteLiveNudge(ticket, 1_201.0))
        assertTrue(clock.requestLiveNudge(1, 40, 1_201.0))
        assertEquals(20, checkNotNull(clock.liveNudgeRequest(ticket)).initialNudgeMs)
    }

    @Test fun liveNudgeCannotReuseStoppedStaleOrCancelledOutputState() {
        val clock = liveClock()
        val ticket = checkNotNull(clock.plan)
        clock.enableLiveNudge(1, 40)
        assertTrue(clock.requestLiveNudge(1, 0, 1_200.0))
        assertEquals(20, checkNotNull(clock.liveNudgeRequest(ticket)).initialNudgeMs)
        assertFalse(clock.requestLiveNudge(2, 20, 1_200.0))
        assertFalse(clock.requestLiveNudge(1, 2_001, 1_200.0))
        assertFalse(clock.liveNudgeSupported(1, 1_351.0))
        clock.stoppedLivePcmOutput(ticket.outputId)
        assertFalse(clock.liveNudgeSupported(1, 1_200.0))
        assertNull(clock.liveNudgeRequest(ticket))
        clock.cancel()
        assertFalse(clock.requestLiveNudge(1, 20, 1_200.0))
    }

    @Test fun logicalSinkTimeAnchorsPlaybackAfterInputPaddingHasBeenTrimmed() {
        val clock = LanHardwareAudioClock()
        val output = clock.bindOutput()
        assertTrue(clock.armPreroll(1))
        clock.heldPcm(LanHeldPcmDiagnostics(output, 1_000_023_000, 1_000_000_000, 23_000,
            0, 4_096, 1_000_023_000, 0, 4_096, 4, 48_000))
        clock.observedSilentMediaPosition(output, 0, 0, 1_000_000_000)

        val anchor = checkNotNull(clock.freezePrerollMediaAnchor(1, 0))
        assertEquals(0L, anchor.firstPcmUs)
        assertEquals(2_000.0, checkNotNull(anchor.atOrigin(2_000.0, 1_100.0)).firstMusicMs, 0.0)
    }

    @Test fun aFrozenMediaAnchorCannotBeReplacedOrReusedByAnotherOutputGeneration() {
        val clock = LanHardwareAudioClock()
        val oldOutput = clock.bindOutput()
        assertTrue(clock.armPreroll(1))
        clock.observedSilentMediaPosition(oldOutput, 1_706_666, 0, 1_000_000_000)
        val anchor = checkNotNull(clock.freezePrerollMediaAnchor(1, 1_670))
        clock.observedSilentMediaPosition(oldOutput, 1_706_666, 0, 1_000_000_000)
        assertEquals(anchor, clock.freezePrerollMediaAnchor(1, 1_670))
        assertNull(clock.freezePrerollMediaAnchor(2, 1_670))
        assertNull(clock.freezePrerollMediaAnchor(1, 1_671))

        clock.releasedOutput(oldOutput)
        val newOutput = clock.bindOutput()
        assertTrue(clock.armPreroll(2))
        clock.observedSilentMediaPosition(oldOutput, 1_706_666, 0, 1_000_000_000)
        assertNull(clock.freezePrerollMediaAnchor(2, 1_670))
        clock.observedSilentMediaPosition(newOutput, 1_706_666, 0, 1_000_000_000)
        assertEquals(1_706_666L, checkNotNull(clock.freezePrerollMediaAnchor(2, 1_670)).firstPcmUs)
    }

    @Test fun aChangedLogicalMediaAnchorInvalidatesAnUnwrittenOutput() {
        val clock = LanHardwareAudioClock()
        val output = clock.bindOutput()
        assertTrue(clock.armPreroll(1))
        makeReady(clock)
        val ticket = checkNotNull(clock.plan)
        clock.observedSilentMediaPosition(output, 1_706_666, 0, 1_000_000_000)
        checkNotNull(clock.freezePrerollMediaAnchor(1, 1_670))

        clock.observedSilentMediaPosition(output, 1_710_000, 0, 1_000_000_000)

        assertFalse("an unwritten output cannot advance its frozen media anchor", clock.prerollValid(1))
        assertNull(clock.freezePrerollMediaAnchor(1, 1_670))
        assertFalse(clock.requestPrerollCommit(1, 2_000.0, 1_100.0))
        assertNull(clock.requestedCommit(ticket))
    }

    @Test fun aPositiveMediaGapMovesThePcmFrameBoundaryWithoutExtendingOriginLead() {
        val clock = LanHardwareAudioClock()
        val output = clock.bindOutput()
        assertTrue(clock.armPreroll(1))
        makeReady(clock)
        val ticket = checkNotNull(clock.plan)
        clock.observedSilentMediaPosition(output, 1_706_666, 0, 1_000_000_000)
        assertEquals(1_706_666L, checkNotNull(clock.freezePrerollMediaAnchor(1, 1_670)).firstPcmUs)
        assertFalse(clock.requestPrerollCommit(1, 1_199.0, 1_100.0))
        assertTrue(clock.requestPrerollCommit(1, 2_000.0, 1_100.0))
        assertEquals(2_036.666, checkNotNull(clock.requestedCommit(ticket)), .000_001)
        val reference = checkNotNull(clock.committedPrerollStamp(ticket))
        val frames = LanPrerollFramePlan(48_000)
        frames.recordSilence(33_600)
        assertTrue(frames.commit(reference.frame, reference.elapsedMs, checkNotNull(clock.requestedCommit(ticket)), 1_100.0))
        assertEquals(68_960L, frames.firstMusicFrame)
        clock.appliedPrerollCommit(ticket, checkNotNull(frames.firstMusicFrame))
        clock.wroteMusic(ticket, 4)
        assertFalse(clock.prerollAudible(1, 2_000))
        assertFalse(clock.prerollAudible(1, 2_036))
        assertTrue(clock.prerollAudible(1, 2_037))
    }

    @Test fun missingFarEarlierOrChangedStreamAnchorsCannotAuthorizeACommit() {
        val clock = LanHardwareAudioClock()
        val output = clock.bindOutput()
        assertTrue(clock.armPreroll(1))
        makeReady(clock)
        assertNull(clock.freezePrerollMediaAnchor(1, 1_670))
        assertFalse(clock.requestPrerollCommit(1, 2_000.0, 1_100.0))
        clock.observedSilentMediaPosition(output, 1_670_000 - LanPrerollMediaAnchor.MAX_EARLY_US - 1, 0, 1_000_000_000)
        assertNull(clock.freezePrerollMediaAnchor(1, 1_670))
        clock.observedSilentMediaPosition(output, 1_706_666, 0, null)
        assertNull(clock.freezePrerollMediaAnchor(1, 1_670))
        clock.observedSilentMediaPosition(output, 1_706_666, 0, 1_000_000_000)
        checkNotNull(clock.freezePrerollMediaAnchor(1, 1_670))
        clock.observedSilentMediaPosition(output, 1_706_666, 0, 2_000_000_000)
        assertFalse(clock.prerollValid(1))
        assertFalse(clock.requestPrerollCommit(1, 2_000.0, 1_100.0))
    }

    @Test fun anIsolatedTimestampPublicationOutlierDoesNotEraseAStableReference() {
        val clock = armedClock()
        feedStableWindow(clock)
        val ticket = checkNotNull(clock.plan)

        clock.sampledPreroll(ticket, LanPrerollStamp(50_400, 2_070.0, 3, 48_000), 60_000)
        assertTrue(clock.prerollReady(1, 2_070.0))
        val reference = checkNotNull(clock.latestPrerollStamp(ticket))
        assertEquals(1_000.0, reference.elapsedMs - reference.frame * 1000.0 / 48_000, .001)
    }

    @Test fun aSinglePublishedTimestampJumpCannotCancelAStableCommittedMapping() {
        val clock = armedClock()
        feedStableWindow(clock)
        val ticket = checkNotNull(clock.plan)
        assertTrue(clock.requestPrerollCommit(1, 3_000.0, 2_000.0))

        clock.sampledPreroll(ticket, LanPrerollStamp(50_400, 2_070.0, 3, 48_000), 60_000)
        assertTrue(clock.prerollValid(1))
        clock.sampledPreroll(ticket, LanPrerollStamp(52_800, 2_100.0, 3, 48_000), 62_400)
        assertTrue(clock.prerollValid(1))
    }

    @Test fun aRealAudioTrackUnderrunInvalidatesTheStableOutputImmediately() {
        val clock = armedClock()
        feedStableWindow(clock)
        val ticket = checkNotNull(clock.plan)
        clock.diagnosedPreroll(ticket, LanPrerollOutputDiagnostics(2_000.0, 48_000, 57_600, 0, 10.0, 10.0))

        clock.diagnosedPreroll(ticket, LanPrerollOutputDiagnostics(2_010.0, 48_000, 57_600, 1, 10.0, 10.0))
        assertFalse(clock.prerollValid(1))
        assertTrue(clock.prerollStarved(1))
        assertFalse(clock.prerollStarved(2))
        assertTrue(clock.armPreroll(2))
        assertFalse(clock.prerollStarved(2))
    }

    @Test fun aSuppliedOutputWhoseRawHeadStopsAdvancingFailsClosed() {
        val clock = armedClock()
        makeReady(clock)
        assertTrue(clock.prerollReady(1, 1_100.0))
        val ticket = checkNotNull(clock.plan)
        clock.diagnosedPreroll(ticket, LanPrerollOutputDiagnostics(1_100.0, 24_000, 33_600, 0, 10.0, 10.0))
        clock.diagnosedPreroll(ticket, LanPrerollOutputDiagnostics(1_350.0, 24_000, 33_600, 0, 10.0, 10.0))

        assertFalse(clock.prerollValid(1))
        assertFalse(clock.prerollStarved(1))
    }

    @Test fun vanishedTimestampsInvalidateACommittedOutputEvenWhileTheRawHeadAdvances() {
        val clock = armedClock()
        makeReady(clock)
        val ticket = checkNotNull(clock.plan)
        assertTrue(clock.requestPrerollCommit(1, 2_000.0, 1_100.0))
        clock.diagnosedPreroll(ticket, LanPrerollOutputDiagnostics(1_100.0, 24_000, 33_600, 0, 10.0, 10.0))
        clock.diagnosedPreroll(ticket, LanPrerollOutputDiagnostics(1_200.0, 28_800, 38_400, 0, 10.0, 10.0))
        clock.diagnosedPreroll(ticket, LanPrerollOutputDiagnostics(1_300.0, 33_600, 43_200, 0, 10.0, 10.0))

        clock.diagnosedPreroll(ticket, LanPrerollOutputDiagnostics(1_351.0, 36_048, 45_648, 0, 10.0, 10.0))
        assertFalse(clock.prerollValid(1))
    }

    @Test fun aFuturePresentationTimestampCannotExtendItsActualObservationFreshness() {
        val clock = armedClock()
        val ticket = checkNotNull(clock.plan)
        for (index in 0..6) {
            val observedAt = 1_000.0 + index * 100
            val frame = index * 4_800L
            clock.diagnosedPreroll(ticket, LanPrerollOutputDiagnostics(observedAt, frame, frame + 9_600, 0, 10.0, 10.0))
            clock.sampledPreroll(ticket, LanPrerollStamp(frame, observedAt + 50, 3, 48_000), frame + 9_600)
        }
        assertTrue(clock.prerollReady(1, 1_600.0))
        assertTrue(clock.requestPrerollCommit(1, 2_000.0, 1_600.0))
        val reference = checkNotNull(clock.committedPrerollStamp(ticket))
        assertEquals(1_650.0, reference.elapsedMs, .001)
        val frames = LanPrerollFramePlan(48_000)
        frames.recordSilence(38_400)
        assertTrue(frames.commit(reference.frame, reference.elapsedMs, 2_000.0, 1_600.0))
        assertEquals(45_600L, frames.firstMusicFrame)

        clock.diagnosedPreroll(ticket, LanPrerollOutputDiagnostics(1_700.0, 33_600, 43_200, 0, 10.0, 10.0))
        clock.diagnosedPreroll(ticket, LanPrerollOutputDiagnostics(1_800.0, 38_400, 48_000, 0, 10.0, 10.0))
        clock.diagnosedPreroll(ticket, LanPrerollOutputDiagnostics(1_851.0, 40_848, 50_448, 0, 10.0, 10.0))
        assertFalse(clock.prerollValid(1))
    }

    @Test fun laterTimestampSamplesCannotMoveTheCommittedReference() {
        val clock = armedClock()
        feedStableWindow(clock)
        val ticket = checkNotNull(clock.plan)
        assertTrue(clock.requestPrerollCommit(1, 3_000.0, 2_000.0))
        val committed = clock.committedPrerollStamp(ticket)

        clock.sampledPreroll(ticket, LanPrerollStamp(50_400, 2_050.0, 3, 48_000), 60_000)
        assertEquals(committed, clock.committedPrerollStamp(ticket))
        assertEquals(3_000.0, clock.requestedCommit(ticket)!!, 0.0)
    }

    @Test fun outputAndAStableTimestampWindowMustBeReadyBeforeCommit() {
        val clock = LanHardwareAudioClock()
        assertFalse(clock.armPreroll(1))
        clock.bindOutput()
        assertTrue(clock.armPreroll(1))
        val ticket = checkNotNull(clock.plan)
        assertFalse(clock.prerollReady(1, 1_000.0))

        clock.sampledPreroll(ticket, LanPrerollStamp(0, 1_000.0, 3, 48_000), 9_600)
        clock.sampledPreroll(ticket, LanPrerollStamp(2_400, 1_050.0, 3, 48_000), 12_000)
        assertFalse(clock.prerollReady(1, 1_050.0))
        clock.sampledPreroll(ticket, LanPrerollStamp(4_800, 1_100.0, 3, 48_000), 14_400)
        assertFalse(clock.prerollReady(1, 1_100.0))
        for (index in 3..12) {
            val frame = index * 2_400L
            clock.sampledPreroll(ticket, LanPrerollStamp(frame, 1_000.0 + index * 50, 3, 48_000), frame + 9_600)
        }
        assertTrue(clock.prerollReady(1, 1_600.0))
        assertFalse(clock.prerollReady(2, 1_600.0))
    }

    @Test fun shortObservationSpansAndTooMuchQueuedSilenceDoNotUnlockCommit() {
        val clock = armedClock()
        val ticket = checkNotNull(clock.plan)
        clock.sampledPreroll(ticket, LanPrerollStamp(0, 1_000.0, 3, 48_000), 9_600)
        clock.sampledPreroll(ticket, LanPrerollStamp(1_920, 1_040.0, 3, 48_000), 11_520)
        clock.sampledPreroll(ticket, LanPrerollStamp(3_840, 1_080.0, 3, 48_000), 13_440)
        assertFalse(clock.prerollReady(1, 1_080.0))

        val buffered = armedClock()
        makeReady(buffered)
        val bufferedTicket = checkNotNull(buffered.plan)
        buffered.sampledPreroll(bufferedTicket, LanPrerollStamp(26_400, 1_150.0, 3, 48_000), 43_201)
        assertFalse(buffered.prerollReady(1, 1_150.0))
        buffered.sampledPreroll(bufferedTicket, LanPrerollStamp(28_800, 1_200.0, 3, 48_000), 45_600)
        assertTrue(buffered.prerollReady(1, 1_200.0))
    }

    @Test fun missingAndStaleTimestampsCannotAuthorizeACommit() {
        val clock = armedClock()
        assertFalse(clock.requestPrerollCommit(1, 2_000.0, 1_000.0))
        makeReady(clock)

        assertTrue(clock.prerollReady(1, 1_350.0))
        assertFalse(clock.prerollReady(1, 1_351.0))
        assertFalse(clock.requestPrerollCommit(1, 2_000.0, 1_351.0))
        assertFalse(clock.prerollReady(1, 1_079.0))
    }

    @Test fun routeChangesInvalidateThePreparedOutput() {
        val clock = armedClock()
        makeReady(clock)
        val ticket = checkNotNull(clock.plan)

        clock.sampledPreroll(ticket, LanPrerollStamp(26_400, 1_150.0, 4, 48_000), 36_000)
        assertFalse(clock.prerollValid(1))
        assertFalse(clock.prerollReady(1, 1_150.0))
        assertFalse(clock.requestPrerollCommit(1, 2_000.0, 1_150.0))
    }

    @Test fun replacementAndReleaseCannotReuseAnOldOutputAcknowledgment() {
        val clock = LanHardwareAudioClock()
        val oldOutput = clock.bindOutput()
        assertTrue(clock.armPreroll(1))
        makeReady(clock)
        val newOutput = clock.bindOutput()
        assertFalse(clock.prerollValid(1))

        assertTrue(clock.armPreroll(2))
        clock.releasedOutput(oldOutput)
        makeReady(clock)
        assertTrue(clock.prerollReady(2, 1_100.0))
        clock.releasedOutput(newOutput)
        assertFalse(clock.prerollValid(2))
        assertFalse(clock.armPreroll(3))
    }

    @Test fun cancellationRejectsOldSamplesAndCommits() {
        val clock = armedClock()
        makeReady(clock)
        val ticket = checkNotNull(clock.plan)
        clock.cancel()

        clock.sampledPreroll(ticket, LanPrerollStamp(26_400, 1_150.0, 3, 48_000), 36_000)
        clock.appliedPrerollCommit(ticket, 48_000)
        clock.wroteMusic(ticket, 4)
        assertNull(clock.plan)
        assertFalse(clock.prerollValid(1))
        assertFalse(clock.requestPrerollCommit(1, 2_000.0, 1_150.0))
        assertFalse(clock.prerollAudible(1, 2_000))
    }

    @Test fun invalidSamplesFailClosedInsteadOfCountingAsStableOutput() {
        val invalid = listOf(
            LanPrerollStamp(-1, 1_150.0, 3, 48_000),
            LanPrerollStamp(16_801, 1_150.0, 3, 48_000),
            LanPrerollStamp(7_200, Double.NaN, 3, 48_000),
            LanPrerollStamp(7_200, 1_150.0, 3, 0)
        )
        for (sample in invalid) {
            val clock = armedClock()
            makeReady(clock)
            clock.sampledPreroll(checkNotNull(clock.plan), sample, 16_800)
            assertFalse("invalid sample remained usable: $sample", clock.prerollValid(1))
            assertFalse(clock.prerollReady(1, 1_150.0))
        }
    }

    @Test fun persistentTimestampShiftAfterCommitDisarmsTheAcceptedDeadline() {
        val clock = armedClock()
        makeReady(clock)
        val ticket = checkNotNull(clock.plan)
        assertTrue(clock.requestPrerollCommit(1, 2_000.0, 1_100.0))

        for (index in 1..4) {
            val frame = 24_000 + index * 2_400L
            clock.sampledPreroll(ticket, LanPrerollStamp(frame, 1_120.0 + index * 50, 3, 48_000), frame + 9_600)
        }
        assertFalse(clock.prerollValid(1))
        assertNull(clock.requestedCommit(ticket))
        clock.appliedPrerollCommit(ticket, 48_000)
        clock.wroteMusic(ticket, 4)
        assertFalse(clock.prerollAudible(1, 2_000))
    }

    @Test fun slowHardwareClockKeepsPlayingAfterTheFirstMusicFrame() {
        val clock = liveClock()
        val ticket = checkNotNull(clock.plan)
        val committed = checkNotNull(clock.committedPrerollStamp(ticket))
        for (step in 1..800) {
            val elapsedMs = 1_100.0 + step * 100
            val frame = 24_000 + step * 4_800L * 9_999 / 10_000
            clock.diagnosedPreroll(ticket, LanPrerollOutputDiagnostics(elapsedMs, frame, frame + 9_600, 0, 10.0, 10.0))
            clock.sampledPreroll(ticket, LanPrerollStamp(frame, elapsedMs, 3, 48_000), frame + 9_600)
            assertTrue(clock.prerollDiagnostics(), clock.prerollValid(1))
        }

        assertTrue(clock.liveNudgeSupported(1, 81_100.0))
        assertEquals(committed, clock.committedPrerollStamp(ticket))
    }

    @Test fun commitRequiresMatchingGenerationEnoughLeadAndAnUnchangedBoundary() {
        val clock = armedClock()
        makeReady(clock)
        assertFalse(clock.requestPrerollCommit(2, 2_000.0, 1_100.0))
        assertFalse(clock.requestPrerollCommit(1, 1_199.0, 1_100.0))
        assertTrue(clock.requestPrerollCommit(1, 2_000.0, 1_100.0))
        assertFalse(clock.requestPrerollCommit(1, 2_100.0, 1_100.0))
        assertEquals(2_000.0, clock.requestedCommit(checkNotNull(clock.plan))!!, 0.0)
    }

    @Test fun audibleRequiresAppliedCommitWrittenMusicAndReachedDeadline() {
        val clock = armedClock()
        makeReady(clock)
        val ticket = checkNotNull(clock.plan)
        assertTrue(clock.requestPrerollCommit(1, 2_000.0, 1_100.0))
        assertFalse(clock.prerollAudible(1, 2_000))
        clock.appliedPrerollCommit(ticket, 48_000)
        assertFalse(clock.prerollAudible(1, 2_000))
        clock.wroteMusic(ticket, 4)
        assertFalse(clock.prerollAudible(1, 1_999))
        assertTrue(clock.prerollAudible(1, 2_000))
        assertFalse(clock.holdingMusic(1, 2_000))
    }

    private fun armedClock(): LanHardwareAudioClock = LanHardwareAudioClock().also {
        val output = it.bindOutput()
        assertTrue(it.armPreroll(1))
        it.observedSilentMediaPosition(output, 0, 0, 0)
        checkNotNull(it.freezePrerollMediaAnchor(1, 0))
    }

    private fun liveClock(): LanHardwareAudioClock = armedClock().also {
        makeReady(it)
        val ticket = checkNotNull(it.plan)
        assertTrue(it.requestPrerollCommit(1, 1_200.0, 1_100.0))
        it.appliedPrerollCommit(ticket, 28_800)
        it.wroteMusic(ticket, 4)
        it.openedLivePcmOutput(ticket.outputId)
        it.enableLiveNudge(1, 20)
    }

    private fun feedStableWindow(clock: LanHardwareAudioClock) {
        val ticket = checkNotNull(clock.plan)
        for (index in 0..20) {
            val frame = index * 2_400L
            clock.sampledPreroll(ticket, LanPrerollStamp(frame, 1_000.0 + index * 50, 3, 48_000), frame + 9_600)
        }
    }

    private fun makeReady(clock: LanHardwareAudioClock) {
        val ticket = checkNotNull(clock.plan)
        for (index in 0..4) {
            val frame = index * 6_000L
            clock.sampledPreroll(ticket, LanPrerollStamp(frame, 600.0 + index * 125, 3, 48_000), frame + 9_600)
        }
    }
}
