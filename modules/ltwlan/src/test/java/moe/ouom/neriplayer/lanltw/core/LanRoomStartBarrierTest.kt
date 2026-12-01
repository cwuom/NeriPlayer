package moe.ouom.neriplayer.lanltw.core

import moe.ouom.neriplayer.data.model.lan.*
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import org.junit.Assert.*
import org.junit.Test

class LanRoomStartBarrierTest {
    private class Fixture {
        var now = 1_000.0
        val sent = mutableListOf<Pair<String, LanMessage>>()
        val room = LanRoomEngine("r", "Room", LanClock { now }) { peer, message -> sent += peer to message }
        val song = ListenTogetherTrack("netease:1", "netease", "1", name = "Track", artist = "Artist", durationMs = 120_000)
        val stream = LanStreamResource("12345678-1234-1234-1234-123456789abc", "audio/mpeg")

        init { room.join("host", "Host", true); room.join("member", "Member", false); sent.clear() }
        fun start(): Long {
            room.request("host", LanMessage("PLAY", intent = "NEXT", track = song))
            val generation = sent.last { it.second.type == "LAN_HOST_PLAY" }.second.loadGeneration!!
            room.request("host", LanMessage("LAN_STREAM_PUBLISHED", loadGeneration = generation, streamResource = stream))
            return generation
        }
        fun sourceReady(peer: String, generation: Long) = room.request(peer,
            LanMessage("AUDIO_SOURCE_READY", revision = generation, loadGeneration = generation, mediaId = stream.mediaId))
        fun outputReady(peer: String, generation: Long) = room.request(peer,
            LanMessage("LAN_OUTPUT_READY", revision = generation, loadGeneration = generation, mediaId = stream.mediaId))
        fun sourcesReady(generation: Long) { sourceReady("host", generation); sourceReady("member", generation) }
        fun playing(): Long {
            val generation = start()
            sourcesReady(generation)
            outputReady("host", generation); outputReady("member", generation)
            return generation
        }
        fun messages(type: String) = sent.filter { it.second.type == type }
        fun loads() = sent.filter { it.second.event?.type == "LOAD_AUDIO_SOURCE" }
    }

    @Test fun bufferedSourcesArmEveryOutputBeforeAnyMusicCommit() {
        val f = Fixture(); val generation = f.start()
        f.sourcesReady(generation)
        assertTrue(f.messages("SCHEDULED_ACTION").isEmpty())
        assertEquals(listOf("host", "member"), f.messages("LAN_ARM_PLAYBACK").map { it.first })
        assertTrue(f.messages("LAN_ARM_PLAYBACK").all {
            it.second.revision == generation && it.second.loadGeneration == generation &&
                it.second.mediaId == f.stream.mediaId && it.second.scheduledAction?.type == "PLAY"
        })
        assertTrue(f.room.snapshot().playback.preparing)
        assertTrue(f.room.snapshot().members.all { it.ready && !it.outputReady })
    }

    @Test fun outputAcknowledgmentsRequireEveryCurrentIdentityFieldAndMember() {
        val f = Fixture(); val generation = f.start()
        f.outputReady("host", generation)
        f.sourcesReady(generation)
        val ready = LanMessage("LAN_OUTPUT_READY", revision = generation, loadGeneration = generation, mediaId = f.stream.mediaId)
        for (invalid in listOf(ready.copy(revision = null), ready.copy(revision = generation - 1),
                ready.copy(loadGeneration = null), ready.copy(loadGeneration = generation - 1), ready.copy(mediaId = "old"))) {
            f.room.request("host", invalid)
        }
        f.outputReady("member", generation)
        assertTrue(f.messages("SCHEDULED_ACTION").isEmpty())
        assertFalse(f.room.snapshot().members.first { it.host }.outputReady)
        f.outputReady("host", generation)
        val commits = f.messages("SCHEDULED_ACTION")
        assertEquals(listOf("host", "member"), commits.map { it.first })
        assertTrue(commits.all { it.second.revision == generation && it.second.loadGeneration == generation })
        assertEquals(2_000.0, commits.first().second.serverTimeToExecute!!, 0.0)
        assertTrue(f.room.snapshot().members.all { it.ready && it.outputReady })
    }

