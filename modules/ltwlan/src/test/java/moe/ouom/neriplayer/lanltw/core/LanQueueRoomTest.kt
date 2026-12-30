package moe.ouom.neriplayer.lanltw.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.data.model.lan.LanMessage
import moe.ouom.neriplayer.data.model.lan.LanPermissions
import moe.ouom.neriplayer.data.model.lan.LanQueueEdit
import moe.ouom.neriplayer.data.model.lan.LanStreamResource
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.lanltw.protocol.LanCodec
import org.junit.Assert.*
import org.junit.Test

class LanQueueRoomTest {
    @Test fun initialQueueIsSharedWithStableDistinctIdsForDuplicateSongs() {
        val f = Fixture()
        f.initial(listOf(1, 1, 2), 1)
        val queue = f.queue()
        assertEquals(listOf("netease:1", "netease:1", "netease:2"), f.keys())
        val ids = f.ids()
        assertEquals(3, ids.toSet().size)
        assertEquals(ids[1], queue.getValue("currentId").jsonPrimitive.content)
        assertTrue(ids.all { it.length <= 13 })
        assertTrue(f.sent.any { it.second.type == "LAN_QUEUE_STATE" })
    }

    @Test fun memberMoveAndOldRemovalKeepAlreadyCommittedConcurrentInsert() {
        val f = Fixture()
        f.initial(listOf(1, 2, 3))
        val before = f.ids()
        val version = f.version()
        f.edit("member", "INSERT", version, tracks = listOf(4), placement = "end")
        f.edit("member", "MOVE", version, target = before[2], anchor = before[0], placement = "before")
        f.edit("member", "REMOVE", version, ids = listOf(before[1]))
        assertEquals(listOf("netease:3", "netease:1", "netease:4"), f.keys())
        assertEquals(before[0], f.currentId())
    }

    @Test fun movingDuplicateEntryDoesNotSelectTheOtherOccurrence() {
        val f = Fixture()
        f.initial(listOf(1, 1, 2), 1)
        val before = f.ids()
        f.edit("member", "MOVE", f.version(), target = before[1], placement = "end")
        assertEquals(listOf(before[0], before[2], before[1]), f.ids())
        assertEquals(before[1], f.currentId())
    }

    @Test fun explicitBoundaryMovesIgnoreAnAnchorThatIsTheMovingEntryItself() {
        val f = Fixture()
        f.initial(listOf(1, 2, 3), 1)
        val original = f.ids()
        val selected = f.currentId()
        val audio = f.room.snapshot().playback
        f.edit("member", "MOVE", f.version(), target = original[2], anchor = original[2], placement = "prepend")
        assertEquals(listOf(original[2], original[0], original[1]), f.ids())
        f.edit("host", "MOVE", f.version(), target = original[2], anchor = original[2], placement = "end")
        assertEquals(original, f.ids())
        assertEquals(selected, f.currentId())
        assertEquals(audio, f.room.snapshot().playback)
    }

    @Test fun simultaneousMovesToTheFrontApplyInServerOrderWithoutFollowingTheOldFirstEntry() {
        val f = Fixture()
        f.initial(listOf(1, 2, 3, 4), 1)
        val original = f.ids()
        val version = f.version()
        val selected = f.currentId()
        val audio = f.room.snapshot().playback
        f.edit("host", "MOVE", version, target = original[0], placement = "end")
        f.edit("member", "MOVE", version, target = original[3], anchor = original[0], placement = "prepend")
        assertEquals(listOf(original[3], original[1], original[2], original[0]), f.ids())
        f.edit("host", "MOVE", version, target = original[2], placement = "prepend")
        assertEquals(listOf(original[2], original[3], original[1], original[0]), f.ids())
        assertEquals(selected, f.currentId())
        assertEquals(audio, f.room.snapshot().playback)
        assertFalse(f.sent.any { it.second.type == "LAN_ERROR" })
    }

    @Test fun movingToTheFrontSurvivesRemovalOfTheOldFirstEntry() {
        val f = Fixture()
        f.initial(listOf(1, 2, 3), 1)
        val original = f.ids()
        val version = f.version()
        f.edit("host", "REMOVE", version, ids = listOf(original[0]))
        f.edit("member", "MOVE", version, target = original[2], anchor = original[0], placement = "prepend")
        assertEquals(listOf(original[2], original[1]), f.ids())
        assertEquals(original[1], f.currentId())
        assertFalse(f.sent.any { it.second.type == "LAN_ERROR" })
    }

