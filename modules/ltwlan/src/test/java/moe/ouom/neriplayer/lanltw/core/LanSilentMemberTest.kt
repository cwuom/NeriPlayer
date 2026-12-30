package moe.ouom.neriplayer.lanltw.core

import moe.ouom.neriplayer.data.model.lan.*
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import org.junit.Assert.*
import org.junit.Test

/** 一台手机接到电话或拔掉耳机后，房间里的其他人要能继续听、切歌和跳转 */
class LanSilentMemberTest {
    /** 按正式客户端的规矩回话：装载总会应答，静音时拒绝预热和起播 */
    private class Phone(val id: String) {
        var silent = false
        var loadFailure: String? = null
        var playing: Long? = null
        var shown: LanMessage? = null
        val errors = mutableListOf<String?>()

        fun answer(message: LanMessage): LanMessage? {
            val load = message.event?.takeIf { it.type == "LOAD_AUDIO_SOURCE" }
            return when {
                load != null -> report("AUDIO_SOURCE_READY", load.revision, load.streamResource).let { ready ->
                    loadFailure?.let { ready.copy(type = "LAN_LOAD_FAILED", revision = null, code = it) } ?: ready
                }
                message.type == "LAN_ARM_PLAYBACK" && silent ->
                    report("LAN_LOAD_FAILED", message.revision, message.streamResource).copy(code = "AUDIO_SUSPENDED")
                message.type == "LAN_ARM_PLAYBACK" -> report("LAN_OUTPUT_READY", message.revision, message.streamResource)
                else -> { follow(message); null }
            }
        }
        private fun follow(message: LanMessage) {
            when (message.type) {
                "LAN_HOLD" -> playing = null
                "SCHEDULED_ACTION" -> {
                    assertFalse("$id must not be asked to play while it is silent", silent)
                    playing = message.revision.takeIf { message.scheduledAction?.type == "PLAY" }
                }
                "LAN_PAUSED_STATE" -> { playing = null; shown = message }
                "LAN_ERROR" -> errors += message.code
            }
        }
        private fun report(type: String, revision: Long?, stream: LanStreamResource?) =
            LanMessage(type, revision = revision, loadGeneration = revision, mediaId = stream?.mediaId)
    }

    private class Fixture(vararg members: String, permissions: LanPermissions = LanPermissions()) {
        var now = 1_000.0
        val sent = mutableListOf<Pair<String, LanMessage>>()
        private val unanswered = ArrayDeque<Pair<String, LanMessage>>()
        val room = LanRoomEngine("r", "Room", LanClock { now }, permissions) { peer, message ->
            sent += peer to message
            unanswered += peer to message
        }
        val host = Phone("host")
        val phones = (listOf(host) + members.map(::Phone)).associateBy { it.id }
        val song = song(1)
        val playback get() = room.snapshot().playback

        init {
            for (phone in phones.values) room.join(phone.id, phone.id, phone === host)
            request("host", "NEXT", song)
            assertEveryonePlays(phones.keys)
        }

        fun song(number: Int) = ListenTogetherTrack("netease:$number", "netease", "$number", name = "Track $number",
            artist = "Artist", durationMs = 120_000)
        fun phone(id: String) = phones.getValue(id)
        /** 和正式客户端一样，除了切歌都带房间当前的歌曲 */
        fun request(id: String, intent: String, track: ListenTogetherTrack? = playback.track, seconds: Double = 0.0) {
            room.request(id, LanMessage("PLAY", intent = intent, track = track, trackTimeSeconds = seconds))
            settle()
        }
        fun send(id: String, message: LanMessage) { room.request(id, message); settle() }

        /** 来电时正在放歌的成员只停自己，不会告诉房间 */
        fun silence(vararg ids: String) = ids.forEach { phone(it).silent = true; phone(it).playing = null }
        fun suspended(id: String, revision: Long = playback.revision) = LanMessage("LAN_LOAD_FAILED", revision = revision,
            loadGeneration = revision, mediaId = stream().mediaId, code = "AUDIO_SUSPENDED").also { phone(id).silent = true }
        fun stream() = LanStreamResource("12345678-1234-1234-1234-123456789abc", "audio/mpeg")