    @Test fun outputAcknowledgmentCompensationProtectsTheCommonCommitDeadline() {
        val f = Fixture(); val generation = f.start(); f.sourcesReady(generation)
        f.room.request("member", LanMessage("LAN_OUTPUT_READY", revision = generation, loadGeneration = generation,
            mediaId = f.stream.mediaId, clientCompensationMs = 2_500.0, clientNudgeMs = 2_000.0))
        f.outputReady("host", generation)
        assertEquals(4_100.0, f.room.snapshot().playback.executeAtMs, 0.0)
    }

    @Test fun aFastRoomCommitsOneSecondAfterTheLastOutputBecomesReady() {
        val f = Fixture(); val generation = f.start(); f.sourcesReady(generation)
        f.outputReady("host", generation)
        f.now = 1_250.0
        assertTrue(f.messages("SCHEDULED_ACTION").isEmpty())
        f.outputReady("member", generation)
        assertEquals(2_250.0, f.room.snapshot().playback.executeAtMs, 0.0)
        assertTrue(f.messages("SCHEDULED_ACTION").all { it.second.serverTimeToExecute == 2_250.0 })
    }

    @Test fun theSafeRoomDeadlineKeepsTheRttAndManualCompensationMargins() {
        for ((rtt, nudge, expected) in listOf(
            Triple(0.0, 20.0, 2_000.0),
            Triple(1_000.0, 0.0, 2_700.0),
            Triple(0.0, 2_000.0, 3_600.0)
        )) {
            val f = Fixture(); val generation = f.start(); f.sourcesReady(generation)
            f.room.observe("member", rtt, nudge)
            f.outputReady("host", generation)
            assertTrue(f.messages("SCHEDULED_ACTION").isEmpty())
            f.outputReady("member", generation)
            assertEquals(expected, f.room.snapshot().playback.executeAtMs, 0.0)
        }
    }

    @Test fun aFailedGuestHoldsTheEntireRoomAndOldReadyCannotRestartIt() {
        val f = Fixture(); val generation = f.start(); f.sourceReady("host", generation)
        f.sent.clear()
        f.room.request("member", LanMessage("LAN_LOAD_FAILED", revision = generation, loadGeneration = generation,
            mediaId = f.stream.mediaId, code = "AUDIO_FORMAT"))
        f.sourceReady("member", generation); f.outputReady("host", generation); f.outputReady("member", generation)
        assertTrue(f.messages("SCHEDULED_ACTION").isEmpty())
        assertEquals(setOf("host", "member"), f.messages("LAN_ERROR").map { it.first }.toSet())
        val holds = f.messages("LAN_HOLD")
        assertEquals(listOf("host", "member"), holds.map { it.first })
        assertTrue(holds.all { it.second.revision!! > generation })
        assertFalse(f.room.snapshot().playback.playing)
        assertFalse(f.room.snapshot().playback.preparing)
    }

    @Test fun bothSourceAndOutputPreparationTimeoutsFailClosed() {
        for (arm in listOf(false, true)) {
            val f = Fixture(); val generation = f.start()
            if (arm) { f.sourcesReady(generation); f.outputReady("host", generation) } else f.sourceReady("host", generation)
            f.now += 29_999; f.room.tick()
            assertTrue(f.room.snapshot().playback.preparing)
            f.now += 1; f.room.tick()
            assertFalse(f.room.snapshot().playback.preparing)
            assertFalse(f.room.snapshot().playback.playing)
            assertTrue(f.messages("SCHEDULED_ACTION").isEmpty())
            assertEquals(setOf("host", "member"), f.messages("LAN_ERROR").map { it.first }.toSet())
        }
    }

    @Test fun pauseCancelsArmedOutputsBeforeAnOldAcknowledgmentCanCommit() {
        val f = Fixture(); val generation = f.start(); f.sourcesReady(generation)
        f.sent.clear(); f.room.request("host", LanMessage("PAUSE"))
        f.outputReady("host", generation); f.outputReady("member", generation)
        assertTrue(f.messages("SCHEDULED_ACTION").none { it.second.scheduledAction?.type == "PLAY" })
        assertEquals(setOf("host", "member"), f.messages("LAN_HOLD").map { it.first }.toSet())
        assertTrue(f.room.snapshot().playback.revision > generation)
        assertFalse(f.room.snapshot().playback.preparing)
        assertTrue(f.room.snapshot().members.none { it.outputReady })
    }

