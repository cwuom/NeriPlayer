package moe.ouom.neriplayer.lanltw.core

import moe.ouom.neriplayer.data.model.lan.LanMessage
import moe.ouom.neriplayer.data.model.lan.LanStreamResource
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.lanltw.protocol.LanCodec
import org.junit.Assert.*
import org.junit.Test

class LanFullAudioPreparationTest {
    @Test fun completeHostPreparationKeepsMakingProgressBeyondTheLegacySourceTimeout() {
        val f = Fixture()
        f.startCompleteSource()
        f.progress("host", 20_000.0, 1_000)
        f.progress("host", 40_000.0, 2_000)
        f.tick(46_000.0)
        assertTrue(f.room.snapshot().playback.preparing)
        assertFalse(f.sent.any { it.code == "LOAD_TIMEOUT" })
        f.tick(70_001.0)
        assertFalse(f.room.snapshot().playback.preparing)
        assertEquals("LOAD_TIMEOUT", f.sent.firstOrNull { it.type == "LAN_ERROR" && it.code == "LOAD_TIMEOUT" }?.code)
    }

    @Test fun repeatedByteCountsDoNotKeepAStalledSourceAlive() {
        val f = Fixture()
        f.startCompleteSource()
        f.progress("host", 10_000.0, 1_000)
        f.progress("host", 30_000.0, 1_000)
        f.tick(40_001.0)
        assertFalse(f.room.snapshot().playback.preparing)
        assertTrue(f.sent.any { it.code == "LOAD_TIMEOUT" })
    }

    @Test fun continuousNewBytesCannotExtendTheFiveMinuteTotalPreparationBudget() {
        val f = Fixture()
        f.startCompleteSource()
        for (step in 1..14) f.progress("host", step * 20_000.0, step * 1_000L)
        f.tick(299_000.0)
        assertTrue(f.room.snapshot().playback.preparing)
        f.tick(300_001.0)
        assertFalse(f.room.snapshot().playback.preparing)
        assertTrue(f.sent.any { it.code == "LOAD_TIMEOUT" })
    }

    @Test fun completeMemberDownloadsCanAdvancePastTheLegacyBufferingTimeout() {
        val f = Fixture()
        f.publishComplete()
        f.ready("host")
        f.progress("member", 20_000.0, 1_000, f.stream.mediaId)
        f.progress("member", 40_000.0, 2_000, f.stream.mediaId)
        f.tick(46_000.0)
        assertTrue(f.room.snapshot().playback.preparing)
        f.ready("member")
        assertTrue(f.sent.any { it.type == "LAN_ARM_PLAYBACK" })
        assertFalse(f.sent.any { it.code == "LOAD_TIMEOUT" })
    }

    @Test fun outputArmingKeepsItsThirtySecondTimeoutDespiteFurtherTransferReports() {
        val f = Fixture()
        f.publishComplete()
        f.ready("host"); f.ready("member")
        assertTrue(f.sent.any { it.type == "LAN_ARM_PLAYBACK" })
        f.progress("member", 29_000.0, 1_000, f.stream.mediaId)
        f.tick(30_001.0)
        assertFalse(f.room.snapshot().playback.preparing)
        assertTrue(f.sent.any { it.code == "LOAD_TIMEOUT" })
    }

    @Test fun legacyDescriptorsRetainTheirExistingBufferingTimeout() {
        val f = Fixture()
        f.room.request("host", LanMessage("LAN_STREAM_PUBLISHED", loadGeneration = f.generation,
            streamResource = f.stream.copy(sha256 = null)))
        f.progress("member", 20_000.0, 1_000, f.stream.mediaId)
        f.tick(30_001.0)
        assertFalse(f.room.snapshot().playback.preparing)
        assertTrue(f.sent.any { it.code == "LOAD_TIMEOUT" })
    }

    @Test fun staleGenerationsAndWrongMediaCannotKeepACompleteDownloadAlive() {
        val f = Fixture()
        f.publishComplete()
        f.ready("host")
        f.progress("member", 20_000.0, 1_000, "wrong-media")
        f.progress("member", 25_000.0, 2_000, f.stream.mediaId, f.generation - 1)
        f.tick(30_001.0)
        assertFalse(f.room.snapshot().playback.preparing)
    }