        fun settle() { while (unanswered.isNotEmpty()) answerNext() }
        fun settleUntil(type: String, id: String) {
            while (unanswered.first().let { it.first != id || it.second.type != type }) answerNext()
        }
        private fun answerNext() {
            val (id, message) = unanswered.removeFirst()
            if (message.type == "LAN_HOST_PLAY") room.request(id, LanMessage("LAN_STREAM_PUBLISHED",
                loadGeneration = message.loadGeneration, streamResource = stream()))
            else phone(id).answer(message)?.let { room.request(id, it) }
        }

        fun messages(type: String) = sent.filter { it.second.type == type }
        fun loads() = sent.filter { it.second.event?.type == "LOAD_AUDIO_SOURCE" }.map { it.first }
        fun assertEveryonePlays(ids: Collection<String>) {
            assertTrue(playback.toString(), playback.playing)
            for (phone in phones.values) {
                assertEquals(phone.id, playback.revision.takeIf { phone.id in ids }, phone.playing)
                assertEquals(phone.id, emptyList<String?>(), phone.errors)
            }
        }
    }

    @Test fun theNextSongStartsForEveryoneElse() {
        val f = Fixture("member", "friend"); f.silence("member"); f.sent.clear()
        val next = f.song(2)
        f.request("host", "NEXT", next)
        f.assertEveryonePlays(listOf("host", "friend"))
        assertEquals(next.stableKey, f.playback.track?.stableKey)
        val shown = checkNotNull(f.phone("member").shown)
        assertEquals(next.stableKey, shown.track?.stableKey)
        assertEquals(f.playback.revision, shown.revision)
        assertEquals(f.stream(), shown.streamResource)
    }

    @Test fun aJumpMovesEveryoneElse() {
        val f = Fixture("member", "friend"); f.silence("member"); f.sent.clear()
        f.request("host", "SEEK", seconds = 42.0)
        f.assertEveryonePlays(listOf("host", "friend"))
        assertEquals(42.0, f.playback.positionSeconds, 0.0)
        assertEquals(42.0, f.phone("member").shown?.trackTimeSeconds!!, 0.0)
        assertTrue(f.messages("SCHEDULED_ACTION").none { it.first == "member" })
    }

    @Test fun pausingAndPlayingAgainWorksWhileAMemberIsSilent() {
        val f = Fixture("member", "friend"); f.silence("member")
        repeat(2) {
            f.send("host", LanMessage("PAUSE"))
            assertFalse(f.playback.playing)
            f.request("host", "PLAY_PAUSE")
            f.assertEveryonePlays(listOf("host", "friend"))
        }
    }

    @Test fun twoSilentMembersDoNotHoldTheHostEither() {
        val f = Fixture("member", "friend"); f.silence("member", "friend")
        f.request("host", "NEXT", f.song(2))
        f.assertEveryonePlays(listOf("host"))
        f.request("host", "SEEK", seconds = 12.0)
        f.assertEveryonePlays(listOf("host"))
        f.phone("friend").silent = false
        f.send("friend", LanMessage("SYNC"))
        f.assertEveryonePlays(listOf("host", "friend"))
    }

    @Test fun onlyTheFirstStartAsksASilentMember() {
        val f = Fixture("member", "friend"); f.silence("member"); f.sent.clear()
        f.request("host", "NEXT", f.song(2))
        assertEquals(listOf("host", "member", "friend"), f.loads())
        f.sent.clear(); f.phone("member").loadFailure = "LOCAL_TRANSFER"
        f.request("host", "NEXT", f.song(3))
        f.assertEveryonePlays(listOf("host", "friend"))
        assertEquals(listOf("host", "friend"), f.loads())
        assertEquals(listOf("host", "friend"), f.messages("LAN_ARM_PLAYBACK").map { it.first })
        assertEquals("netease:3", f.phone("member").shown?.track?.stableKey)
    }

    @Test fun aResumedMemberJoinsEveryoneAtTheCurrentPosition() {
        val f = Fixture("member", "friend"); f.silence("member")
        f.request("host", "SEEK", seconds = 10.0)
        f.now = f.playback.executeAtMs + 5_000; f.sent.clear()
        f.phone("member").silent = false
        f.send("member", LanMessage("SYNC"))
        f.assertEveryonePlays(listOf("host", "member", "friend"))
        assertEquals(15.0, f.playback.positionSeconds, 0.0)
        val starts = f.messages("SCHEDULED_ACTION")
        assertEquals(setOf("host", "member", "friend"), starts.map { it.first }.toSet())
        assertEquals(1, starts.map { it.second.serverTimeToExecute }.toSet().size)
        f.request("host", "NEXT", f.song(2))
        f.assertEveryonePlays(listOf("host", "member", "friend"))
    }