    @Test fun outputReadyAtTheDeadlineCannotCommitEvenBeforeTheNextTick() {
        val f = Fixture(); val generation = f.start(); f.sourcesReady(generation)
        f.outputReady("host", generation)
        f.now += 30_000

        f.outputReady("member", generation)

        assertFalse(f.room.snapshot().playback.preparing)
        assertFalse(f.room.snapshot().playback.playing)
        assertTrue(f.messages("SCHEDULED_ACTION").isEmpty())
        assertEquals(listOf("LOAD_TIMEOUT", "LOAD_TIMEOUT"), f.messages("LAN_ERROR").map { it.second.code })
    }

    @Test fun departingMemberCancelsTheBarrierInsteadOfUnlockingTheReadyHost() {
        val f = Fixture(); val generation = f.start(); f.sourceReady("host", generation)
        f.sent.clear(); f.room.leave("member")
        f.outputReady("host", generation)
        assertTrue(f.messages("SCHEDULED_ACTION").isEmpty())
        assertEquals(listOf("host"), f.messages("LAN_HOLD").map { it.first })
        assertFalse(f.room.snapshot().playback.preparing)
        f.room.request("host", LanMessage("PLAY", track = f.song))
        assertTrue(f.room.snapshot().playback.preparing)
        assertEquals(listOf("host"), f.loads().map { it.first })
        assertTrue(f.messages("LAN_HOST_PLAY").isEmpty())
    }

    @Test fun aLateJoinHoldsAllMembersAndPreparesOneFixedPosition() {
        val f = Fixture(); val generation = f.playing(); f.now = 5_000.0; f.sent.clear()
        f.room.join("late", "Late", false)
        assertFalse(f.room.snapshot().playback.playing)
        assertTrue(f.room.snapshot().playback.preparing)
        assertEquals(3.0, f.room.snapshot().playback.positionSeconds, 0.0)
        assertEquals(setOf("host", "member", "late"), f.messages("LAN_HOLD").map { it.first }.toSet())
        assertEquals(setOf("host", "member", "late"), f.loads().map { it.first }.toSet())
        assertTrue(f.loads().all { it.second.event!!.loadGeneration!! > generation && it.second.event!!.trackTimeSeconds == 3.0 })
        assertTrue(f.messages("SCHEDULED_ACTION").isEmpty())
    }

    @Test fun ordinarySyncReplaysPendingLoadButReprepareInvalidatesEveryOldAck() {
        val f = Fixture(); val generation = f.start(); f.sourcesReady(generation); f.outputReady("host", generation)
        f.sent.clear(); f.room.request("member", LanMessage("SYNC"))
        assertEquals(listOf("member"), f.loads().map { it.first })
        assertEquals(generation, f.loads().single().second.event!!.loadGeneration)
        assertTrue(f.messages("LAN_HOLD").isEmpty())
        f.sent.clear(); f.room.request("member", LanMessage("SYNC", intent = "REPREPARE", revision = generation, mediaId = f.stream.mediaId))
        assertEquals(setOf("host", "member"), f.loads().map { it.first }.toSet())
        assertTrue(f.loads().all { it.second.event!!.loadGeneration!! > generation })
        f.outputReady("member", generation)
        assertTrue(f.messages("SCHEDULED_ACTION").isEmpty())
        assertTrue(f.room.snapshot().members.none { it.ready || it.outputReady })
    }

    @Test fun activeRefillSyncRestartsTheWholeRoomInsteadOfOnePeer() {
        val f = Fixture(); val generation = f.playing(); f.now = 5_000.0; f.sent.clear()
        f.room.request("member", LanMessage("SYNC", revision = generation, mediaId = f.stream.mediaId,
            trackTimeSeconds = 2.0, bufferedUntilSeconds = 12.0))
        assertEquals(setOf("host", "member"), f.loads().map { it.first }.toSet())
        assertEquals(3.0, f.room.snapshot().playback.positionSeconds, 0.0)
        assertTrue(f.messages("SCHEDULED_ACTION").isEmpty())
        assertFalse(f.room.snapshot().playback.playing)
    }

