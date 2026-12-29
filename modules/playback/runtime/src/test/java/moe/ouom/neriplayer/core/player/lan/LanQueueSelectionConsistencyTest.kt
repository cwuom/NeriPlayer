package moe.ouom.neriplayer.core.player.lan

import android.app.Application
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.PlayerScriptPort
import moe.ouom.neriplayer.core.player.lan.queue.LanPlayerQueueBinding
import moe.ouom.neriplayer.core.player.runtime.stats.PlaybackStatsOwner
import moe.ouom.neriplayer.core.player.testing.FakeExoPlayer
import moe.ouom.neriplayer.core.player.testing.FakeListenTogetherAccess
import moe.ouom.neriplayer.core.player.testing.PlayerTestEnvironment
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lan.LanQueueEdit
import moe.ouom.neriplayer.data.model.lan.LanQueueEntry
import moe.ouom.neriplayer.data.model.lan.LanQueueState
import moe.ouom.neriplayer.data.model.lan.LanStreamResource
import moe.ouom.neriplayer.data.model.ltw.room.ListenTogetherRoomSettings
import moe.ouom.neriplayer.data.model.ltw.room.ListenTogetherRoomState
import moe.ouom.neriplayer.data.model.ltw.room.ListenTogetherRoomStatuses
import moe.ouom.neriplayer.data.model.ltw.session.ListenTogetherSessionState
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class LanQueueSelectionConsistencyTest {
    private val manager = PlayerManager

    @Test fun aMemberSelectionUsesItsOwnMetadataAndPersistedPositionBeforeAudioPreparationCompletes() = withPlayer {
        val adapter = LanPlayerAdapter { true }
        val next = song(2)
        LanPlayerQueueBinding.remember(listOf(next))

        adapter.sharedQueue(queue(2, listOf(next), "2"))

        assertSame(next, manager.currentSongFlow.value)
        assertEquals(listOf(next), manager.currentQueueFlow.value)
        assertEquals(0L, manager.playbackPositionFlow.value)
        assertNull(manager.currentMediaUrlFlow.value)
        assertFalse(manager.isPlayingFlow.value)
        assertFalse(it.commands.any { command -> command == "play" || command == "prepare" })
        val snapshot = requireNotNull(manager.statePersistence.prepareStatePersist(shouldResumePlayback = false))
            .snapshotForTest
        assertSame(next, snapshot.queue.playlist[snapshot.playback.index])
        assertNull(snapshot.playback.mediaUrl)
        assertEquals(0L, snapshot.playback.positionMs)
    }

    @Test fun leavingAfterAnUnpreparedMemberSelectionKeepsTheNextRoomTrackAndQueueConsistent() = withPlayer {
        val adapter = LanPlayerAdapter { true }
        val before = LanGuestPlaybackSnapshot.capture()
        adapter.rememberOriginalPlaybackForTest(before)
        val next = song(2)
        LanPlayerQueueBinding.remember(listOf(next))

        adapter.sharedQueue(queue(2, listOf(next), "2"))
        adapter.end()

        val nextQueue = requireNotNull(adapter.currentQueue())
        val selected = nextQueue.entries.single { entry -> entry.id == nextQueue.currentId }.track
        assertEquals(selected.stableKey, adapter.currentTrack()?.stableKey)
        assertEquals("netease:2", selected.stableKey)
        assertEquals(0.0, adapter.positionSeconds(), 0.0)
        assertNull(manager.currentMediaUrlFlow.value)
        assertFalse(adapter.isPlaying())
    }

    @Test fun aPreviouslyMixedQueueSnapshotUsesItsSelectedSongWithoutReusingOlderProgress() = withPlayer {
        val adapter = LanPlayerAdapter { true }
        it.isPlaying = true
        manager.publishCurrentQueue(listOf(song(2)), 0)

        val selected = requireNotNull(adapter.currentQueue()).entries.single().track

        assertEquals("netease:2", selected.stableKey)
        assertEquals(selected.stableKey, adapter.currentTrack()?.stableKey)
        assertEquals(0.0, adapter.positionSeconds(), 0.0)
        assertFalse(adapter.isPlaying())
    }

    @Test fun selectingAnotherOccurrenceOfTheSameSongResetsOnlyItsPlaybackProgress() = withPlayer {
        val adapter = LanPlayerAdapter { true }
        val original = requireNotNull(manager.currentSongFlow.value)
        val entries = listOf(LanQueueEntry("first", track(original)), LanQueueEntry("second", track(original)))
        LanPlayerQueueBinding.remember(listOf(original, original))
        adapter.sharedQueue(LanQueueState(1, entries, "first"))
        assertEquals(42_000L, manager.playbackPositionFlow.value)

        adapter.sharedQueue(LanQueueState(2, entries, "second"))

        assertSame(original, manager.currentSongFlow.value)
        assertEquals(1, manager.currentIndex)
        assertEquals(0L, manager.playbackPositionFlow.value)
        assertNull(manager.currentMediaUrlFlow.value)
    }

    @Test fun completingGuestPreparationDuringAPendingMoveKeepsTheWholeQueueAndCurrentOccurrence() = withPlayer {
        val adapter = LanPlayerAdapter { false }
        val songs = listOf(song(1), song(2), song(3))
        manager.publishCurrentQueue(songs, 1)
        manager.nowPlaying.publishCurrentSong(songs[1])
        adapter.sharedQueue(queue(1, songs, "2"))
        LanPlayerQueueBinding.onCommand = {}
        LanPlayerQueueBinding.onProjectionChanged = { visible, index -> manager.queueCommands.applyRemoteQueueUpdateImpl(visible, index) }
        assertTrue(LanPlayerQueueBinding.moveEntry("3", null, "prepend"))
        assertEquals(listOf(songs[2], songs[0], songs[1]), manager.currentQueueFlow.value)

        adapter.publishRoomSong(track(songs[1]), 0L, null)

        assertEquals(listOf(songs[2], songs[0], songs[1]), manager.currentQueueFlow.value)
        assertEquals(2, manager.currentIndex)
        assertSame(songs[1], manager.currentSongFlow.value)
        assertTrue(LanPlayerQueueBinding.hasPendingMoves)
    }

    @Test fun aModIsToldWhetherThereIsASongOnEitherSide() = withPlayer {
        fun sides() = PlayerScriptPort.canStep(forward = false) to PlayerScriptPort.canStep(forward = true)
        assertEquals("a single song", false to false, sides())
        val songs = listOf(song(1), song(2), song(3))
        manager.publishCurrentQueue(songs, 0)
        assertEquals(false to true, sides())
        manager.publishCurrentQueue(songs, 1)
        assertEquals(true to true, sides())
        manager.publishCurrentQueue(songs, 2)
        assertEquals(true to false, sides())
        LanPlayerAdapter { true }.sharedQueue(queue(2, listOf(song(1)), "1"))
        assertEquals("the queue of a room is somewhere else", true to true, sides())
    }

    @Test fun theRecordOnlySlidesToASongTheRoomReallyHas() = withPlayer {
        fun sides() = PlayerScriptPort.hasSongTowards(forward = false) to PlayerScriptPort.hasSongTowards(forward = true)
        val songs = listOf(song(1), song(2), song(3))
        manager.publishCurrentQueue(songs, 0)
        assertEquals("without a room the own queue counts", false to true, sides())
        val adapter = LanPlayerAdapter { true }
        adapter.sharedQueue(queue(2, songs, "3"))
        assertEquals("one more step would pause the room", true to false, sides())
        adapter.sharedQueue(queue(3, listOf(song(1)), "1"))
        assertEquals(false to false, sides())
    }

    /** 房主还没答复时又拖了一次，第二首得真的有，不然封面停在一张空的上面 */
    @Test fun aSecondSongAheadOnlyCountsWhenItIsThere() = withPlayer {
        fun around(song: SongItem) = listOf(-2, -1, 1, 2).map { distance -> PlayerScriptPort.hasSongBeside(song, distance) }
        val songs = listOf(song(1), song(2), song(3))
        manager.publishCurrentQueue(songs, 1)
        assertEquals("without a room", listOf(false, true, true, false), around(songs[1]))
        val adapter = LanPlayerAdapter { false }
        LanPlayerQueueBinding.remember(songs)
        adapter.sharedQueue(queue(2, songs, "2"))
        assertEquals("in a room", listOf(false, true, true, false), around(manager.currentQueueFlow.value[1]))
        adapter.sharedQueue(queue(3, songs, "2").copy(repeatMode = Player.REPEAT_MODE_ALL))
        assertEquals("it goes round", listOf(true, true, true, true), around(manager.currentQueueFlow.value[1]))
    }

    /** 同一首歌排了两次：歌没有变，但放到的已经是另一项了 */
    @Test fun theSameSongTwiceInAQueueIsTwoPlaces() = withPlayer {
        val songs = listOf(song(1), song(1), song(2))
        manager.publishCurrentQueue(songs, 0)
        fun places() = listOf(0, 1, 2).map { distance -> PlayerScriptPort.queuedBeside(songs[0], distance)?.let { it.index to it.entryId } }
        assertEquals(listOf(0 to null, 1 to null, 2 to null), places())
        manager.selectQueueIndex(1)
        assertEquals(1, PlayerScriptPort.queueIndexFlow.value)
        assertEquals(listOf(1 to null, 2 to null, null), places())

        val adapter = LanPlayerAdapter { true }
        val entries = listOf(LanQueueEntry("first", track(songs[0])), LanQueueEntry("second", track(songs[1])), LanQueueEntry("other", track(songs[2])))
        LanPlayerQueueBinding.remember(songs)
        adapter.sharedQueue(LanQueueState(1, entries, "first"))
        assertEquals(listOf(0 to "first", 1 to "second", 2 to "other"), places())
        adapter.sharedQueue(LanQueueState(2, entries, "second"))
        assertEquals(1, PlayerScriptPort.queueIndexFlow.value)
        assertEquals(listOf(1 to "second", 2 to "other", null), places())
        manager.publishCurrentQueue(manager.currentQueueFlow.value, 2)
        assertNull("the song and the queue do not match right now", PlayerScriptPort.queuedBeside(songs[0], 0)?.index)
    }

    /** 只说「下一首」的话，房主照自己那边现在的队列算，可能换成没有看到过的歌，到头了还会让整个房间暂停 */
    @Test fun theRoomIsAskedForTheVerySongThatWasShown() = withPlayer {
        val songs = listOf(song(1), song(2), song(3))
        manager.publishCurrentQueue(songs, 0)
        assertFalse("without a room it is an ordinary step", PlayerScriptPort.pickInRoom(songs[0], 1))
        val sent = mutableListOf<LanQueueEdit>()
        val adapter = LanPlayerAdapter { false }
        LanPlayerQueueBinding.onCommand = sent::add
        LanPlayerQueueBinding.remember(songs)
        adapter.sharedQueue(queue(2, songs, "2").copy(repeatMode = Player.REPEAT_MODE_ALL, shuffleEnabled = true))
        val shown = manager.currentQueueFlow.value
        // 房间的随机队列绕回开头时不重新洗牌，所以也看得到是哪一首
        for ((distance, id) in listOf(1 to 3L, 2 to 1L, 0 to 2L, -1 to 1L)) {
            assertEquals(id, PlayerScriptPort.songBeside(shown[1], distance)?.id)
            assertTrue(PlayerScriptPort.pickInRoom(shown[1], distance))
            assertEquals(LanQueueEdit("SELECT", 2, targetId = "$id"), sent.last())
        }
        assertFalse("nobody knows what is beside a song from elsewhere", PlayerScriptPort.pickInRoom(song(9), 1))

        // 房主还没答复时连着拖了两次，第二次已经过了队尾
        adapter.sharedQueue(queue(3, songs, "2"))
        assertTrue(PlayerScriptPort.pickInRoom(shown[1], 2))
        assertEquals("nothing is sent, one more step would pause the room", 4, sent.size)
    }

    @Test fun oneKeyForShuffleAndRepeatIsOneChangeInARoom() = withPlayer {
        val sent = mutableListOf<LanQueueEdit>()
        val adapter = LanPlayerAdapter { false }
        LanPlayerQueueBinding.onCommand = sent::add
        adapter.sharedQueue(queue(3, listOf(song(1), song(2)), "1").copy(repeatMode = Player.REPEAT_MODE_ALL, shuffleEnabled = true))
        PlayerScriptPort.setModes(Player.REPEAT_MODE_OFF, shuffleEnabled = false)
        assertEquals(LanQueueEdit("MODE", 3, repeatMode = Player.REPEAT_MODE_OFF, shuffleEnabled = false), sent.single())
        assertEquals("the host decides", Player.REPEAT_MODE_ALL to true, manager.repeatModeFlow.value to manager.shuffleModeFlow.value)
        assertEquals(false, manager.shuffleChoice?.enabled)
    }

    @Test fun withoutARoomBothModesChangeAtOnceAndNullKeepsOne() = withPlayer {
        LanPlaybackBinding.clear()
        manager.publishCurrentQueue(listOf(song(1), song(2)), 0)
        fun modes() = manager.repeatModeFlow.value to manager.shuffleModeFlow.value
        PlayerScriptPort.setModes(Player.REPEAT_MODE_ALL, shuffleEnabled = true)
        assertEquals(Player.REPEAT_MODE_ALL to true, modes())
        `when`(it.player.shuffleModeEnabled).thenReturn(true)
        PlayerScriptPort.setModes(null, shuffleEnabled = false)
        assertEquals(Player.REPEAT_MODE_ALL to false, modes())
        PlayerScriptPort.setModes(Player.REPEAT_MODE_OFF, shuffleEnabled = null)
        assertEquals(Player.REPEAT_MODE_OFF to false, modes())
    }

    /** 房主掉线，或者不让成员控制时，切歌会被拦下，唱片也就不该让人拖过去 */
    @Test fun theRecordStaysWhenTheRoomWouldRefuseTheStep() = withPlayer {
        LanPlaybackBinding.clear()
        manager.publishCurrentQueue(listOf(song(1), song(2), song(3)), 1)
        fun join(status: String, memberControl: Boolean, role: String = "listener") {
            PlayerTestEnvironment.install(FakeListenTogetherAccess().apply {
                sessionState.value = ListenTogetherSessionState(roomId = "ROOM", userUuid = role, role = role)
                roomState.value = ListenTogetherRoomState(
                    roomId = "ROOM", version = 1L, controllerUserUuid = "controller", roomStatus = status,
                    settings = ListenTogetherRoomSettings(allowMemberControl = memberControl)
                )
            })
        }
        join(ListenTogetherRoomStatuses.ACTIVE, memberControl = true)
        assertTrue(PlayerScriptPort.hasSongTowards(forward = true))
        join(ListenTogetherRoomStatuses.CONTROLLER_OFFLINE, memberControl = true)
        assertFalse(PlayerScriptPort.hasSongTowards(forward = true))
        assertTrue("mods are told the same as before", PlayerScriptPort.canStep(forward = true))
        join(ListenTogetherRoomStatuses.ACTIVE, memberControl = false)
        assertFalse(PlayerScriptPort.hasSongTowards(forward = false))
        join(ListenTogetherRoomStatuses.CONTROLLER_OFFLINE, memberControl = false, role = "controller")
        assertTrue("the host itself is free", PlayerScriptPort.hasSongTowards(forward = true))
    }

    @Test fun clearingPendingMovesOnDisconnectRetainsNewlyLoadedMetadata() = withPlayer {
        val adapter = LanPlayerAdapter { true }
        val songs = listOf(song(1), song(2), song(3))
        manager.publishCurrentQueue(songs, 1)
        manager.nowPlaying.publishCurrentSong(songs[1])
        LanPlayerQueueBinding.remember(songs)
        adapter.sharedQueue(queue(1, songs, "2"))
        LanPlayerQueueBinding.onCommand = {}
        LanPlayerQueueBinding.onProjectionChanged = { visible, index -> manager.queueCommands.applyRemoteQueueUpdateImpl(visible, index) }
        assertTrue(LanPlayerQueueBinding.moveEntry("3", null, "prepend"))
        val refreshed = songs[1].copy(matchedLyric = "fresh lyrics", customCoverUrl = "/cache/fresh-cover.png")
        manager.publishCurrentQueue(listOf(songs[2], songs[0], refreshed), 2)
        manager.nowPlaying.publishCurrentSong(refreshed)

        adapter.queueConnectionLost()

        assertEquals(listOf(songs[0], refreshed, songs[2]), manager.currentQueueFlow.value)
        assertSame(refreshed, manager.currentQueueFlow.value[1])
        assertEquals(1, manager.currentIndex)
        assertFalse(LanPlayerQueueBinding.hasPendingMoves)
    }

    @Test fun anOlderPreparationCannotReplaceANewerRoomSelectionOrPersistItsOldProgress() {
        for (hosting in listOf(true, false)) withPlayer { player ->
            val adapter = LanPlayerAdapter { hosting }
            val original = requireNotNull(manager.currentSongFlow.value)
            LanPlayerQueueBinding.remember(listOf(original))
            adapter.sharedQueue(queue(1, listOf(original), "1"))
            adapter.sharedStreamResource(track(original), LanStreamResource(
                "12345678-1234-1234-1234-123456789abc", "audio/mpeg"))
            val next = song(2)
            LanPlayerQueueBinding.remember(listOf(next))
            adapter.sharedQueue(queue(2, listOf(next), "2"))
            val commands = player.commands.toList()

            publishPrepared(adapter, track(original), 42_000)

            assertEquals("netease:2", adapter.currentTrack()?.stableKey)
            assertEquals(listOf(next), manager.currentQueueFlow.value)
            assertEquals(0L, manager.playbackPositionFlow.value)
            assertNull(manager.currentMediaUrlFlow.value)
            assertEquals(commands, player.commands)
            val snapshot = requireNotNull(manager.statePersistence.prepareStatePersist(shouldResumePlayback = false))
                .snapshotForTest
            assertEquals(next, snapshot.queue.playlist[snapshot.playback.index])
            assertEquals(0L, snapshot.playback.positionMs)
            assertNull(snapshot.playback.mediaUrl)
        }
    }

    @Test fun anOlderOccurrencePreparationCannotRestoreItsProgressIntoTheNewOccurrence() = withPlayer {
        val adapter = LanPlayerAdapter { true }
        val original = requireNotNull(manager.currentSongFlow.value)
        val second = original.copy(matchedLyric = "second occurrence lyrics")
        val entries = listOf(LanQueueEntry("first", track(original)), LanQueueEntry("second", track(second)))
        LanPlayerQueueBinding.remember(listOf(original, second))
        adapter.sharedQueue(LanQueueState(1, entries, "first"))
        adapter.sharedStreamResource(track(original), LanStreamResource(
            "12345678-1234-1234-1234-123456789abc", "audio/mpeg"))
        adapter.sharedQueue(LanQueueState(2, entries, "second"))

        publishPrepared(adapter, track(original), 42_000)

        assertEquals(listOf(original, second), manager.currentQueueFlow.value)
        assertEquals(1, manager.currentIndex)
        assertSame(second, manager.currentSongFlow.value)
        assertEquals(0L, manager.playbackPositionFlow.value)
        assertNull(manager.currentMediaUrlFlow.value)
    }

    private fun publishPrepared(adapter: LanPlayerAdapter, preparedTrack: ListenTogetherTrack, positionMs: Long) {
        adapter.publishRoomSong(preparedTrack, positionMs, null)
    }

    private fun withPlayer(check: (FakeExoPlayer) -> Unit) = runTest {
        val previousSession = manager.queueStore.sessionSnapshot()
        val previousSong = manager.currentSongFlow.value
        val previousPosition = manager.playbackPositionFlow.value
        val previousUrl = manager.currentMedia.mediaUrl.value
        val previousUrlAt = manager.currentMedia.resolvedAtMs
        val previousInfo = manager.currentMedia.audioInfo.value
        val previousInitialized = manager.initialized
        val previousPlaying = manager.isPlayingFlow.value
        val previousControl = manager.playbackControlPlayingFlow.value
        val previousWhenReady = manager.playWhenReadyFlow.value
        val previousState = manager.playerPlaybackStateFlow.value
        val previousDuration = manager.playbackProgressOwner.duration.value
        val previousRevision = manager.currentQueueDisplayRevisionFlow.value
        val previousRepeat = manager.repeatModeFlow.value
        val previousRemember = manager.playerPreferences.behavior.rememberLongFormPlaybackProgressEnabled
        val previousLyricon = manager.playerPreferences.lyricOutput.lyriconEnabled
        val previousMain = manager.mainScope
        val previousIo = manager.ioScope
        val previousStats = manager.playbackStatsOwner
        val isolated = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val fake = FakeExoPlayer().apply { playbackState = Player.STATE_READY; positionMs = 42_000 }
        `when`(fake.player.playbackParameters).thenReturn(PlaybackParameters.DEFAULT)
        PlayerTestEnvironment.install()
        fake.installInto(manager, ApplicationProvider.getApplicationContext<Application>()) {
            try {
                manager.runtimeSession.installForTest(
                    mainScope = isolated,
                    ioScope = isolated,
                    playbackStatsOwner = mock(PlaybackStatsOwner::class.java)
                )
                manager.engine.installForTest(initialized = true)
                manager.playerPreferences.updateBehavior { current -> current.copy(rememberLongFormPlaybackProgressEnabled = false) }
                manager.playerPreferences.updateLyricOutput { current -> current.copy(lyriconEnabled = false) }
                manager.publishCurrentQueue(listOf(song(1)), 0)
                manager.nowPlaying.publishCurrentSong(manager.currentQueueFlow.value.single())
                manager.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, 42_000)
                manager.currentMedia.publishMediaUrl("https://m7.music.126.net/old-song.flac")
                manager.currentMedia.markResolvedAt(1234)
                manager.playbackStatus.publishPlaying(PlaybackStatusWriter.ENGINE, true)
                manager.nowPlaying.publishPlaybackControlPlaying(true)
                manager.nowPlaying.publishPlayWhenReady(true)
                manager.nowPlaying.publishPlayerPlaybackState(Player.STATE_READY)
                LanPlaybackBinding.command = { _, _, _ -> }
                check(fake)
            } finally {
                isolated.cancel()
                LanPlaybackBinding.clear()
                manager.applyListenTogetherPlaybackMode(previousRepeat, shuffleEnabled = null)
                manager.queueStore.restoreSession(previousSession.queue, previousSession.shuffleEnabled, previousSession.shuffleRestore)
                manager.nowPlaying.publishCurrentSong(previousSong)
                manager.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, previousPosition)
                manager.currentMedia.publishMediaUrl(previousUrl)
                manager.currentMedia.markResolvedAt(previousUrlAt)
                manager.currentMedia.publishAudioInfo(previousInfo)
                manager.engine.installForTest(initialized = previousInitialized)
                manager.playbackStatus.publishPlaying(PlaybackStatusWriter.ENGINE, previousPlaying)
                manager.nowPlaying.publishPlaybackControlPlaying(previousControl)
                manager.nowPlaying.publishPlayWhenReady(previousWhenReady)
                manager.nowPlaying.publishPlayerPlaybackState(previousState)
                manager.playbackProgressOwner.setDuration(previousDuration)
                manager.nowPlaying.restoreQueueDisplayRevisionForTest(previousRevision)
                manager.playerPreferences.updateBehavior { current -> current.copy(rememberLongFormPlaybackProgressEnabled = previousRemember) }
                manager.playerPreferences.updateLyricOutput { current -> current.copy(lyriconEnabled = previousLyricon) }
                manager.runtimeSession.installForTest(
                    mainScope = previousMain,
                    ioScope = previousIo,
                    playbackStatsOwner = previousStats
                )
                PlayerTestEnvironment.reset()
            }
        }
    }

    private fun queue(revision: Long, songs: List<SongItem>, currentId: String) = LanQueueState(revision,
        songs.map { LanQueueEntry(it.id.toString(), track(it)) }, currentId)
    private fun track(song: SongItem) = requireNotNull(LanPlaybackBinding.track(song))
    private fun song(id: Long) = SongItem(id, "Song $id", "Artist", "Album", 0, 180_000, null,
        channelId = "netease", audioId = "$id")
}