    @Test fun pressingPlayAlsoBringsAMemberBackAndNeedsNoPermissionWhileTheRoomPlays() {
        val f = Fixture("member", permissions = LanPermissions(playPause = false)); f.silence("member")
        f.request("host", "SEEK", seconds = 10.0)
        f.phone("member").silent = false
        f.request("member", "SEEK", seconds = 0.0)
        f.assertEveryonePlays(listOf("host"))
        f.request("member", "PLAY_PAUSE")
        f.assertEveryonePlays(listOf("host", "member"))
    }

    @Test fun aMemberWhoReturnsToAPausedRoomNeedsPermissionToStartItButIsNoLongerLeftOut() {
        val f = Fixture("member", permissions = LanPermissions(playPause = false)); f.silence("member")
        f.request("host", "NEXT", f.song(2))
        f.send("host", LanMessage("PAUSE"))
        f.phone("member").silent = false
        f.request("member", "PLAY_PAUSE")
        assertEquals(listOf<String?>("DENIED"), f.phone("member").errors)
        assertFalse(f.playback.playing)
        f.phone("member").errors.clear()
        f.request("host", "PLAY_PAUSE")
        f.assertEveryonePlays(listOf("host", "member"))
    }

    @Test fun aMemberWhoReturnsDuringThePreparationIsWaitedFor() {
        for (intent in listOf("SYNC", "RETRY")) {
            val f = Fixture("member", "friend"); f.silence("member")
            f.request("host", "NEXT", f.song(2)); f.sent.clear()
            f.room.request("host", LanMessage("PLAY", intent = "SEEK", track = f.song(2), trackTimeSeconds = 20.0))
            f.settleUntil("LAN_ARM_PLAYBACK", "friend")
            f.phone("member").silent = false
            f.room.request("member", if (intent == "SYNC") LanMessage("SYNC") else LanMessage("PLAY", intent = intent, track = f.song(2)))
            f.settle()
            f.assertEveryonePlays(listOf("host", "member", "friend"))
            assertEquals(20.0, f.playback.positionSeconds, 0.0)
            assertEquals(1, f.messages("SCHEDULED_ACTION").map { it.second.revision }.toSet().size)
        }
    }

    @Test fun aMemberWhoReturnsJustBeforeTheAgreedStartMovesItForEveryone() {
        val f = Fixture("member", "friend"); f.silence("member")
        f.request("host", "SEEK", seconds = 5.0)
        val agreed = f.playback; f.now = agreed.executeAtMs - 300; f.sent.clear()
        f.phone("member").silent = false
        f.send("member", LanMessage("SYNC"))
        val types = f.sent.filter { it.first == "friend" }.map { it.second.type }
        assertTrue("the agreed start is cancelled first: $types", types.indexOf("LAN_HOLD") in 0 until types.indexOf("SCHEDULED_ACTION"))
        f.assertEveryonePlays(listOf("host", "member", "friend"))
        assertEquals("nothing has sounded yet", 5.0, f.playback.positionSeconds, 0.0)
        assertTrue(f.playback.executeAtMs > agreed.executeAtMs)
    }

    @Test fun aMemberWhoReturnsDuringAPausedPreparationCanStartTheRoom() {
        val f = Fixture("member"); f.silence("member")
        f.request("host", "NEXT", f.song(2))
        f.send("host", LanMessage("PAUSE"))
        f.room.request("host", LanMessage("PLAY", intent = "SEEK", track = f.song(2), trackTimeSeconds = 20.0))
        assertTrue(f.playback.preparing)
        assertFalse(f.playback.playAfterPreparation)
        f.phone("member").silent = false
        f.request("member", "PLAY_PAUSE")
        f.assertEveryonePlays(listOf("host", "member"))
        assertEquals(20.0, f.playback.positionSeconds, 0.0)
    }