    @Test fun aSuccessfulMoveAcknowledgesOnlyItsRequesterAndTheCommittedQueueRevision() {
        val f = Fixture()
        f.initial(listOf(1, 2, 3))
        val version = f.version()
        val target = f.ids().last()
        f.sent.clear()
        f.edit("member", "MOVE", version, target = target, placement = "prepend", requestId = "member_move_1")
        val acknowledgement = f.sent.single { it.second.type == "LAN_QUEUE_EDIT_RESULT" }
        assertEquals("member", acknowledgement.first)
        val result = Json.parseToJsonElement(LanCodec.encode(acknowledgement.second)).jsonObject
            .getValue("queueEditResult").jsonObject
        assertEquals("member_move_1", result.getValue("requestId").jsonPrimitive.content)
        assertEquals(version + 1, result.getValue("revision").jsonPrimitive.long)
        assertNull(result["code"])
        assertEquals(target, f.ids().first())
    }

    @Test fun aRejectedConcurrentReplacementAcknowledgesTheLatestRevisionAndKeepsTheQueue() {
        val f = Fixture()
        f.initial(listOf(1, 2))
        val outdated = f.version()
        f.edit("host", "INSERT", outdated, tracks = listOf(3), placement = "end")
        val confirmed = f.queue()
        f.sent.clear()
        f.edit("member", "REPLACE", outdated, tracks = listOf(4), index = 0, requestId = "member_replace_2")
        val acknowledgement = f.sent.single { it.second.type == "LAN_QUEUE_EDIT_RESULT" }
        assertEquals("member", acknowledgement.first)
        val result = Json.parseToJsonElement(LanCodec.encode(acknowledgement.second)).jsonObject
            .getValue("queueEditResult").jsonObject
        assertEquals("member_replace_2", result.getValue("requestId").jsonPrimitive.content)
        assertEquals(f.version(), result.getValue("revision").jsonPrimitive.long)
        assertEquals("STALE", result.getValue("code").jsonPrimitive.content)
        assertEquals(confirmed, f.queue())
        assertTrue(f.sent.any { it.first == "member" && it.second.code == "STALE" })
        assertTrue(f.sent.any { it.first == "member" && it.second.type == "LAN_QUEUE_STATE" })
    }

    @Test fun aDeniedMoveAcknowledgesFailureWithoutChangingTheQueueOrPlayback() {
        val f = Fixture()
        f.initial(listOf(1, 2))
        f.room.request("host", LanMessage("LAN_PERMISSIONS", permissions = LanPermissions(seek = false)))
        val confirmed = f.queue()
        val playback = f.room.snapshot().playback
        f.sent.clear()
        f.edit("member", "MOVE", f.version(), target = f.ids().last(), placement = "prepend", requestId = "member_move_3")
        val acknowledgement = f.sent.single { it.second.type == "LAN_QUEUE_EDIT_RESULT" }
        val result = Json.parseToJsonElement(LanCodec.encode(acknowledgement.second)).jsonObject
            .getValue("queueEditResult").jsonObject
        assertEquals("member_move_3", result.getValue("requestId").jsonPrimitive.content)
        assertEquals(f.version(), result.getValue("revision").jsonPrimitive.long)
        assertEquals("DENIED", result.getValue("code").jsonPrimitive.content)
        assertEquals(confirmed, f.queue())
        assertEquals(playback, f.room.snapshot().playback)
    }

    @Test fun staleReorderCannotOverwriteAnAcknowledgedInsertion() {
        val f = Fixture()
        f.initial(listOf(1, 2))
        val before = f.ids()
        val version = f.version()
        f.edit("member", "INSERT", version, tracks = listOf(3), placement = "end")
        val committed = f.queue()
        f.edit("member", "REORDER", version, ids = before.reversed())
        assertEquals(committed, f.queue())
        assertTrue(f.sent.any { it.first == "member" && it.second.code == "STALE" })
    }

    @Test fun revokedProgressBlocksEveryQueueMutationWithoutChangingAudio() {
        val f = Fixture()
        f.initial(listOf(1, 2))
        f.room.request("host", LanMessage("LAN_PERMISSIONS", permissions = LanPermissions(seek = false)))
        val before = f.queue()
        val audio = f.room.snapshot().playback
        val id = f.ids().first()
        for (type in listOf("SELECT", "INSERT", "REMOVE", "MOVE", "REORDER", "REPLACE", "REPLACE_CURRENT", "MODE")) {
            f.edit("member", type, f.version(), target = id, ids = f.ids(), tracks = listOf(3), placement = "end")
            assertEquals(type, before, f.queue())
            assertEquals(type, audio, f.room.snapshot().playback)
            assertTrue(type, f.sent.any { it.first == "member" && it.second.code == "DENIED" })
        }
    }