    @Test fun lateReadyCannotReviveAnExpiredCompleteDownloadBeforeTheNextTick() {
        val f = Fixture()
        f.publishComplete()
        f.ready("host")
        f.now = 30_001.0
        f.ready("member")
        assertFalse(f.room.snapshot().playback.preparing)
        assertTrue(f.sent.any { it.code == "LOAD_TIMEOUT" })
        assertFalse(f.sent.any { it.type == "LAN_ARM_PLAYBACK" })
    }

    @Test fun aLateSourcePublicationCannotStartANewBudgetAfterTheSourceBudgetExpired() {
        val f = Fixture()
        f.startCompleteSource()
        f.now = 30_001.0
        f.room.request("host", LanMessage("LAN_STREAM_PUBLISHED", loadGeneration = f.generation, streamResource = f.stream))
        assertFalse(f.room.snapshot().playback.preparing)
        assertTrue(f.sent.any { it.code == "LOAD_TIMEOUT" })
        assertFalse(f.sent.any { it.event?.type == "LOAD_AUDIO_SOURCE" })
    }

    @Test fun duplicateSourceMarkersCannotRestartTheIdleBudget() {
        val f = Fixture()
        f.startCompleteSource()
        f.now = 25_000.0
        f.startCompleteSource()
        f.tick(30_001.0)
        assertFalse(f.room.snapshot().playback.preparing)
    }

    @Test fun missingCountersAndForeignSourceProgressDoNotAdvanceTheSourceBudget() {
        val f = Fixture()
        f.startCompleteSource()
        f.progress("member", 1_000.0, 1000)
        f.progress("host", 2_000.0, 1000, "foreign-media")
        f.room.request("host", LanMessage("LAN_TRANSFER_PROGRESS", loadGeneration = f.generation, totalBytes = 4000000))
        f.room.request("host", LanMessage("LAN_TRANSFER_PROGRESS", loadGeneration = f.generation, receivedBytes = 1000))
        f.tick(30_001.0)
        assertFalse(f.room.snapshot().playback.preparing)
        assertTrue(f.room.snapshot().members.all { it.receivedBytes == 0L })
    }

    @Test fun invalidSourcePreparationMarkersLeaveTheLegacyTimeoutIntact() {
        val f = Fixture()
        f.room.request("host", LanMessage("LAN_SOURCE_PREPARING", loadGeneration = f.generation - 1, completeAudio = true))
        f.room.request("host", LanMessage("LAN_SOURCE_PREPARING", loadGeneration = f.generation, completeAudio = false))
        f.tick(31_000.0)
        assertTrue(f.room.snapshot().playback.preparing)
        f.tick(45_001.0)
        assertFalse(f.room.snapshot().playback.preparing)
    }

    private class Fixture {
        var now = 0.0
        val sent = mutableListOf<LanMessage>()
        val room = LanRoomEngine("r", "Room", LanClock { now }) { _, message -> sent += message }
        private val track = ListenTogetherTrack("netease:1", "netease", "1", name = "Song", artist = "Artist", durationMs = 180_000)
        val stream = LanStreamResource("12345678-1234-1234-1234-123456789abc", "audio/mpeg", byteLength = 4_000_000, sha256 = "a".repeat(64))
        val generation: Long
        init {
            room.join("host", "Host", true); room.join("member", "Member", false)
            room.request("host", LanMessage("PLAY", intent = "NEXT", track = track))
            generation = room.snapshot().playback.revision
        }
        fun startCompleteSource() {
            room.request("host", requireNotNull(LanCodec.decode("""{"type":"LAN_SOURCE_PREPARING","loadGeneration":$generation,"completeAudio":true}""")))
        }
        fun publishComplete() {
            startCompleteSource()
            room.request("host", LanMessage("LAN_STREAM_PUBLISHED", loadGeneration = generation, streamResource = stream))
        }
        fun progress(peer: String, time: Double, bytes: Long, mediaId: String? = null, revision: Long = generation) {
            now = time
            val media = mediaId?.let { "\"mediaId\":\"$it\"," }.orEmpty()
            val message = """{"type":"LAN_TRANSFER_PROGRESS",$media"loadGeneration":$revision,"receivedBytes":$bytes,"totalBytes":4000000}"""
            room.request(peer, requireNotNull(LanCodec.decode(message)))
        }
        fun ready(peer: String) {
            room.request(peer, LanMessage("AUDIO_SOURCE_READY", mediaId = stream.mediaId, loadGeneration = generation))
        }
        fun tick(time: Double) {
            now = time
            for (peer in listOf("host", "member")) room.observe(peer, 0.0, 0.0)
            room.tick()
        }
    }
}