    @Test fun aJumpInAPausedRoomKeepsASilentMemberAtTheSamePosition() {
        val f = Fixture("member", "friend"); f.silence("member")
        f.request("host", "NEXT", f.song(2))
        f.send("host", LanMessage("PAUSE")); f.sent.clear()
        f.request("host", "SEEK", seconds = 33.0)
        assertFalse(f.playback.playing)
        assertEquals(listOf("host", "friend"), f.messages("SCHEDULED_ACTION").map { it.first })
        assertEquals(33.0, f.phone("member").shown?.trackTimeSeconds!!, 0.0)
    }

    @Test fun anInterruptionDuringTheCountdownReleasesTheOthersAtTheUsualLead() {
        val f = Fixture("member", "friend"); f.sent.clear()
        f.room.request("host", LanMessage("PLAY", intent = "SEEK", track = f.song, trackTimeSeconds = 5.0))
        f.settleUntil("LAN_ARM_PLAYBACK", "member")
        val generation = f.playback.revision
        for (id in listOf("host", "friend")) f.room.request(id, LanMessage("LAN_OUTPUT_READY", revision = generation,
            loadGeneration = generation, mediaId = f.stream().mediaId))
        assertTrue(f.messages("SCHEDULED_ACTION").isEmpty())
        f.now += 400
        f.send("member", f.suspended("member"))
        f.assertEveryonePlays(listOf("host", "friend"))
        assertEquals(f.now + 1_000, f.playback.executeAtMs, 0.0)
        assertEquals(generation, f.playback.revision)
    }

    @Test fun anInterruptionWhileLoadingStopsNobodyElse() {
        val f = Fixture("member", "friend"); f.sent.clear()
        f.room.request("host", LanMessage("PLAY", intent = "SEEK", track = f.song, trackTimeSeconds = 5.0))
        f.send("member", f.suspended("member"))
        f.assertEveryonePlays(listOf("host", "friend"))
        assertTrue(f.messages("SCHEDULED_ACTION").none { it.first == "member" })
    }

    @Test fun aRefusalThePhoneDoesNotRememberSkipsOnlyThatStart() {
        // 苹果手机在通话中装载就会失败，旧版应用没有记下这次中断；一直跳过它，通话结束后它会以为自己在播放，却没有声音
        val f = Fixture("member", "friend"); f.phone("member").loadFailure = "AUDIO_SUSPENDED"; f.sent.clear()
        repeat(2) { number ->
            f.request("host", "NEXT", f.song(2 + number))
            f.assertEveryonePlays(listOf("host", "friend"))
            assertEquals("netease:${2 + number}", f.phone("member").shown?.track?.stableKey)
        }
        assertEquals(2, f.loads().count { it == "member" })
        f.phone("member").loadFailure = null
        f.request("host", "NEXT", f.song(4))
        f.assertEveryonePlays(listOf("host", "member", "friend"))
    }

    @Test fun aPhoneThatConnectsDuringACallInterruptsTheOthersOnlyOnce() {
        for (remembers in listOf(false, true)) {
            val f = Fixture("friend", "member"); f.now = f.playback.executeAtMs + 5_000
            val phone = f.phone("member")
            if (remembers) phone.silent = true else phone.loadFailure = "AUDIO_SUSPENDED"
            f.room.leave("member"); f.room.request("host", LanMessage("PLAY", intent = "PLAY_PAUSE", track = f.song))
            phone.playing = null
            f.room.join("member", "member", false); f.settle()
            f.assertEveryonePlays(listOf("host", "friend"))
            val plan = f.playback; f.sent.clear()

            // 连接上约一秒后对时才完成，手机会自动补发一次
            f.now += 1_000
            f.send("member", LanMessage("SYNC", intent = LAN_SYNC_CLOCK))

            assertEquals(emptyList<LanMessage>(), f.sent.map { it.second })
            assertEquals(plan, f.playback)

            // 通话结束后用户点“重新同步”，仍要回到房间里
            phone.silent = false; phone.loadFailure = null
            f.send("member", LanMessage("SYNC"))
            f.assertEveryonePlays(listOf("host", "member", "friend"))
        }
    }

    @Test fun aPhoneWithSoundIsStillAskedAgainWhenItsClockIsReady() {
        val f = Fixture("member", "friend"); f.sent.clear()
        f.room.request("host", LanMessage("PLAY", intent = "SEEK", track = f.song, trackTimeSeconds = 5.0))
        f.send("member", LanMessage("SYNC", intent = LAN_SYNC_CLOCK))
        assertEquals(2, f.loads().count { it == "member" })
        f.assertEveryonePlays(listOf("host", "member", "friend"))
    }