    @Test fun queueOnlyMutationsAndModesLeaveThePlaybackRevisionUntouched() {
        val f = Fixture()
        f.initial(listOf(1, 2, 3))
        val audio = f.room.snapshot().playback
        f.sent.clear()
        f.edit("member", "MOVE", f.version(), target = f.ids().last(), placement = "end")
        f.edit("member", "INSERT", f.version(), tracks = listOf(4), placement = "end")
        f.edit("member", "REMOVE", f.version(), ids = listOf(f.ids()[1]))
        f.edit("member", "MODE", f.version(), repeatMode = 2)
        assertEquals(audio, f.room.snapshot().playback)
        assertEquals(2L, f.queue().getValue("repeatMode").jsonPrimitive.long)
        assertFalse(f.sent.any { it.second.type in setOf("LAN_HOLD", "LAN_HOST_PLAY", "SCHEDULED_ACTION") })
    }

    @Test fun memberCannotIntroducePrivateLocalOrServerSourcesButCanSelectExistingOnes() {
        val f = Fixture()
        f.initial(listOf(1, 2))
        val before = f.queue()
        val local = """{"stableKey":"local:private","channelId":"local","audioId":"private","name":"Local","artist":"Artist"}"""
        f.raw("member", """{"type":"INSERT","baseRevision":${f.version()},"tracks":[$local],"placement":"end"}""")
        assertEquals(before, f.queue())
        assertTrue(f.sent.any { it.second.code == "SOURCE" })
    }

    @Test fun clearingTheQueueClearsTheSharedPlaybackAndCancelsPendingPreparation() {
        val f = Fixture()
        f.initial(listOf(1, 2))
        f.edit("host", "SELECT", f.version(), target = f.ids().first())
        assertTrue(f.room.snapshot().playback.preparing)
        f.edit("member", "REMOVE", f.version(), ids = f.ids())
        assertTrue(f.ids().isEmpty())
        assertNull(f.room.snapshot().playback.track)
        assertFalse(f.room.snapshot().playback.preparing)
        assertFalse(f.room.snapshot().playback.playing)
    }

    @Test fun initialQueueDoesNotRestartAudioAndPausedRemovalKeepsTheRoomPaused() {
        val f = Fixture()
        f.initial(listOf(1, 2, 3), 1)
        assertFalse(f.sent.any { it.second.type == "LAN_HOST_PLAY" || it.second.type == "LAN_HOLD" })
        val track = requireNotNull(f.room.snapshot().queue).entries[1].track
        f.room.request("host", LanMessage("PLAY", intent = "START_PAUSED", track = track, trackTimeSeconds = 42.0))
        assertEquals(42.0, f.room.snapshot().playback.positionSeconds, 0.0)
        assertFalse(f.room.snapshot().playback.playAfterPreparation)
        f.edit("member", "REMOVE", f.version(), ids = listOf(f.ids()[1]))
        assertEquals("netease:3", f.room.snapshot().playback.track?.stableKey)
        assertFalse(f.room.snapshot().playback.playAfterPreparation)
    }

    /** 成员说清楚要哪一首时，房主那边的队列已经变过也不会放成别的，那一首没了也不会让大家停下来 */
    @Test fun aMemberPickingFromAnOlderQueueGetsThatSongOrNothing() {
        val f = Fixture()
        f.initial(listOf(1, 2, 3))
        val seen = f.version()
        val (_, second, third) = f.ids()
        f.edit("host", "MOVE", seen, target = third, anchor = second, placement = "before")
        f.edit("member", "SELECT", seen, target = second)
        assertEquals(second, f.currentId())
        assertEquals("netease:2", f.room.snapshot().playback.track?.stableKey)

        f.edit("host", "REMOVE", f.version(), ids = listOf(third))
        val playback = f.room.snapshot().playback
        f.edit("member", "SELECT", seen, target = third)
        assertEquals(second, f.currentId())
        assertEquals("nobody is paused", playback, f.room.snapshot().playback)
        assertTrue(f.sent.any { it.first == "member" && it.second.code == "STALE" })
    }

