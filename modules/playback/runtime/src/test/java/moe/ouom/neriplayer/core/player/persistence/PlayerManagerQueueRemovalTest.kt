package moe.ouom.neriplayer.core.player.persistence

import android.app.Application
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.PlayerScriptPort
import moe.ouom.neriplayer.core.player.dlna.session.DlnaCastController
import moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager
import moe.ouom.neriplayer.core.player.heartbeat.DislikesFixture
import moe.ouom.neriplayer.core.player.heartbeat.dislikedSong
import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.core.player.lan.LanPlayerAdapter
import moe.ouom.neriplayer.core.player.lan.queue.LanPlayerQueueBinding
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatSongIdentity
import moe.ouom.neriplayer.data.model.lan.LanQueueEdit
import moe.ouom.neriplayer.data.model.lan.LanQueueEntry
import moe.ouom.neriplayer.data.model.lan.LanQueueState
import moe.ouom.neriplayer.core.player.runtime.stats.PlaybackStatsOwner
import moe.ouom.neriplayer.core.player.testing.FakeExoPlayer
import moe.ouom.neriplayer.core.player.testing.FakeListenTogetherAccess
import moe.ouom.neriplayer.core.player.testing.PlayerTestEnvironment
import moe.ouom.neriplayer.data.history.PlayHistoryRepository
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.SongSourceTags
import moe.ouom.neriplayer.data.model.extension.SongLabels
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import moe.ouom.neriplayer.data.model.ltw.room.ListenTogetherRoomSettings
import moe.ouom.neriplayer.data.model.ltw.room.ListenTogetherRoomState
import moe.ouom.neriplayer.data.model.ltw.room.ListenTogetherRoomStatuses
import moe.ouom.neriplayer.data.model.ltw.session.ListenTogetherSessionState
import moe.ouom.neriplayer.data.model.playback.PlaybackCommand
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.queue.QueueBatchResult
import moe.ouom.neriplayer.data.model.playback.queue.QueueInsertPlacement
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class PlayerManagerQueueRemovalTest {
    private val manager = PlayerManager

    @Test
    fun `LAN replacement and playback modes submit room edits without changing local playback`() {
        val songs = listOf(song(1), song(2), song(3))
        withQueue(songs, currentIndex = 1) { fake, commands ->
            val edits = installRoomQueue(songs, 1)
            val snapshot = manager.currentQueueSnapshot()

            manager.queueCommands.replaceCurrentInQueueAndPlayImpl(song(4))
            manager.cycleRepeatMode()
            manager.setShuffle(true)

            assertSame(snapshot, manager.currentQueueSnapshot())
            assertSame(songs[1], manager.currentSongFlow.value)
            assertEquals(Player.REPEAT_MODE_OFF, manager.repeatModeFlow.value)
            assertFalse(manager.shuffleModeFlow.value)
            assertEquals(POSITION_MS, manager.playbackPositionFlow.value)
            assertEquals(listOf("REPLACE_CURRENT", "MODE", "MODE"), edits.map { it.type })
            assertEquals("netease:4", edits[0].tracks.single().stableKey)
            assertEquals(1L, edits[0].baseRevision)
            assertEquals(Player.REPEAT_MODE_ALL, edits[1].repeatMode)
            assertEquals(true, edits[2].shuffleEnabled)
            assertTrue(fake.commands.isEmpty())
            assertTrue(commands.isEmpty())
        }
    }

    @Test
    fun `LAN reorder addresses the moved occurrence and waits for room acknowledgement`() {
        val songs = listOf(song(1), song(2), song(3))
        withQueue(songs, currentIndex = 1) { fake, commands ->
            val edits = installRoomQueue(songs, 1)
            val snapshot = manager.currentQueueSnapshot()

            assertTrue(manager.queueCommands.reorderQueueImpl(listOf(songs[2], songs[0], songs[1]), 2))

            val edit = edits.single()
            assertEquals("MOVE", edit.type)
            assertEquals("2", edit.targetId)
            assertEquals("prepend", edit.placement)
            assertSame(snapshot, manager.currentQueueSnapshot())
            assertEquals(2, LanPlayerQueueBinding.currentIndex())
            assertTrue(LanPlayerQueueBinding.hasPendingMoves)
            assertEquals(POSITION_MS, manager.playbackPositionFlow.value)
            assertTrue(fake.commands.isEmpty())
            assertTrue(commands.isEmpty())
        }
    }

    /** 没听完的一期播客放到它时接着听，不然从头放几秒就把原来的位置盖掉了；长音频按下一首一直从头放 */
    @Test
    fun `the next podcast episode goes on where it was left while a long song starts over`() {
        val episodes = (1L..2L).map(::episode)
        val long = song(3).copy(durationMs = 1_800_000L)
        withQueue(listOf(episodes[0], episodes[1], long), currentIndex = 0) { _, commands ->
            rememberPlaces(hashMapOf(1L to 120_000L, 2L to 120_000L, 3L to 120_000L))

            assertNull("a renderer would start it from the beginning", manager.dlnaPlayback.peekNextAutoTrack())
            manager.next()
            assertEquals(1, manager.currentIndex)
            assertEquals(long, manager.dlnaPlayback.peekNextAutoTrack())
            assertEquals(120_000L, manager.playbackPositionFlow.value)
            assertEquals(120_000L, manager.resumedPlaybackFlow.value?.positionMs)
            assertEquals(120_000L, commands.last { it.type == "NEXT" }.positionMs)

            manager.next()
            assertEquals(2, manager.currentIndex)
            assertEquals(0L, manager.playbackPositionFlow.value)
            assertNull(manager.resumedPlaybackFlow.value)
        }
    }

    /** 开着随机播放时，点的那期先成为当前歌曲，位置还是上一首的，不能拿来当它的 */
    @Test
    fun `tapping an episode goes on from its own place and tapping it again from where it is now`() {
        val episodes = (1L..3L).map(::episode)
        withQueue(episodes, currentIndex = 0) { _, _ ->
            val places = rememberPlaces(hashMapOf(2L to 60_000L))
            manager.setShuffle(true)
            manager.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, 180_000L)

            manager.playPlaylist(episodes, 1)
            assertEquals(2L, manager.currentSongFlow.value?.id)
            assertEquals(60_000L, manager.playbackPositionFlow.value)
            assertEquals("the one that was playing keeps its own", 180_000L, places[1L])

            manager.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, 71_000L)
            manager.playPlaylist(episodes, 1)
            assertEquals(71_000L, manager.playbackPositionFlow.value)
            manager.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, 80_000L)
            manager.playFromQueue(manager.currentIndex)
            assertEquals(80_000L, manager.playbackPositionFlow.value)

            manager.seekTo(0L, PlaybackCommandSource.REMOTE_SYNC)
            assertEquals("following a room keeps the own place", 80_000L, places[2L])
            manager.seekTo(0L)
            assertEquals(0L, places[2L])
        }
    }

    @Test
    fun `an episode paused on the renderer is remembered`() {
        withQueue(listOf(episode(1L)), currentIndex = 0) { _, _ ->
            val places = rememberPlaces(hashMapOf())
            manager.playbackProgressOwner.resetPersistenceClock()
            ShadowSystemClock.advanceBy(Duration.ofSeconds(20))
            manager.dlnaPlayback.rememberRemotePosition(isPlaying = true, 90_000L, 300_000L)
            assertEquals(90_000L, places[1L])

            manager.playbackStatus.publishPlaying(PlaybackStatusWriter.DLNA, true)
            val saved = mutableListOf<Pair<Long, Boolean>>()
            val previous = manager.statePersistence.replaceScheduleForTest { positionMs, resumes, _ -> saved += positionMs to resumes }
            try {
                manager.dlnaPlayback.rememberRemotePosition(isPlaying = false, 95_000L, 300_000L)
                assertEquals(95_000L, places[1L])

                manager.playbackStatus.publishPlaying(PlaybackStatusWriter.DLNA, false)
                manager.dlnaPlayback.rememberRemotePosition(isPlaying = false, 120_000L, 300_000L)
                assertEquals("only once when it stops", 95_000L, places[1L])
                assertEquals("a restarted app does not go on aloud on the phone", listOf(95_000L to false), saved)

                manager.dlnaPlayback.rememberRemotePosition(isPlaying = true, 120_000L, 300_000L)
                assertEquals("played on with the remote", 120_000L to true, saved.last())

                manager.playbackStatus.publishPlaying(PlaybackStatusWriter.DLNA, true)
                manager.playbackStatus.publishPosition(PlaybackStatusWriter.DLNA, 130_000L)
                manager.dlnaPlayback.rememberRemotePosition(isPlaying = false, 0L, 0L)
                assertEquals("stopped on the renderer", 130_000L to false, saved.last())
                assertEquals(130_000L, places[1L])
            } finally {
                manager.statePersistence.replaceScheduleForTest(previous)
            }
        }
    }

    /** 设备自己接着放下一遍或下一期时没有停顿，手机这边不走平时的放完处理 */
    @Test
    fun `an episode the renderer goes on from without a gap starts over next time`() {
        val episodes = (1L..2L).map { episode(it).copy(durationMs = 60_000L) }
        withQueue(episodes, currentIndex = 0) { _, _ ->
            val places = rememberPlaces(hashMapOf())
            fun nearTheEnd() {
                manager.playbackStatus.publishPosition(PlaybackStatusWriter.DLNA, 45_000L)
                manager.playbackProgressOwner.persistCurrentLongFormProgress()
                assertEquals(45_000L, places[1L])
            }
            val renderer = mock(DlnaCastController::class.java)
            `when`(renderer.isCastingActive()).thenReturn(true)
            val local = DlnaCastManager.replaceForTest(renderer)
            try {
                nearTheEnd()
                manager.nowPlaying.updateRepeatModeSetting(Player.REPEAT_MODE_ONE)
                manager.dlnaPlayback.onDlnaGaplessTransitionedToNext(episodes[0], null)
                assertEquals(0, manager.currentIndex)
                assertEquals("the next round", 0L, places[1L])

                nearTheEnd()
                manager.nowPlaying.updateRepeatModeSetting(Player.REPEAT_MODE_OFF)
                manager.dlnaPlayback.onDlnaGaplessTransitionedToNext(episodes[1], null)
                assertEquals(1, manager.currentIndex)
                assertEquals("the next episode", 0L, places[1L])
            } finally {
                DlnaCastManager.replaceForTest(local)
            }
        }
    }

    @Test
    fun `an episode on repeat starts over next time once it has played through`() {
        withQueue(listOf(episode(1L).copy(durationMs = 60_000L)), currentIndex = 0) { _, _ ->
            val places = rememberPlaces(hashMapOf(1L to 45_000L))
            val listener = manager.createPlaybackPlayerListener()
            listener.onMediaItemTransition(null, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
            assertEquals("only a finished round counts", 45_000L, places[1L])
            listener.onMediaItemTransition(null, Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT)
            assertEquals(0L, places[1L])
        }
    }

    private fun episode(id: Long) = song(id).copy(
        name = "Episode $id", artist = "Night Harbour", album = SongSourceTags.NETEASE + "Night Harbour", albumId = 0L,
        durationMs = 300_000L, channelId = "netease", neteaseArtists = null
    )

    /** 听到哪记在 [places] 里，键是歌曲编号 */
    private fun rememberPlaces(places: MutableMap<Long, Long>): Map<Long, Long> {
        val history = mock(PlayHistoryRepository::class.java) { call ->
            val id = (call.arguments.firstOrNull() as? SongItem)?.id
            when (call.method.name) {
                "rememberedPlaybackPosition" -> places[id] ?: 0L
                "updateRememberedPlaybackPosition", "checkpointRememberedPlaybackPosition" -> {
                    places[id!!] = call.getArgument(1)
                    null
                }
                else -> RETURNS_DEFAULTS.answer(call)
            }
        }
        val repositories = PlayerTestEnvironment.repositories()
        `when`(repositories.playHistoryRepo).thenReturn(history)
        PlayerTestEnvironment.install(repositories = repositories)
        manager.playerPreferences.updateBehavior { it.copy(rememberLongFormPlaybackProgressEnabled = true) }
        return places
    }

    @Test
    fun `solo reorder and playback modes preserve the selected song and publish local commands`() {
        val songs = listOf(song(1), song(2), song(3))
        withQueue(songs, currentIndex = 1) { fake, commands ->
            val reordered = listOf(songs[2], songs[1], songs[0])

            assertTrue(manager.queueCommands.reorderQueueImpl(reordered, 1))
            assertEquals(reordered, manager.currentPlaylist)
            manager.cycleRepeatMode()
            manager.setShuffle(true)

            assertSame(songs[1], manager.currentSongFlow.value)
            assertSame(songs[1], manager.currentPlaylist[manager.currentIndex])
            assertEquals(Player.REPEAT_MODE_ALL, manager.repeatModeFlow.value)
            assertTrue(manager.shuffleModeFlow.value)
            assertEquals(POSITION_MS, manager.playbackPositionFlow.value)
            assertEquals(listOf("SET_QUEUE", "PLAYBACK_MODE", "PLAYBACK_MODE"), commands.map { it.type })
            assertEquals(reordered, commands[0].queue)
            assertEquals(Player.REPEAT_MODE_ALL, commands[1].repeatMode)
            assertEquals(true, commands[2].shuffleEnabled)
            assertTrue(fake.commands.isEmpty())
        }
    }

    @Test
    fun `restricted cloud members cannot replace reorder or change playback modes locally`() {
        val songs = listOf(song(1), song(2), song(3))
        withQueue(songs, currentIndex = 1, listenTogether = cloudMember(allowControl = false)) { fake, commands ->
            val snapshot = manager.currentQueueSnapshot()

            manager.queueCommands.replaceCurrentInQueueAndPlayImpl(song(4))
            assertFalse(manager.queueCommands.reorderQueueImpl(songs.reversed(), 1))
            manager.cycleRepeatMode()
            manager.setShuffle(true)

            assertSame(snapshot, manager.currentQueueSnapshot())
            assertSame(songs[1], manager.currentSongFlow.value)
            assertEquals(Player.REPEAT_MODE_OFF, manager.repeatModeFlow.value)
            assertFalse(manager.shuffleModeFlow.value)
            assertEquals(POSITION_MS, manager.playbackPositionFlow.value)
            assertTrue(fake.commands.isEmpty())
            assertTrue(commands.isEmpty())
        }
    }

    @Test
    fun `setting an explicit repeat mode changes it once and ignores the current mode`() {
        withQueue(listOf(song(1), song(2)), currentIndex = 0) { fake, commands ->
            manager.queueNavigation.setRepeatModeImpl(Player.REPEAT_MODE_ONE)
            manager.queueNavigation.setRepeatModeImpl(Player.REPEAT_MODE_ONE)
            assertEquals(Player.REPEAT_MODE_ONE, manager.repeatModeFlow.value)
            manager.queueNavigation.setRepeatModeImpl(Player.REPEAT_MODE_OFF)
            assertEquals(Player.REPEAT_MODE_OFF, manager.repeatModeFlow.value)

            assertEquals(listOf("PLAYBACK_MODE", "PLAYBACK_MODE"), commands.map { it.type })
            assertEquals(listOf(Player.REPEAT_MODE_ONE, Player.REPEAT_MODE_OFF), commands.map { it.repeatMode })
            assertTrue(fake.commands.isEmpty())
        }
    }

    @Test
    fun `an explicit repeat mode respects room ownership`() {
        val songs = listOf(song(1), song(2))
        withQueue(songs, currentIndex = 0, listenTogether = cloudMember(allowControl = false)) { _, commands ->
            manager.queueNavigation.setRepeatModeImpl(Player.REPEAT_MODE_ALL)
            assertEquals(Player.REPEAT_MODE_OFF, manager.repeatModeFlow.value)
            assertTrue(commands.isEmpty())
        }
        withQueue(songs, currentIndex = 0) { _, commands ->
            val edits = installRoomQueue(songs, 0)
            manager.queueNavigation.setRepeatModeImpl(Player.REPEAT_MODE_ONE)
            // the room has not confirmed the first request, so taking it back must still reach the host
            manager.queueNavigation.setRepeatModeImpl(Player.REPEAT_MODE_OFF)
            assertEquals(listOf(Player.REPEAT_MODE_ONE, Player.REPEAT_MODE_OFF), edits.map { it.repeatMode })
            assertTrue(edits.all { it.type == "MODE" && it.shuffleEnabled == null })
            assertEquals(Player.REPEAT_MODE_OFF, manager.repeatModeFlow.value)
            assertTrue(commands.isEmpty())
        }
    }

    @Test
    fun `an authorized cloud member still cannot replace the room song with device local media`() {
        val songs = listOf(song(1), song(2))
        withQueue(songs, currentIndex = 0, listenTogether = cloudMember(allowControl = true)) { fake, commands ->
            val snapshot = manager.currentQueueSnapshot()
            val local = song(4).copy(channelId = "local", mediaUri = "content://media/external/audio/media/4")

            manager.queueCommands.replaceCurrentInQueueAndPlayImpl(local)

            assertSame(snapshot, manager.currentQueueSnapshot())
            assertSame(songs[0], manager.currentSongFlow.value)
            assertEquals(POSITION_MS, manager.playbackPositionFlow.value)
            assertTrue(fake.commands.isEmpty())
            assertTrue(commands.isEmpty())
        }
    }

    @Test
    fun `remote queue and mode updates bypass local room restrictions without echoing commands`() {
        val songs = listOf(song(1), song(2), song(3))
        withQueue(songs, currentIndex = 1, listenTogether = cloudMember(allowControl = false)) { fake, commands ->
            val edits = installRoomQueue(songs, 1)
            val reordered = songs.reversed()

            assertTrue(manager.queueCommands.reorderQueueImpl(reordered, 1, PlaybackCommandSource.REMOTE_SYNC))
            manager.cycleRepeatMode(PlaybackCommandSource.REMOTE_SYNC)
            manager.setShuffle(true, PlaybackCommandSource.REMOTE_SYNC)

            assertEquals(reordered, manager.currentPlaylist)
            assertSame(songs[1], manager.currentSongFlow.value)
            assertEquals(Player.REPEAT_MODE_ALL, manager.repeatModeFlow.value)
            assertTrue(manager.shuffleModeFlow.value)
            assertEquals(POSITION_MS, manager.playbackPositionFlow.value)
            assertTrue(edits.isEmpty())
            assertTrue(fake.commands.isEmpty())
            assertTrue(commands.isEmpty())
        }
    }

    @Test
    fun `shared queue metadata updates keep the current audio position and player running`() {
        val songs = listOf(song(1), song(2), song(3))
        withQueue(songs, currentIndex = 1) { fake, commands ->
            val adapter = LanPlayerAdapter { true }
            LanPlaybackBinding.command = { _, _, _ -> }
            LanPlayerQueueBinding.remember(songs)
            val entries = songs.mapIndexed { index, song ->
                LanQueueEntry("$index", requireNotNull(LanPlaybackBinding.track(song)))
            }
            try {
                adapter.sharedQueue(LanQueueState(1, entries, "1"))
                adapter.sharedQueue(LanQueueState(2, listOf(entries[1], entries[0]), "1"))

                assertEquals(listOf(songs[1], songs[0]), manager.currentPlaylist)
                assertEquals(0, manager.currentIndex)
                assertSame(songs[1], manager.currentSongFlow.value)
                assertEquals(POSITION_MS, manager.playbackPositionFlow.value)
                assertTrue(manager.isPlayingFlow.value)
                assertFalse(fake.commands.any { it == "stop" || it == "play" || it == "prepare" })
                assertTrue(commands.isEmpty())
            } finally {
                LanPlaybackBinding.clear()
            }
        }
    }

    @Test
    fun `LAN removal waits for the shared queue instead of changing local playback`() {
        withQueue(listOf(song(1), song(2), song(3)), currentIndex = 1) { fake, commands ->
            val snapshot = manager.currentQueueSnapshot()
            LanPlaybackBinding.command = { _, _, _ -> }
            try {
                manager.queueCommands.removeQueueItemsImpl(setOf(0, 1, 2))

                assertSame(snapshot, manager.currentQueueSnapshot())
                assertEquals(POSITION_MS, manager.playbackPositionFlow.value)
                assertTrue(fake.commands.isEmpty())
                assertTrue(commands.isEmpty())
            } finally {
                LanPlaybackBinding.clear()
            }
        }
    }

    @Test
    fun `LAN moves wait for the shared queue without publishing a private order`() {
        withQueue(listOf(song(1), song(2), song(3)), currentIndex = 1) { fake, commands ->
            val snapshot = manager.currentQueueSnapshot()
            LanPlaybackBinding.command = { _, _, _ -> }
            try {
                manager.queueCommands.moveQueueItemImpl(0, 2)

                assertSame(snapshot, manager.currentQueueSnapshot())
                assertEquals(POSITION_MS, manager.playbackPositionFlow.value)
                assertTrue(fake.commands.isEmpty())
                assertTrue(commands.isEmpty())
            } finally {
                LanPlaybackBinding.clear()
            }
        }
    }

    @Test
    fun `LAN insertions wait for the shared queue before adding local rows`() {
        withQueue(listOf(song(1), song(2)), currentIndex = 0) { fake, commands ->
            val snapshot = manager.currentQueueSnapshot()
            LanPlaybackBinding.command = { _, _, _ -> }
            try {
                manager.queueCommands.addToQueueNextImpl(song(3))
                manager.queueCommands.addToQueueEndImpl(song(4))

                assertSame(snapshot, manager.currentQueueSnapshot())
                assertTrue(fake.commands.isEmpty())
                assertTrue(commands.isEmpty())
            } finally {
                LanPlaybackBinding.clear()
            }
        }
    }

    @Test
    fun `queueing a song that is already in the queue asks for its saved lyrics again`() {
        val songs = listOf(song(1), song(2), song(3))
        withQueue(songs, currentIndex = 0) { _, _ ->
            val starts = manager.queueSessionBindings.playlistStarts
            val before = starts.value
            // 搜索页给的是平台原始数据的新对象，身份和队列里那首一样，但没有用户保存的歌词
            val fresh = song(3).copy(name = "Song 3 from search")

            manager.queueCommands.addToQueueNextImpl(fresh)

            assertSame(fresh, manager.currentPlaylist[1])
            assertEquals(before + 1, starts.value)

            manager.queueCommands.addToQueueEndImpl(song(9))

            assertEquals("a brand new identity is covered by the identity trigger", before + 1, starts.value)
        }
    }

    @Test
    fun `adding a repeated song from its later row in the queue page skips nothing`() {
        val songs = listOf(song(1), song(2), song(1).copy(name = "Later copy"), song(3))
        withQueue(songs, currentIndex = 0) { fake, commands ->
            val later = manager.currentQueueDisplaySnapshot().items[2]

            manager.placeQueueItem(later.queueIndex, later.song, QueueInsertPlacement.END)

            assertEquals(listOf(songs[0], songs[1], songs[3], songs[2]), manager.currentPlaylist)
            assertEquals("the playing copy stays in front of the others", 0, manager.currentIndex)
            assertSame(songs[0], manager.currentSongFlow.value)
            assertEquals(listOf("SET_QUEUE"), commands.map { it.type })

            manager.placeQueueItem(3, songs[2], QueueInsertPlacement.NEXT)

            assertEquals(listOf(songs[0], songs[2], songs[1], songs[3]), manager.currentPlaylist)
            assertEquals(0, manager.currentIndex)
            assertTrue(fake.commands.isEmpty())
        }
    }

    @Test
    fun `adding the playing row to the end of the queue skips nothing`() {
        val repeated = listOf(song(1), song(2), song(1).copy(name = "Later copy"), song(3), song(4))
        for ((songs, playing) in listOf(repeated to 2, repeated.drop(1) to 0)) withQueue(songs, currentIndex = playing) { fake, commands ->
            val row = manager.currentQueueDisplaySnapshot().items[playing]
            for (placement in QueueInsertPlacement.entries) manager.placeQueueItem(row.queueIndex, row.song, placement)

            assertEquals(songs, manager.currentPlaylist)
            assertEquals("the same songs are still to come", playing, manager.currentIndex)
            assertTrue(commands.isEmpty())

            val edits = installRoomQueue(songs, playing)
            for (placement in QueueInsertPlacement.entries) manager.placeQueueItem(row.queueIndex, row.song, placement)
            assertEquals("the room goes on as before", emptyList<LanQueueEdit>(), edits)
            assertTrue(fake.commands.isEmpty())
        }
    }

    @Test
    fun `a repeated song in a LAN room is moved by its row, a song that is there once by its name`() {
        val songs = listOf(song(1), song(2), song(1), song(3))
        withQueue(songs, currentIndex = 0) { _, _ ->
            val edits = installRoomQueue(songs, 0)

            manager.placeQueueItem(2, songs[2], QueueInsertPlacement.NEXT)
            manager.placeQueueItem(1, songs[2], QueueInsertPlacement.END)
            assertEquals("older hosts know these edits too", listOf("MOVE" to "after", "MOVE" to "end"),
                edits.map { it.type to it.placement })
            assertEquals(listOf("2" to "0", "2" to null), edits.map { it.targetId to it.anchorId })

            manager.placeQueueItem(1, songs[1], QueueInsertPlacement.NEXT)
            assertEquals("INSERT" to "next", edits.last().type to edits.last().placement)
            assertEquals("netease:2", edits.last().tracks.single().stableKey)
        }
    }

    @Test
    fun `adding 500 songs publishes the queue once and leaves playback alone`() {
        withQueue(listOf(song(1), song(2)), currentIndex = 0) { fake, commands ->
            val revision = manager.currentQueueDisplayRevisionFlow.value
            val added = List(500) { song(100L + it) }

            assertEquals(QueueBatchResult(500), manager.addToQueueNext(added))

            assertEquals(listOf(song(1)) + added + song(2), manager.currentPlaylist)
            assertEquals(0, manager.currentIndex)
            assertEquals(POSITION_MS, manager.playbackPositionFlow.value)
            assertTrue(fake.commands.isEmpty())
            assertEquals(revision + 1, manager.currentQueueDisplayRevisionFlow.value)
            assertEquals("SET_QUEUE", commands.single().type)
            assertEquals(502, commands.single().queue?.size)
        }
    }

    @Test
    fun `adding only the playing song counts it but changes nothing`() {
        withQueue(listOf(song(1), song(2)), currentIndex = 0) { _, commands ->
            val snapshot = manager.currentQueueSnapshot()

            assertEquals(QueueBatchResult(1), manager.addToQueueEnd(listOf(song(1))))
            assertEquals(QueueBatchResult(0), manager.addToQueueEnd(emptyList()))

            assertSame(snapshot, manager.currentQueueSnapshot())
            assertTrue(commands.isEmpty())
        }
    }

    @Test
    fun `a playing song heartbeat brought in stays once the user queues it`() {
        val brought = song(2)
        withQueue(listOf(song(1), brought), currentIndex = 1) { _, _ ->
            val previousKeys = manager.heartbeat.heartbeatInsertedKeysSnapshot()
            val previousMode = manager.heartbeatModeFlow.value
            var saved: List<String>? = null
            val previousSchedule = manager.statePersistence.replaceScheduleForTest { _, _, _ ->
                saved = manager.heartbeat.heartbeatInsertedKeysSnapshot()
            }
            try {
                val keys = listOf(song(1), brought).map(HeartbeatSongIdentity::identityKey)
                manager.heartbeat.restoreHeartbeatModeFromState(previousMode, keys)
                saved = null

                assertEquals(QueueBatchResult(1), manager.addToQueueNext(listOf(brought)))

                assertEquals("only the chosen song", keys.take(1), manager.heartbeat.heartbeatInsertedKeysSnapshot())
                assertEquals("still true after the app is killed", keys.take(1), saved)
            } finally {
                manager.statePersistence.replaceScheduleForTest(previousSchedule)
                manager.heartbeat.restoreHeartbeatModeFromState(previousMode, previousKeys)
            }
        }
    }

    @Test
    fun `restricted cloud members cannot add many songs`() {
        withQueue(listOf(song(1)), currentIndex = 0, listenTogether = cloudMember(allowControl = false)) { _, commands ->
            assertEquals("the room has its own notice for this", QueueBatchResult(0), manager.addToQueueEnd(listOf(song(2), song(3))))
            assertEquals(listOf(song(1)), manager.currentPlaylist)
            assertTrue(commands.isEmpty())
        }
    }

    @Test
    fun `a cloud room takes what the others can play and counts the rest`() {
        withQueue(listOf(song(1)), currentIndex = 0, listenTogether = cloudMember(allowControl = true)) { _, commands ->
            val local = song(4).copy(channelId = "local", mediaUri = "content://media/external/audio/media/4")
            val ref = ServerSongRef("00000000-0000-0000-0000-000000000001", "only-here")
            val server = song(5).copy(id = ref.numericId, channelId = "subsonic", audioId = ref.audioId, mediaUri = ref.mediaUri)

            assertEquals(QueueBatchResult(2, refusedByRoom = 2), manager.addToQueueEnd(listOf(song(2), local, song(3), server)))
            assertEquals(listOf(song(1), song(2), song(3)), manager.currentPlaylist)
            assertEquals(1, commands.size)

            assertEquals("nothing is left to add", QueueBatchResult(0, refusedByRoom = 1), manager.addToQueueEnd(listOf(local)))
            assertEquals(1, commands.size)
        }
    }

    @Test
    fun `a cloud room that is nearly full keeps its own songs and takes as many as fit`() {
        val queue = List(1_999) { song(it + 1L) }
        withQueue(queue, currentIndex = 0, listenTogether = cloudMember(allowControl = true)) { _, _ ->
            val added = listOf(song(5_001), song(1_999), song(5_002), song(5_003))

            assertEquals(QueueBatchResult(2, refusedByRoom = 2), manager.addToQueueNext(added))

            assertEquals(2_000, manager.currentPlaylist.size)
            assertEquals(listOf(song(1), song(5_001), song(1_999), song(2)), manager.currentPlaylist.take(4))
        }
    }

    @Test
    fun `a LAN room gets the whole selection in one edit`() {
        val songs = listOf(song(1), song(2))
        withQueue(songs, currentIndex = 0) { fake, commands ->
            val edits = installRoomQueue(songs, 0, acceptsBatch = true)
            val snapshot = manager.currentQueueSnapshot()

            assertEquals(QueueBatchResult(4), manager.addToQueueNext(listOf(song(3), song(1), song(4), song(5))))

            val edit = edits.single()
            assertEquals("INSERT" to "next", edit.type to edit.placement)
            assertEquals("the playing song stays where it is", listOf("netease:3", "netease:4", "netease:5"),
                edit.tracks.map { it.stableKey })
            assertSame("the room confirms the queue first", snapshot, manager.currentQueueSnapshot())
            assertTrue(fake.commands.isEmpty())
            assertTrue(commands.isEmpty())

            assertEquals("only the playing song", QueueBatchResult(1), manager.addToQueueEnd(listOf(song(1))))
            assertEquals(1, edits.size)
        }
    }

    @Test
    fun `an older host gets one insert per song in an order that keeps the selection`() {
        val songs = listOf(song(1), song(2))
        withQueue(songs, currentIndex = 0) { _, _ ->
            val edits = installRoomQueue(songs, 0)

            manager.addToQueueNext(listOf(song(3), song(1), song(4), song(5)))
            assertEquals("each one lands right after the playing song", listOf("netease:5", "netease:4", "netease:3"),
                edits.map { it.tracks.single().stableKey })
            assertTrue(edits.all { it.type == "INSERT" && it.placement == "next" && it.baseRevision == 1L })

            manager.addToQueueEnd(listOf(song(6), song(2)))
            val appended = edits.drop(3)
            assertEquals(listOf("netease:6", "netease:2"), appended.map { it.tracks.single().stableKey })
            assertTrue(appended.all { it.placement == "end" })
        }
    }

    @Test
    fun `a whole playlist does not keep the controls of an older host busy for half a minute`() {
        val songs = listOf(song(1), song(2))
        withQueue(songs, currentIndex = 0) { _, _ ->
            val edits = installRoomQueue(songs, 0)
            val playlist = listOf(song(1)) + List(1_000) { song(100L + it) }

            assertEquals("the playing song needs no message", QueueBatchResult(101, refusedByRoom = 900), manager.addToQueueNext(playlist))

            assertEquals("the first ones of the playlist, still in their order", List(100) { "netease:${100 + it}" },
                edits.map { it.tracks.single().stableKey }.asReversed())
            assertEquals("a second try takes the next ones", QueueBatchResult(100, refusedByRoom = 800),
                manager.addToQueueEnd(playlist.drop(101)))
        }
    }

    @Test
    fun `adding the same playlist again to an older host goes on where it stopped`() {
        val playlist = List(1_001) { song(1L + it) }
        withQueue(playlist.take(101), currentIndex = 0) { _, _ ->
            val edits = installRoomQueue(playlist.take(101), 0)

            assertEquals("the songs of the first try count as added", QueueBatchResult(201, refusedByRoom = 800),
                manager.addToQueueEnd(playlist))

            assertEquals(playlist.subList(101, 201).map { "netease:${it.id}" }, edits.map { it.tracks.single().stableKey })
        }
    }

    @Test
    fun `a mod that adds a whole playlist leaves the controls of an older host free and learns how many went in`() {
        val songs = listOf(song(1), song(2))
        for (next in listOf(true, false)) withQueue(songs, currentIndex = 0) { _, _ ->
            val edits = installRoomQueue(songs, 0)

            assertEquals(100, PlayerScriptPort.enqueue(List(1_000) { song(100L + it) }, next))

            assertEquals(100, edits.size)
        }
    }

    @Test
    fun `songs a mod adds next play in the order it gave them`() {
        withQueue(listOf(song(1), song(2)), currentIndex = 0) { _, _ ->
            assertEquals(3, PlayerScriptPort.enqueue(listOf(song(3), song(4), song(5)), next = true))

            assertEquals(listOf(1L, 3L, 4L, 5L, 2L), manager.currentQueueFlow.value.map { it.id })
        }
    }

    @Test
    fun `a mod that asks for the playing song next gets the copy that is not playing`() {
        val songs = listOf(song(1), song(2), song(1).copy(name = "Later copy"), song(3))
        for ((next, order) in listOf(true to listOf(2L, 1L, 1L, 3L), false to listOf(2L, 1L, 3L, 1L))) withQueue(songs, currentIndex = 2) { _, _ ->
            assertEquals(1, PlayerScriptPort.enqueue(listOf(song(1)), next))

            assertEquals(order, manager.currentPlaylist.map { it.id })
            assertSame("the playing copy goes on", songs[2], manager.currentPlaylist[manager.currentIndex])
        }
    }

    @Test
    fun `an older host with an empty queue starts with the first chosen song`() {
        withQueue(listOf(song(1)), currentIndex = 0) { _, _ ->
            val edits = installRoomQueue(emptyList(), 0)

            assertEquals(QueueBatchResult(2), manager.addToQueueNext(listOf(song(3), song(4))))

            assertEquals(listOf("netease:3" to "end", "netease:4" to "end"),
                edits.map { it.tracks.single().stableKey to it.placement })
        }
    }

    @Test
    fun `a LAN room that is nearly full takes as many new songs as fit`() {
        val songs = List(1_999) { song(it + 1L) }
        withQueue(songs, currentIndex = 0) { _, _ ->
            val edits = installRoomQueue(songs, 0, acceptsBatch = true)

            assertEquals(QueueBatchResult(2, refusedByRoom = 1), manager.addToQueueEnd(listOf(song(5_001), song(7), song(5_002))))

            assertEquals(listOf("netease:5001", "netease:7"), edits.single().tracks.map { it.stableKey })
        }
    }

    @Test
    fun `songs with long names stop at the size a LAN room can carry and the rest is counted`() {
        val songs = listOf(song(1), song(2))
        withQueue(songs, currentIndex = 0) { _, _ ->
            val edits = installRoomQueue(songs, 0, acceptsBatch = true)
            val long = List(1_500) { song(100L + it).copy(name = "N".repeat(512), artist = "R".repeat(512), album = "A".repeat(512)) }

            val result = manager.addToQueueEnd(long)

            assertTrue("$result", result.queued in 1 until long.size)
            assertEquals(long.size - result.queued, result.refusedByRoom)
            assertEquals("what is told is what is sent", long.take(result.queued).map { "netease:${it.id}" },
                edits.single().tracks.map { it.stableKey })
        }
    }

    @Test
    fun `songs that are in the LAN queue twice take two places`() {
        val songs = List(1_998) { song(it + 1L) } + song(1_998)
        withQueue(songs, currentIndex = 0) { _, _ ->
            val edits = installRoomQueue(songs, 0, acceptsBatch = true)

            assertEquals(QueueBatchResult(1, refusedByRoom = 1), manager.addToQueueEnd(listOf(song(5_001), song(5_002))))

            assertEquals(listOf("netease:5001"), edits.single().tracks.map { it.stableKey })
        }
    }

    @Test
    fun `a LAN member leaves out songs only this phone has without touching playback`() {
        val songs = listOf(song(1), song(2))
        withQueue(songs, currentIndex = 0) { _, _ ->
            // 房间的播放命令一收到就报错，所以这里也查清楚没有借它来提示
            val edits = installRoomQueue(songs, 0, acceptsBatch = true)
            LanPlaybackBinding.isHost = { false }
            val subsonic = ServerSongRef("00000000-0000-0000-0000-000000000001", "only-here")
            val private = List(3) { song(20L + it).copy(id = subsonic.numericId, channelId = "subsonic",
                audioId = subsonic.audioId, mediaUri = subsonic.mediaUri) }

            assertEquals(QueueBatchResult(1, refusedByRoom = 3), manager.addToQueueEnd(private + song(3)))
            assertEquals(listOf("netease:3"), edits.single().tracks.map { it.stableKey })

            assertEquals(QueueBatchResult(0, refusedByRoom = 3), manager.addToQueueEnd(private))
            assertEquals(1, edits.size)
        }
    }

    @Test
    fun `removing all 500 rows publishes one queue command and stops the player once`() {
        val songs = List(500) { song(it.toLong()) }
        withQueue(songs, currentIndex = 250) { fake, commands ->
            val revision = manager.currentQueueDisplayRevisionFlow.value

            manager.queueCommands.removeQueueItemsImpl(songs.indices.toSet())

            assertTrue(manager.currentPlaylist.isEmpty())
            assertEquals(-1, manager.currentIndex)
            assertNull(manager.currentSongFlow.value)
            assertEquals(0L, manager.playbackPositionFlow.value)
            assertNull(manager.currentMediaUrlFlow.value)
            assertFalse(manager.resumePlaybackRequested)
            assertEquals(1, fake.commands.count { it == "stop" })
            assertEquals(0, fake.commands.count { it == "play" || it == "prepare" })
            assertEquals(revision + 1, manager.currentQueueDisplayRevisionFlow.value)
            val command = commands.single()
            assertEquals("SET_QUEUE", command.type)
            assertEquals(emptyList<SongItem>(), command.queue)
            assertEquals(-1, command.currentIndex)
            assertEquals(0L, command.positionMs)
            assertEquals(false, command.shouldPlay)
        }
    }

    @Test
    fun `partial removal preserves the selected occurrence and playback position`() {
        val repeated = song(1)
        val second = song(2)
        val last = song(3)
        withQueue(listOf(repeated, second, repeated, last), currentIndex = 2) { fake, commands ->
            val revision = manager.currentQueueDisplayRevisionFlow.value

            manager.queueCommands.removeQueueItemsImpl(setOf(0, 3))

            assertEquals(listOf(second, repeated), manager.currentPlaylist)
            assertEquals(1, manager.currentIndex)
            assertSame(repeated, manager.currentSongFlow.value)
            assertEquals(POSITION_MS, manager.playbackPositionFlow.value)
            assertEquals(MEDIA_URL, manager.currentMediaUrlFlow.value)
            assertTrue(manager.resumePlaybackRequested)
            assertTrue(fake.commands.isEmpty())
            assertEquals(revision + 1, manager.currentQueueDisplayRevisionFlow.value)
            val command = commands.single()
            assertEquals("SET_QUEUE", command.type)
            assertEquals(listOf(second, repeated), command.queue)
            assertEquals(1, command.currentIndex)
            assertEquals(POSITION_MS, command.positionMs)
            assertNull(command.shouldPlay)
        }
    }

    @Test
    fun `removing the paused current row selects the next retained song without starting playback`() {
        val songs = List(4) { song(it.toLong()) }
        withQueue(songs, currentIndex = 1) { fake, commands ->
            pause(fake)

            manager.queueCommands.removeQueueItemsImpl(setOf(1, 2))

            assertEquals(listOf(songs[0], songs[3]), manager.currentPlaylist)
            assertEquals(1, manager.currentIndex)
            assertSame(songs[3], manager.currentSongFlow.value)
            assertEquals(0L, manager.playbackPositionFlow.value)
            assertNull(manager.currentMediaUrlFlow.value)
            assertFalse(manager.resumePlaybackRequested)
            assertEquals(1, fake.commands.count { it == "stop" })
            assertFalse(fake.commands.any { it == "play" || it == "prepare" })
            assertEquals(false, commands.single().shouldPlay)
        }
    }

    private fun pause(fake: FakeExoPlayer) {
        manager.playbackResume.updateResumeRequested(false)
        manager.playbackStatus.publishPlaying(PlaybackStatusWriter.ENGINE, false)
        manager.nowPlaying.publishPlayWhenReady(false)
        manager.nowPlaying.publishPlayerPlaybackState(Player.STATE_IDLE)
        fake.isPlaying = false
        fake.playWhenReady = false
    }

    @Test
    fun `mods the cover and a removal all go past a disliked song`() {
        val songs = List(4) { song(it + 1L) }
        withQueue(songs, currentIndex = 0) { fake, _ ->
            pause(fake)
            assertSame(songs[1], PlayerScriptPort.songAhead)
            DislikesFixture(dislikedSong(songs[1]), dislikedSong(songs[3])).installedDuring {
                assertSame(songs[2], PlayerScriptPort.songAhead)
                assertSame(songs[2], PlayerScriptPort.songBeside(songs[0], 1))
                assertTrue(PlayerScriptPort.canStep(forward = true))
                assertFalse(PlayerScriptPort.canStep(forward = false))

                manager.queueCommands.removeQueueItemImpl(0)

                assertSame(songs[2], manager.currentSongFlow.value)
                assertNull("only a disliked one is left", PlayerScriptPort.songAhead)
                assertFalse(PlayerScriptPort.canStep(forward = true))
                assertEquals("the queue itself keeps them", songs.drop(1), manager.currentPlaylist)
            }
        }
    }

    @Test
    fun `empty and invalid removals leave queue and player unchanged`() {
        val songs = listOf(song(1), song(2))
        withQueue(songs, currentIndex = 0) { fake, commands ->
            val snapshot = manager.currentQueueSnapshot()
            val revision = manager.currentQueueDisplayRevisionFlow.value

            manager.queueCommands.removeQueueItemsImpl(emptySet())
            manager.queueCommands.removeQueueItemsImpl(setOf(-1, songs.size, Int.MAX_VALUE))

            assertSame(snapshot, manager.currentQueueSnapshot())
            assertEquals(revision, manager.currentQueueDisplayRevisionFlow.value)
            assertEquals(POSITION_MS, manager.playbackPositionFlow.value)
            assertTrue(fake.commands.isEmpty())
            assertTrue(commands.isEmpty())
        }
    }

    @Test
    fun `a restricted listen together member cannot remove selected rows`() {
        val songs = listOf(song(1), song(2))
        val listenTogether = FakeListenTogetherAccess().apply {
            sessionState.value = ListenTogetherSessionState(
                roomId = "queue-removal-room",
                userUuid = "listener",
                role = "listener"
            )
            roomState.value = ListenTogetherRoomState(
                roomId = "queue-removal-room",
                version = 1L,
                controllerUserUuid = "controller",
                settings = ListenTogetherRoomSettings(allowMemberControl = false),
                roomStatus = ListenTogetherRoomStatuses.ACTIVE
            )
        }
        withQueue(songs, currentIndex = 0, listenTogether = listenTogether) { fake, commands ->
            val snapshot = manager.currentQueueSnapshot()
            val revision = manager.currentQueueDisplayRevisionFlow.value

            manager.queueCommands.removeQueueItemsImpl(songs.indices.toSet())

            assertSame(snapshot, manager.currentQueueSnapshot())
            assertEquals(revision, manager.currentQueueDisplayRevisionFlow.value)
            assertEquals(POSITION_MS, manager.playbackPositionFlow.value)
            assertTrue(fake.commands.isEmpty())
            assertTrue(commands.isEmpty())
        }
    }

    @Test
    fun `solo queue edits and shuffle retarget the next track prefetch`() {
        val songs = listOf(song(1), song(2), song(3))
        withQueue(songs, currentIndex = 0) { _, _ ->
            val prefetch = manager.genericUrlPrefetch
            try {
                manager.queueCommands.moveQueueItemImpl(2, 1)
                assertEquals("moved", manager.computeCacheKey(songs[2]), prefetch.inFlightKey)

                manager.queueCommands.removeQueueItemImpl(1)
                assertEquals("removed", manager.computeCacheKey(songs[1]), prefetch.inFlightKey)

                manager.queueCommands.addToQueueNextImpl(song(4))
                assertEquals("inserted", manager.computeCacheKey(song(4)), prefetch.inFlightKey)

                assertTrue(manager.queueCommands.reorderQueueImpl(listOf(songs[0], songs[1], song(4)), 0))
                assertEquals("reordered", manager.computeCacheKey(songs[1]), prefetch.inFlightKey)

                // 洗牌后下一首可能碰巧不变，先清空预取槽，才能看出是否重新对准
                prefetch.cancel("test_before_shuffle")
                manager.setShuffle(true)
                val shuffledNext = manager.currentPlaylist[manager.currentIndex + 1]
                assertEquals("shuffled", manager.computeCacheKey(shuffledNext), prefetch.inFlightKey)
            } finally {
                prefetch.release()
            }
        }
    }

    @Test
    fun `the songs on either side of a repeated song are those of the copy that plays`() {
        val songs = listOf(song(1), song(2), song(1), song(3))
        fun beside(song: SongItem) = listOf(-1, 1).map { PlayerScriptPort.songBeside(song, it)?.id }
        withQueue(songs, currentIndex = 2) { _, _ ->
            assertEquals("the later copy plays", listOf(2L, 3L), beside(song(1)))
            manager.queueStore.select(0)
            assertEquals("the first copy plays", listOf(null, 2L), beside(song(1)))
            manager.queueStore.select(3)
            assertEquals("neither copy plays", listOf(null, 2L), beside(song(1)))
            assertEquals("not in the queue", listOf(null, null), beside(song(9)))
        }
    }

    @Test
    fun `an answer is only good for the song and the queue it was asked about`() {
        val songs = listOf(song(1), song(2))
        withQueue(songs, currentIndex = 1) { _, _ ->
            assertTrue(PlayerScriptPort.isStillOn(songs[1], songs.toList()))
            assertFalse("another song of the same queue", PlayerScriptPort.isStillOn(songs[0], songs))

            val other = listOf(song(3), song(2))
            manager.queueStore.publish(other, 1)
            assertNull("the new queue is at its end as well", PlayerScriptPort.songAhead)
            assertFalse("the same song in another queue", PlayerScriptPort.isStillOn(songs[1], songs))
            assertTrue(PlayerScriptPort.isStillOn(songs[1], other))
        }
    }

    @Test
    fun `an arrangement from a mod keeps the playing song and is dropped when the queue has changed since`() {
        val songs = listOf(song(1), song(2), song(3))
        withQueue(songs, currentIndex = 1) { fake, commands ->
            val arranged = listOf(songs[2], songs[1], song(4))

            assertTrue(PlayerScriptPort.rearrangeQueue(songs, arranged))
            assertEquals(arranged, manager.currentPlaylist)
            assertSame(songs[1], manager.currentPlaylist[manager.currentIndex])
            assertEquals(listOf("SET_QUEUE"), commands.map { it.type })
            assertEquals(arranged, commands.single().queue)
            assertTrue(fake.commands.isEmpty())

            assertFalse("asked about the old queue", PlayerScriptPort.rearrangeQueue(songs, songs.reversed()))
            manager.engine.installForTest(initialized = false)
            assertFalse(PlayerScriptPort.rearrangeQueue(arranged, songs))
            assertEquals(arranged, manager.currentPlaylist)
            assertEquals(1, commands.size)
        }
    }

    @Test
    fun `an arrangement that comes after joining a room is dropped, even for a member in control`() {
        val songs = listOf(song(1), song(2), song(3))
        withQueue(songs, currentIndex = 1, listenTogether = cloudMember(allowControl = true)) { _, commands ->
            assertFalse(PlayerScriptPort.rearrangeQueue(songs, songs.reversed()))
            assertEquals(songs, manager.currentPlaylist)
            assertTrue(commands.isEmpty())
        }
        withQueue(songs, currentIndex = 1) { _, _ ->
            val edits = installRoomQueue(songs, 1)
            assertFalse(PlayerScriptPort.rearrangeQueue(songs, songs.reversed()))
            assertTrue(edits.isEmpty())
        }
    }

    @Test
    fun `a song a mod picked goes next only while the song it was asked about still plays alone`() {
        val songs = listOf(song(1), song(2), song(3))
        withQueue(songs, currentIndex = 0) { _, _ ->
            try {
                assertFalse("the song has changed since", PlayerScriptPort.insertNext(after = songs[1], songs[2]))
                assertEquals(songs, manager.currentPlaylist)
                assertTrue(PlayerScriptPort.insertNext(after = songs[0], songs[2]))
                assertEquals(listOf(songs[0], songs[2], songs[1]), manager.currentPlaylist)
            } finally {
                manager.genericUrlPrefetch.release()
            }
        }
        withQueue(songs, currentIndex = 0, listenTogether = cloudMember(allowControl = true)) { _, commands ->
            assertFalse(PlayerScriptPort.insertNext(after = songs[0], songs[2]))
            assertEquals(songs, manager.currentPlaylist)
            assertTrue(commands.isEmpty())
        }
    }

    @Test
    fun `a room that keeps a queue from starting is not told as a start`() {
        val songs = listOf(song(1), song(2))
        withQueue(songs, currentIndex = 0, listenTogether = cloudMember(allowControl = false)) { _, commands ->
            var started = false
            PlayerScriptPort.startQueue(songs, 1) { started = true }
            assertFalse(started)
            assertTrue(commands.isEmpty())
        }
    }

    @Test
    fun `labels from a mod are shown but saved as the original, and can be taken back`() {
        val songs = listOf(song(50_001), song(50_002))
        withQueue(songs, currentIndex = 1) { _, _ ->
            val shown = songs[1].copy(name = "Clean", artist = "Singer", coverUrl = "https://b.test/2.jpg")
            PlayerScriptPort.relabel(songs[1], shown)
            PlayerScriptPort.relabel(song(50_003), shown)

            assertEquals(shown, manager.currentSongFlow.value)
            assertEquals(listOf(songs[0], shown), manager.currentPlaylist)
            val saved = manager.statePersistence.captureStateSnapshot(shouldResumePlayback = false).toPersistedState()
            assertEquals(songs.map { it.name to it.coverUrl }, saved.playlist.map { it.name to it.coverUrl })

            PlayerScriptPort.restoreLabels(SongLabels::original)
            assertEquals(songs, manager.currentPlaylist)
            assertEquals(songs[1], manager.currentSongFlow.value)
            val restored = manager.currentPlaylist
            PlayerScriptPort.restoreLabels(SongLabels::original)
            assertSame("nothing to take back", restored, manager.currentPlaylist)
        }
    }

    @Test
    fun `a label that names a disliked artist changes what is prepared as the next song`() {
        val songs = listOf(song(50_001), song(50_002), song(50_003))
        val fixture = DislikesFixture(DislikeEntry("artist:singer", DislikeKind.ARTIST, permanent = true))
        withQueue(songs, currentIndex = 0) { _, _ ->
            fixture.installedDuring {
                val before = fixture.blockingChanges
                PlayerScriptPort.relabel(songs[1], songs[1].copy(name = "Clean"))
                assertEquals("the next song is the same one", before, fixture.blockingChanges)
                PlayerScriptPort.relabel(songs[1], songs[1].copy(artist = "Singer"))
                assertEquals(before + 1, fixture.blockingChanges)
                PlayerScriptPort.restoreLabels(SongLabels::original)
                assertEquals("and back again", before + 2, fixture.blockingChanges)
            }
        }
        withQueue(songs, currentIndex = 2) { _, _ ->
            PlayerScriptPort.setRepeatMode(Player.REPEAT_MODE_ALL)
            fixture.installedDuring {
                val before = fixture.blockingChanges
                PlayerScriptPort.relabel(songs[0], songs[0].copy(artist = "Singer"))
                assertEquals("the queue starts over with another song", before + 1, fixture.blockingChanges)
            }
        }
    }

    @Test
    fun `labels from a mod show on both copies of a song and the download goes on playing`() {
        val online = song(50_004)
        val file = online.copy(
            album = "Downloads", mediaUri = "/music/4.mp3", localFilePath = "/music/4.mp3", sourceStableKey = online.stableKey()
        )
        withQueue(listOf(online, file), currentIndex = 1) { _, _ ->
            // 下一首会提前改好，它可能就是正在放的这首的另一份
            for ((asked, name) in listOf(file to "Clean", online to "Cleaner")) {
                PlayerScriptPort.relabel(asked, asked.copy(name = name))
                assertEquals(listOf(online.copy(name = name), file.copy(name = name)), manager.currentPlaylist)
                assertEquals(file.copy(name = name), manager.currentSongFlow.value)
            }
        }
    }

    private fun withQueue(
        songs: List<SongItem>,
        currentIndex: Int,
        listenTogether: FakeListenTogetherAccess = FakeListenTogetherAccess(),
        check: (FakeExoPlayer, List<PlaybackCommand>) -> Unit
    ) = runTest {
        val previousMainScope = manager.mainScope
        val previousIoScope = manager.ioScope
        val previousStatsOwner = manager.playbackStatsOwner
        val previousInitialized = manager.initialized
        val previousSession = manager.queueStore.sessionSnapshot()
        val previousRepeatMode = manager.repeatModeSetting
        val previousRepeatFlow = manager.repeatModeFlow.value
        val previousRevision = manager.currentQueueDisplayRevisionFlow.value
        val previousSong = manager.currentSongFlow.value
        val previousPosition = manager.playbackPositionFlow.value
        val previousDuration = manager.playbackProgressOwner.duration.value
        val previousAttempt = manager.playbackAttempt.snapshotForTest()
        val previousResumeRequested = manager.resumePlaybackRequested
        val previousPlaying = manager.isPlayingFlow.value
        val previousPlayWhenReady = manager.playWhenReadyFlow.value
        val previousPlayerState = manager.playerPlaybackStateFlow.value
        val previousMediaUrl = manager.currentMedia.mediaUrl.value
        val previousAudioInfo = manager.currentMedia.audioInfo.value
        val previousUrlResolvedAt = manager.currentMedia.resolvedAtMs
        val previousRememberProgress = manager.playerPreferences.behavior.rememberLongFormPlaybackProgressEnabled
        val previousPendingSeek = manager.pendingSeekPositionOrNull()
        val previousPauseJob = manager.playbackVolume.pendingPauseJobForTest
        val previousProgressJob = manager.playbackProgressTicker.jobForTest()
        val previousVolumeFadeJob = manager.playbackVolume.volumeFadeJobForTest
        val previousStartupWatchdog = manager.playbackStartupWatchdog.snapshotForTest()
        val previousLyriconEnabled = manager.playerPreferences.lyricOutput.lyriconEnabled
        val previousRestoredPosition = manager.playbackResume.restoredResumePositionMs
        val previousRestoredResume = manager.playbackResume.restoredShouldResume
        val isolatedScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val commands = mutableListOf<PlaybackCommand>()
        val fake = FakeExoPlayer().apply {
            isPlaying = true
            playWhenReady = true
            playbackState = Player.STATE_READY
            positionMs = POSITION_MS
        }
        PlayerTestEnvironment.install(listenTogether)
        fake.installInto(manager, ApplicationProvider.getApplicationContext<Application>()) {
            try {
                // 暂停后台任务，测试只观察命令，不访问播放状态数据库或启动音源解析
                manager.runtimeSession.installForTest(mainScope = isolatedScope)
                manager.runtimeSession.installForTest(ioScope = isolatedScope)
                manager.runtimeSession.installForTest(playbackStatsOwner = mock(PlaybackStatsOwner::class.java))
                manager.engine.installForTest(initialized = true)
                manager.playerPreferences.updateBehavior { current -> current.copy(rememberLongFormPlaybackProgressEnabled = false) }
                manager.playerPreferences.updateLyricOutput { current -> current.copy(lyriconEnabled = false) }
                manager.playbackAttempt.overrideForTest { copy(playJob = null) }
                manager.playbackVolume.pendingPauseJobForTest = null
                manager.playbackProgressTicker.restoreForTest(null)
                manager.playbackVolume.volumeFadeJobForTest = null
                manager.playbackStartupWatchdog.overrideForTest { copy(job = null) }
                manager.nowPlaying.updateRepeatModeSetting(Player.REPEAT_MODE_OFF)
                manager.nowPlaying.publishRepeatMode(Player.REPEAT_MODE_OFF)
                manager.queueStore.setShuffleMode(false, clearRestore = true)
                manager.publishCurrentQueue(songs, currentIndex)
                manager.nowPlaying.publishCurrentSong(songs[currentIndex])
                manager.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, POSITION_MS)
                manager.currentMedia.publishMediaUrl(MEDIA_URL)
                manager.playbackStatus.publishPlaying(PlaybackStatusWriter.ENGINE, true)
                manager.nowPlaying.publishPlayWhenReady(true)
                manager.nowPlaying.publishPlayerPlaybackState(Player.STATE_READY)
                manager.playbackResume.updateResumeRequested(true)
                manager.playbackAttempt.finishPendingMediaLoad()
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                    manager.playbackCommandFlow.collect { commands += it }
                }

                check(fake, commands)
            } finally {
                LanPlaybackBinding.clear()
                isolatedScope.cancel()
                manager.runtimeSession.installForTest(
                    mainScope = previousMainScope,
                    ioScope = previousIoScope,
                    playbackStatsOwner = previousStatsOwner
                )
                manager.engine.installForTest(initialized = previousInitialized)
                manager.queueStore.restoreSession(
                    previousSession.queue,
                    previousSession.shuffleEnabled,
                    previousSession.shuffleRestore
                )
                manager.nowPlaying.updateRepeatModeSetting(previousRepeatMode)
                manager.nowPlaying.publishRepeatMode(previousRepeatFlow)
                manager.nowPlaying.restoreQueueDisplayRevisionForTest(previousRevision)
                manager.nowPlaying.publishCurrentSong(previousSong)
                manager.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, previousPosition)
                manager.playbackProgressOwner.setDuration(previousDuration)
                manager.playbackResume.updateResumeRequested(previousResumeRequested)
                manager.playbackStatus.publishPlaying(PlaybackStatusWriter.ENGINE, previousPlaying)
                manager.nowPlaying.publishPlayWhenReady(previousPlayWhenReady)
                manager.nowPlaying.publishPlayerPlaybackState(previousPlayerState)
                manager.currentMedia.publishMediaUrl(previousMediaUrl)
                manager.currentMedia.publishAudioInfo(previousAudioInfo)
                manager.currentMedia.markResolvedAt(previousUrlResolvedAt)
                manager.playerPreferences.updateBehavior { current -> current.copy(rememberLongFormPlaybackProgressEnabled = previousRememberProgress) }
                manager.playbackAttempt.overrideForTest {
                    copy(
                        requestToken = previousAttempt.requestToken,
                        consecutivePlayFailures = previousAttempt.consecutivePlayFailures,
                        pendingMediaLoadActive = previousAttempt.pendingMediaLoadActive,
                        playJob = previousAttempt.playJob
                    )
                }
                manager.playbackVolume.pendingPauseJobForTest = previousPauseJob
                manager.playbackProgressTicker.restoreForTest(previousProgressJob)
                manager.playbackVolume.volumeFadeJobForTest = previousVolumeFadeJob
                manager.playbackStartupWatchdog.overrideForTest {
                    copy(
                        job = previousStartupWatchdog.job,
                        token = previousStartupWatchdog.token
                    )
                }
                manager.playerPreferences.updateLyricOutput { current -> current.copy(lyriconEnabled = previousLyriconEnabled) }
                manager.clearPendingSeekPosition()
                previousPendingSeek?.let(manager::rememberPendingSeekPosition)
                manager.playbackResume.setRestored(previousRestoredPosition, previousRestoredResume)
                PlayerTestEnvironment.reset()
            }
        }
    }

    private fun installRoomQueue(songs: List<SongItem>, currentIndex: Int, acceptsBatch: Boolean = false): List<LanQueueEdit> {
        val edits = mutableListOf<LanQueueEdit>()
        LanPlaybackBinding.command = { _, _, _ -> error("queue commands must use the room queue channel") }
        LanPlayerQueueBinding.remember(songs)
        val entries = songs.mapIndexed { index, song ->
            LanQueueEntry("$index", requireNotNull(LanPlaybackBinding.track(song)))
        }
        LanPlayerQueueBinding.accept(
            LanQueueState(1, entries, "$currentIndex".takeIf { songs.isNotEmpty() }, acceptsBatch = acceptsBatch), true
        ) { error("host source missing") }
        LanPlayerQueueBinding.onCommand = { edits += it }
        return edits
    }

    private fun cloudMember(allowControl: Boolean) = FakeListenTogetherAccess().apply {
        sessionState.value = ListenTogetherSessionState(roomId = "queue-controls", userUuid = "listener", role = "listener")
        roomState.value = ListenTogetherRoomState(
            roomId = "queue-controls",
            version = 1L,
            controllerUserUuid = "controller",
            settings = ListenTogetherRoomSettings(allowMemberControl = allowControl),
            roomStatus = ListenTogetherRoomStatuses.ACTIVE
        )
    }

    private fun song(id: Long) = SongItem(
        id = id,
        name = "Song $id",
        artist = "Artist",
        album = "Album",
        albumId = id,
        durationMs = 180_000L,
        coverUrl = null
    )

    private companion object {
        const val POSITION_MS = 42_000L
        const val MEDIA_URL = "https://example.com/queue-song.flac"
    }
}