    @Test fun aSilentMemberThatCannotLoadIsNotAskedAgainAndAgain() {
        val f = Fixture("member", "friend"); f.silence("member")
        f.request("host", "SEEK", seconds = 5.0)
        val plan = f.playback; f.sent.clear()
        f.send("member", f.suspended("member").copy(code = LAN_AUDIO_NOT_SEEKABLE))
        assertTrue(f.sent.toString(), f.sent.isEmpty())
        assertEquals(plan, f.playback)
    }

    @Test fun aLateAnswerFromTheInterruptedLoadDoesNotArmTheSilentMember() {
        val f = Fixture("member", "friend"); f.sent.clear()
        f.room.request("host", LanMessage("PLAY", intent = "SEEK", track = f.song, trackTimeSeconds = 5.0))
        val generation = f.playback.revision
        fun ready(id: String) = f.room.request(id, LanMessage("AUDIO_SOURCE_READY", loadGeneration = generation, mediaId = f.stream().mediaId))
        f.room.request("member", f.suspended("member"))
        ready("host"); ready("friend"); ready("member")
        assertEquals(listOf("host", "friend"), f.messages("LAN_ARM_PLAYBACK").map { it.first })
        assertEquals(listOf("host", "friend"), f.room.snapshot().members.filterNot { it.outputReady }.map { it.id })
    }

    @Test fun anOutdatedSyncDoesNotMakeTheOthersWaitForASilentMember() {
        val f = Fixture("member", "friend"); f.silence("member")
        f.request("host", "SEEK", seconds = 5.0)
        val old = f.playback.revision
        f.room.request("host", LanMessage("PLAY", intent = "SEEK", track = f.song, trackTimeSeconds = 9.0))
        f.send("member", LanMessage("SYNC", revision = old, mediaId = f.stream().mediaId))
        f.assertEveryonePlays(listOf("host", "friend"))
        assertEquals(9.0, f.playback.positionSeconds, 0.0)
    }

    @Test fun anInterruptionAfterTheCommitKeepsTheAgreedStart() {
        val f = Fixture("member", "friend")
        f.request("host", "SEEK", seconds = 5.0)
        val plan = f.playback; f.sent.clear()
        f.phone("member").playing = null
        f.send("member", f.suspended("member"))
        assertEquals(plan, f.playback)
        f.assertEveryonePlays(listOf("host", "friend"))
        assertEquals(listOf("member" to "LAN_PAUSED_STATE"), f.sent.map { it.first to it.second.type })
    }

    @Test fun aSilentHostStillStopsTheWholeRoom() {
        for (committed in listOf(false, true)) {
            val f = Fixture("member", "friend"); f.silence("member")
            f.request("host", "SEEK", seconds = 5.0)
            if (!committed) {
                f.room.request("host", LanMessage("PLAY", intent = "SEEK", track = f.song, trackTimeSeconds = 6.0))
                f.settleUntil("LAN_ARM_PLAYBACK", "host")
            }
            f.sent.clear()
            f.send("host", f.suspended("host"))
            assertFalse(f.playback.playing)
            assertFalse(f.playback.preparing)
            assertEquals(f.phones.keys, f.messages("LAN_HOLD").map { it.first }.toSet())
            assertEquals(setOf<String?>("AUDIO_SUSPENDED"), f.messages("LAN_ERROR").map { it.second.code }.toSet())
            assertTrue(f.phones.values.all { it.playing == null })
        }
    }

    @Test fun anAudibleMemberThatFailsStillStopsTheRoom() {
        val f = Fixture("member", "friend"); f.silence("member")
        f.request("host", "NEXT", f.song(2))
        f.phone("friend").loadFailure = "LOCAL_TRANSFER"
        f.request("host", "NEXT", f.song(3))
        assertFalse(f.playback.playing)
        assertFalse(f.playback.preparing)
        assertEquals(listOf<String?>("LOCAL_TRANSFER"), f.phone("friend").errors)
    }