    @Test fun rapidStepsAdvanceFromTheLatestSelectionWhileSourceIsStillPreparing() {
        val f = Fixture()
        f.initial(listOf(1, 2, 3))
        val version = f.version()
        f.edit("member", "STEP", version, placement = "next")
        f.edit("member", "STEP", version, placement = "next")
        assertEquals(f.ids().last(), f.currentId())
        assertEquals("netease:3", f.room.snapshot().playback.track?.stableKey)
        f.edit("member", "STEP", version, placement = "next")
        assertFalse(f.room.snapshot().playback.preparing)
        assertFalse(f.room.snapshot().playback.playing)
    }

    @Test fun automaticAdvanceChoosesTheNextDuplicateEntryRatherThanTheFirstStableKey() {
        val f = Fixture()
        f.initial(listOf(1, 1, 2))
        f.edit("host", "SELECT", f.version(), target = f.ids().first())
        val generation = f.room.snapshot().playback.revision
        val stream = LanStreamResource("12345678-1234-1234-1234-123456789abc", "audio/mpeg")
        f.room.request("host", LanMessage("LAN_STREAM_PUBLISHED", loadGeneration = generation, streamResource = stream))
        for (peer in listOf("host", "member")) {
            f.room.request(peer, LanMessage("AUDIO_SOURCE_READY", loadGeneration = generation, mediaId = stream.mediaId))
        }
        for (peer in listOf("host", "member")) {
            f.room.request(peer, LanMessage("LAN_OUTPUT_READY", revision = generation, loadGeneration = generation, mediaId = stream.mediaId))
        }
        assertTrue(f.room.snapshot().playback.playing)
        f.room.request("host", LanMessage("LAN_TRACK_FINISHED", revision = generation, mediaId = stream.mediaId,
            audioSource = "netease:1", track = requireNotNull(f.room.snapshot().queue).entries.first().track))
        assertEquals(f.ids()[1], f.currentId())
    }

    @Test fun sharedQueueRetainsOnlyApprovedPublicArtworkAndRemovesSourceCredentials() {
        val f = Fixture()
        val publicCover = "https://p1.music.126.net/cover/test.jpg?param=300y300"
        val track = ListenTogetherTrack("netease:1", "netease", "1", name = "Song", artist = "Artist",
            coverUrl = publicCover, streamUrl = "https://private.example/audio?token=secret", mediaUri = "/private/music/song")
        f.room.request("host", LanMessage("LAN_QUEUE_EDIT", queueEdit = LanQueueEdit("INITIAL", tracks = listOf(track), currentIndex = 0)))
        val shared = requireNotNull(f.room.snapshot().queue).entries.single().track
        assertEquals(publicCover, shared.coverUrl)
        assertNull(shared.mediaUri)
        assertNull(shared.streamUrl)
        assertTrue(shared.streamUrls.isEmpty())
        f.room.request("member", LanMessage("LAN_QUEUE_EDIT", queueEdit = LanQueueEdit("INSERT", f.version(),
            tracks = listOf(track.copy(coverUrl = "file:///private/cover.jpg")), placement = "end")))
        assertNull(requireNotNull(f.room.snapshot().queue).entries.single().track.coverUrl)
    }

    @Test fun oversizedReplacementLeavesThePreviouslyConfirmedQueueUnchanged() {
        val f = Fixture()
        f.initial(listOf(1, 2))
        val before = f.queue()
        val tracks = (1..2000).map { id -> ListenTogetherTrack("netease:$id", "netease", "$id",
            name = "中".repeat(512), artist = "文".repeat(512)) }
        f.room.request("host", LanMessage("LAN_QUEUE_EDIT", queueEdit = LanQueueEdit("REPLACE", f.version(),
            tracks = tracks, currentIndex = 0)))
        assertEquals(before, f.queue())
        assertTrue(f.sent.any { it.second.code == "QUEUE_LIMIT" })
    }

    @Test fun replacingAPlaylistWithShuffleEnabledStartsAtTheSelectionAndCanRestoreTheNewOrder() {
        val f = Fixture()
        f.initial(listOf(1, 2, 3))
        f.room.request("member", LanMessage("LAN_QUEUE_EDIT", queueEdit = LanQueueEdit("MODE", f.version(), shuffleEnabled = true)))
        f.edit("member", "REPLACE", f.version(), tracks = listOf(4, 5, 6), index = 2)
        val shuffled = requireNotNull(f.room.snapshot().queue)
        assertTrue(shuffled.shuffleEnabled)
        assertEquals("netease:6", shuffled.entries.first().track.stableKey)
        assertEquals(shuffled.entries.first().id, shuffled.currentId)
        assertEquals(setOf("netease:4", "netease:5", "netease:6"), f.keys().toSet())
        f.room.request("member", LanMessage("LAN_QUEUE_EDIT", queueEdit = LanQueueEdit("MODE", f.version(), shuffleEnabled = false)))
        assertEquals(listOf("netease:4", "netease:5", "netease:6"), f.keys())
        assertEquals(f.ids().last(), f.currentId())
    }