    @Test fun syncDuringArmingRevokesThatPeersOutputAndRequiresFreshPreparation() {
        val f = Fixture(); val generation = f.start(); f.sourcesReady(generation); f.outputReady("member", generation)
        f.sent.clear(); f.room.request("member", LanMessage("SYNC"))
        f.outputReady("host", generation)
        f.outputReady("member", generation)
        assertTrue(f.messages("SCHEDULED_ACTION").isEmpty())
        assertFalse(f.room.snapshot().members.first { it.id == "member" }.outputReady)
        f.sourceReady("member", generation)
        assertEquals(listOf("member"), f.messages("LAN_ARM_PLAYBACK").map { it.first })
        f.outputReady("member", generation)
        assertEquals(listOf("host", "member"), f.messages("SCHEDULED_ACTION").map { it.first })
    }

    @Test fun aRejectedCommitHoldsAlreadyCommittedPeersAndRejectsOldFailureReports() {
        val f = Fixture(); val generation = f.playing(); f.sent.clear()
        val failed = LanMessage("LAN_LOAD_FAILED", revision = generation, loadGeneration = generation,
            mediaId = f.stream.mediaId, code = "LOAD_TIMEOUT")
        f.room.request("member", failed.copy(revision = generation - 1))
        f.room.request("member", failed.copy(loadGeneration = generation - 1))
        assertTrue(f.room.snapshot().playback.playing)
        f.room.request("member", failed)
        assertFalse(f.room.snapshot().playback.playing)
        assertEquals(setOf("host", "member"), f.messages("LAN_HOLD").map { it.first }.toSet())
        assertTrue(f.room.snapshot().playback.revision > generation)
    }

    @Test fun failureReportsCannotCreateAnIdlePlanOrAbortPausedAndDifferentMediaPlans() {
        val idle = Fixture()
        val failure = LanMessage("LAN_LOAD_FAILED", revision = 1, loadGeneration = 1,
            mediaId = idle.stream.mediaId, code = "SOURCE")
        val empty = idle.room.snapshot()
        idle.room.request("member", failure)
        assertEquals(empty, idle.room.snapshot())
        assertTrue(idle.sent.isEmpty())

        val f = Fixture(); val generation = f.playing(); f.sent.clear()
        val playing = f.room.snapshot()
        f.room.request("member", failure.copy(revision = generation, loadGeneration = generation, mediaId = "previous-media"))
        assertEquals(playing, f.room.snapshot())
        assertTrue(f.sent.isEmpty())
        f.room.request("host", LanMessage("PAUSE"))
        val paused = f.room.snapshot()
        f.sent.clear()
        f.room.request("member", failure.copy(revision = paused.playback.revision, loadGeneration = paused.playback.revision))
        assertEquals(paused, f.room.snapshot())
        assertTrue(f.sent.isEmpty())
    }

    @Test fun aPreparationFailureWithAnOldRevisionCannotCancelTheCurrentGeneration() {
        val f = Fixture(); val generation = f.start(); f.sent.clear()
        f.room.request("member", LanMessage("LAN_LOAD_FAILED", revision = generation - 1,
            loadGeneration = generation, mediaId = f.stream.mediaId, code = "SOURCE"))
        assertTrue(f.room.snapshot().playback.preparing)
        assertTrue(f.sent.isEmpty())
        f.sourcesReady(generation)
        f.outputReady("host", generation); f.outputReady("member", generation)
        assertTrue(f.room.snapshot().playback.playing)
        assertEquals(generation, f.room.snapshot().playback.revision)
        assertTrue(f.messages("LAN_ERROR").isEmpty())
    }