    @Test fun aReportFromAnEarlierStartDoesNotSilenceAnyone() {
        val f = Fixture("member"); val old = f.playback.revision
        f.request("host", "SEEK", seconds = 5.0); f.sent.clear()
        f.send("member", f.suspended("member", old))
        f.phone("member").silent = false
        assertTrue(f.sent.isEmpty())
        f.request("host", "SEEK", seconds = 6.0)
        f.assertEveryonePlays(listOf("host", "member"))
    }

    @Test fun aReportAtTheDeadlineIsATimeoutLikeAnyOtherAnswer() {
        val f = Fixture("member")
        f.room.request("host", LanMessage("PLAY", intent = "SEEK", track = f.song, trackTimeSeconds = 5.0))
        f.settleUntil("LAN_ARM_PLAYBACK", "member")
        f.now += 30_000
        f.send("member", f.suspended("member"))
        assertFalse(f.playback.playing)
        assertFalse(f.playback.preparing)
        assertEquals(listOf<String?>("LOAD_TIMEOUT"), f.host.errors)
    }

    @Test fun nobodyIsShownAsWaitingForASilentMember() {
        val f = Fixture("member", "friend"); f.silence("member")
        f.request("host", "NEXT", f.song(2))
        f.room.request("host", LanMessage("PLAY", intent = "SEEK", track = f.song(2), trackTimeSeconds = 5.0))
        assertEquals(listOf("host", "friend"), f.room.snapshot().members.filterNot { it.outputReady }.map { it.id })
    }

    @Test fun aSilentMemberAloneCannotStartARoomWithoutItsHost() {
        val f = Fixture("member"); f.silence("member")
        f.request("host", "SEEK", seconds = 5.0)
        f.room.leave("host"); f.sent.clear()
        f.room.request("member", LanMessage("PLAY", intent = "PLAY_PAUSE", track = f.song))
        f.room.request("member", f.suspended("member"))
        assertTrue(f.messages("SCHEDULED_ACTION").isEmpty())
        assertFalse(f.playback.playing)
    }

    @Test fun aSilentMemberDoesNotLimitTheDownloadTimeOfTheOthers() {
        val f = Fixture("member")
        val complete = LanStreamResource("22345678-1234-1234-1234-123456789abc", "audio/flac", 10_000, sha256 = "a".repeat(64))
        f.room.request("host", LanMessage("PLAY", intent = "NEXT", track = f.song(2)))
        f.room.request("host", LanMessage("LAN_STREAM_PUBLISHED", loadGeneration = f.playback.revision, streamResource = complete))
        assertTrue(f.playback.preparing)
        f.room.request("member", f.suspended("member").copy(mediaId = complete.mediaId))
        f.now += 20_000
        f.room.request("host", LanMessage("LAN_TRANSFER_PROGRESS", loadGeneration = f.playback.revision, mediaId = complete.mediaId,
            receivedBytes = 5_000, totalBytes = 10_000))
        f.now += 20_000; f.room.tick()
        assertTrue("only the host still downloads", f.playback.preparing)
        f.now += 10_000; f.room.tick()
        assertFalse(f.playback.preparing)
    }

    @Test fun aMemberWhoReturnsDuringADownloadGetsItsOwnTimeLimit() {
        val f = Fixture("member")
        val complete = LanStreamResource("22345678-1234-1234-1234-123456789abc", "audio/flac", 10_000, sha256 = "a".repeat(64))
        f.room.request("host", LanMessage("PLAY", intent = "NEXT", track = f.song(2)))
        f.room.request("host", LanMessage("LAN_STREAM_PUBLISHED", loadGeneration = f.playback.revision, streamResource = complete))
        f.room.request("member", f.suspended("member").copy(mediaId = complete.mediaId))
        f.now += 10_000
        f.room.request("member", LanMessage("SYNC"))
        fun progress(id: String, bytes: Long) = f.room.request(id, LanMessage("LAN_TRANSFER_PROGRESS",
            loadGeneration = f.playback.revision, mediaId = complete.mediaId, receivedBytes = bytes, totalBytes = 10_000))
        f.now += 20_000; progress("host", 5_000); progress("member", 2_000)
        assertEquals(2_000L, f.room.snapshot().members.first { it.id == "member" }.receivedBytes)
        f.now += 20_000; progress("host", 9_000); f.room.tick()
        assertTrue(f.playback.preparing)
        f.now += 10_000; f.room.tick()
        assertFalse("the member stopped downloading 30 s ago", f.playback.preparing)
    }
}