    @Test fun addingTheCurrentSongToPlayNextKeepsItsSlotAndDoesNotTouchAudio() {
        val f = Fixture()
        f.initial(listOf(1, 2, 3))
        val before = f.ids()
        val audio = f.room.snapshot().playback
        f.edit("member", "INSERT", f.version(), tracks = listOf(1), placement = "next")
        assertEquals(before, f.ids())
        assertEquals(before.first(), f.currentId())
        assertEquals(audio, f.room.snapshot().playback)
    }

    @Test fun addingTheCurrentSongAgainMovesItsOtherCopySoTheRoomSkipsNothing() {
        for ((placement, order) in mapOf("end" to listOf(0, 1, 3, 2), "next" to listOf(0, 2, 1, 3))) {
            val f = Fixture()
            f.initial(listOf(1, 2, 1, 3))
            val before = f.ids()
            f.edit("member", "INSERT", f.version(), tracks = listOf(1), placement = placement)
            assertEquals(placement, order.map(before::get), f.ids())
            assertEquals(before.first(), f.currentId())
        }
    }

    @Test fun addingToPlayNextAfterClearingTheRoomStartsANewQueue() {
        val f = Fixture()
        f.initial(listOf(1))
        f.edit("member", "REMOVE", f.version(), ids = f.ids())
        f.edit("member", "INSERT", f.version(), tracks = listOf(2), placement = "next")
        assertEquals(listOf("netease:2"), f.keys())
        assertEquals("netease:2", f.room.snapshot().playback.track?.stableKey)
        assertTrue(f.room.snapshot().playback.preparing)
        assertTrue(f.room.snapshot().playback.playAfterPreparation)
    }

    private class Fixture {
        val sent = mutableListOf<Pair<String, LanMessage>>()
        val room = LanRoomEngine("room", "Room", LanClock { 1000.0 }) { peer, message -> sent += peer to message }
        init { room.join("host", "Host", true); room.join("member", "Member", false); sent.clear() }
        fun initial(tracks: List<Int>, index: Int = 0) {
            edit("host", "INITIAL", 0, tracks = tracks, index = index)
            assertFalse("INITIAL must be accepted", sent.any { it.second.type == "LAN_ERROR" })
        }
        fun raw(peer: String, edit: String) {
            room.request(peer, requireNotNull(LanCodec.decode("""{"type":"LAN_QUEUE_EDIT","queueEdit":$edit}""")))
        }
        fun edit(peer: String, type: String, version: Long, target: String? = null, anchor: String? = null,
            ids: List<String> = emptyList(), tracks: List<Int> = emptyList(), index: Int? = null,
            placement: String? = null, repeatMode: Int? = null, requestId: String? = null) {
            raw(peer, buildJsonObject {
                put("type", type); put("baseRevision", version)
                target?.let { put("targetId", it) }; anchor?.let { put("anchorId", it) }
                put("ids", buildJsonArray { ids.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
                put("tracks", buildJsonArray { tracks.forEach { id -> add(track(id)) } })
                index?.let { put("currentIndex", it) }; placement?.let { put("placement", it) }
                repeatMode?.let { put("repeatMode", it) }
                requestId?.let { put("requestId", it) }
            }.toString())
        }
        fun queue(): JsonObject {
            val message = Json.parseToJsonElement(LanCodec.encode(LanMessage("STATE", room = room.snapshot()))).jsonObject
            val value = message.getValue("room").jsonObject["queue"]
            assertNotNull("room must own the complete authoritative queue", value)
            return requireNotNull(value).jsonObject
        }
        fun ids() = queue()["entries"]?.jsonArray.orEmpty().map { it.jsonObject.getValue("id").jsonPrimitive.content }
        fun keys() = queue().getValue("entries").jsonArray.map { it.jsonObject.getValue("track").jsonObject.getValue("stableKey").jsonPrimitive.content }
        fun version() = queue().getValue("revision").jsonPrimitive.long
        fun currentId() = queue()["currentId"]?.jsonPrimitive?.content
        private fun track(id: Int) = buildJsonObject {
            put("stableKey", "netease:$id"); put("channelId", "netease"); put("audioId", "$id")
            put("name", "Song $id"); put("artist", "Artist"); put("durationMs", 120000)
        }
    }
}