    @Test fun resolvingTheNextSourceHoldsOldOutputsBeforeCallingThePublisher() {
        val f = Fixture(); val generation = f.playing(); f.sent.clear()
        f.room.request("host", LanMessage("PLAY", intent = "NEXT", track = f.song.copy(stableKey = "netease:2", audioId = "2")))
        val request = f.sent.indexOfFirst { it.second.type == "LAN_HOST_PLAY" }
        assertTrue(request >= 2)
        assertEquals(setOf("host", "member"), f.sent.take(request).filter { it.second.type == "LAN_HOLD" }.map { it.first }.toSet())
        assertTrue(f.messages("LAN_HOLD").all { it.second.revision!! > generation })
    }

    @Test fun aReconnectedHostResolvesAnInterruptedSourceAgainWithoutResumingPlayback() {
        val f = Fixture()
        val track = f.song.copy(stableKey = "netease:3", audioId = "3")
        f.room.request("host", LanMessage("PLAY", intent = "START", track = track, trackTimeSeconds = 37.25))
        val interruptedGeneration = checkNotNull(f.messages("LAN_HOST_PLAY").single().second.loadGeneration)
        assertTrue(f.room.snapshot().playback.preparing)
        f.room.leave("host")
        assertFalse(f.room.snapshot().playback.playing)
        assertFalse(f.room.snapshot().playback.preparing)
        assertTrue(f.room.join("reconnected-host", "Host", true))
        f.sent.clear()

        f.room.request("reconnected-host", LanMessage("SYNC"))

        val resolution = f.messages("LAN_HOST_PLAY").single()
        val generation = checkNotNull(resolution.second.loadGeneration)
        assertEquals("reconnected-host", resolution.first)
        assertEquals(track.stableKey, resolution.second.track?.stableKey)
        assertTrue(generation > interruptedGeneration)
        assertEquals(37.25, f.room.snapshot().playback.positionSeconds, 0.0)
        assertTrue(f.room.snapshot().playback.preparing)
        assertFalse(f.room.snapshot().playback.playAfterPreparation)
        assertTrue(f.messages("LAN_PAUSED_STATE").isEmpty())
        f.sent.clear()
        f.room.request("reconnected-host", LanMessage("LAN_STREAM_PUBLISHED",
            loadGeneration = interruptedGeneration, streamResource = f.stream))
        assertTrue(f.loads().isEmpty())
        assertEquals(generation, f.room.snapshot().playback.revision)

        val renewed = f.stream.copy(mediaId = "22345678-1234-1234-1234-123456789abc")
        f.room.request("reconnected-host", LanMessage("LAN_STREAM_PUBLISHED",
            loadGeneration = generation, streamResource = renewed))
        assertEquals(setOf("member", "reconnected-host"), f.loads().map { it.first }.toSet())
        assertTrue(f.loads().all { it.second.event?.trackTimeSeconds == 37.25 })
        f.room.request("member", LanMessage("AUDIO_SOURCE_READY", loadGeneration = generation, mediaId = renewed.mediaId))
        assertTrue(f.messages("SCHEDULED_ACTION").isEmpty())
        assertTrue(f.room.snapshot().playback.preparing)
        f.room.request("reconnected-host", LanMessage("AUDIO_SOURCE_READY", loadGeneration = generation, mediaId = renewed.mediaId))
        assertFalse(f.room.snapshot().playback.playing)
        assertFalse(f.room.snapshot().playback.preparing)
        assertTrue(f.messages("LAN_ARM_PLAYBACK").isEmpty())
        assertEquals(2, f.messages("SCHEDULED_ACTION").size)
        assertTrue(f.messages("SCHEDULED_ACTION").all { it.second.scheduledAction?.type == "PAUSE" })
        assertTrue(f.messages("LAN_ERROR").isEmpty())
    }

    @Test fun syncingWhileTheHostIsDisconnectedDoesNotPublishAPausedStateWithoutASource() {
        val f = Fixture()
        f.room.request("host", LanMessage("PLAY", intent = "NEXT", track = f.song))
        f.room.leave("host")
        f.sent.clear()

        f.room.request("member", LanMessage("SYNC"))

        assertTrue(f.messages("LAN_PAUSED_STATE").isEmpty())
        assertTrue(f.messages("LAN_HOST_PLAY").isEmpty())
        assertTrue(f.messages("LAN_ERROR").isEmpty())
        assertFalse(f.room.snapshot().playback.playing)
    }
}
