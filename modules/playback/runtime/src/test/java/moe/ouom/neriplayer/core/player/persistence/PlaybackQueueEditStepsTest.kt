package moe.ouom.neriplayer.core.player.persistence

import androidx.media3.exoplayer.ExoPlayer
import com.google.gson.Gson
import moe.ouom.neriplayer.core.player.heartbeat.PlaybackHeartbeat
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.prefetch.GenericUrlPrefetchOwner
import moe.ouom.neriplayer.core.player.queue.policy.PlayerQueueEditOwner
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.runtime.persistence.PlaybackStatePersistenceCoordinator
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.core.player.session.AppQueueSongIdentity
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.state.PlaybackResumeOwner
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.queue.QueueInsertPlacement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.mockito.invocation.InvocationOnMock

/**
 * 队列改完以后的几步，少一步用户就会遇到：一起听的人还是旧队列，切到下一首要等，或者应用被清掉后改动不见了
 */
class PlaybackQueueEditStepsTest {
    private val songs = listOf(song(1L), song(2L), song(3L))
    private val steps = mutableListOf<String>()
    private var transportActive = false

    @Test
    fun `every queue edit is told to the room, looks up the next song and is saved right away`() {
        assertSteps("move", "told 1,3,2 at 0") { commands.moveQueueItemImpl(2, 1) }
        assertSteps("remove", "playing 1", "told 1,2 at 0") { commands.removeQueueItemImpl(2) }
        assertSteps("reorder", "told 3,2,1 at 2") { assertTrue(commands.reorderQueueImpl(songs.reversed(), 2)) }
        assertSteps("rearrange", "told 3,1 at 1") { assertTrue(commands.rearrangeQueueImpl(songs, listOf(songs[2], songs[0]))) }
        assertSteps("add one", "placed", "told 1,4,2,3 at 0") { commands.addToQueueNextImpl(song(4L)) }
        assertSteps("add many", "placed", "told 1,2,3,4,5 at 0") {
            assertEquals(2, commands.addAllToQueueImpl(listOf(song(4L), song(5L)), QueueInsertPlacement.END) {}.queued)
        }
    }

    @Test
    fun `a queue edit that changes nothing is neither told nor saved`() {
        queue.publish(songs, 0)

        commands.moveQueueItemImpl(1, 1)
        commands.removeQueueItemImpl(9)
        assertFalse(commands.reorderQueueImpl(listOf(song(7L), song(8L), song(9L)), 0))
        assertFalse(commands.rearrangeQueueImpl(songs.reversed(), songs))

        assertEquals(emptyList<String>(), steps)
        assertEquals(songs, queue.snapshot().playlist)
    }

    @Test
    fun `a queue that comes from the room is saved but not sent back to it`() {
        commands.applyRemoteQueueUpdateImpl(songs.reversed(), 1)
        assertEquals(listOf("shown 3,2,1 at 1", "next song", "saved after 0 ms"), steps)

        steps.clear()
        commands.applyRemoteQueueUpdateImpl(emptyList(), 0)
        assertEquals(listOf("shown  at -1", "stopped", "saved after 0 ms"), steps)
    }

    /** 接着播下一首和停下来时都会自己存、自己换掉预取，改队列这边不再做一遍 */
    @Test
    fun `removing the playing song leaves saving to the start or the stop that follows`() {
        queue.publish(songs, 0)
        transportActive = true
        commands.removeQueueItemImpl(0)
        assertEquals(listOf("start 0", "told 2,3 at 0, play=true"), steps)

        steps.clear()
        transportActive = false
        commands.removeQueueItemImpl(0)
        assertEquals(listOf("stopped", "told 3 at 0, play=false"), steps)
    }

    private fun assertSteps(edit: String, vararg first: String, block: () -> Unit) {
        queue.publish(songs, 0)
        steps.clear()
        block()
        assertEquals(edit, first.toList() + "next song" + "saved after 0 ms", steps)
    }

    private fun note(call: InvocationOnMock) {
        steps += when (call.method.name) {
            "emitPlaybackCommand" -> told(call)
            "setCurrentSongForPlayback" -> "playing ${call.getArgument<SongItem>(0).id}"
            "noteSongPlacedInQueue" -> "placed"
            "playAtIndex" -> "start ${call.getArgument<Int>(0)}"
            "stopPlaybackPreservingQueue" -> "stopped"
            "publishCurrentQueue" -> "shown ${ids(call.getArgument(0))} at ${call.getArgument<Int>(1)}"
            else -> return
        }
    }

    private fun told(call: InvocationOnMock): String {
        assertEquals("SET_QUEUE", call.getArgument<String>(0))
        assertEquals(PlaybackCommandSource.LOCAL, call.getArgument<PlaybackCommandSource>(1))
        val told = "told ${ids(call.getArgument(2))} at ${call.getArgument<Int>(3)}"
        return call.getArgument<Boolean?>(5)?.let { "$told, play=$it" } ?: told
    }

    private fun ids(songs: List<SongItem>) = songs.joinToString(",") { "${it.id}" }

    private inline fun <reified T : Any> replaced(): T = mock(T::class.java)

    private val exoPlayer = replaced<ExoPlayer>()
    private val engine = replaced<PlayerEngineHandles>().also {
        `when`(it.initialized).thenReturn(true)
        `when`(it.player).thenReturn(exoPlayer)
    }
    private val nowPlaying = NowPlayingStateOwner().apply { publishCurrentSong(songs[0]) }
    private val queue = PlayerQueueStateStore(AppQueueSongIdentity)
    private val status = PlaybackStatusOwner()
    private val resume = replaced<PlaybackResumeOwner>()
    private val attempt = replaced<PlaybackAttemptOwner>()
    private val heartbeat = replaced<PlaybackHeartbeat>()

    /** 落盘命令的默认参数会直接读播放进度和队列，这几样必须是真的；真正的写盘换成记一笔 */
    private val persistence = PlayerStatePersistence(
        engine = engine, runtimeSession = replaced(), nowPlaying = nowPlaying, queueStore = queue,
        queueSessionBindings = replaced(), playbackStatus = status, playbackResume = resume, playbackAttempt = attempt,
        currentMedia = replaced(), playerPreferences = replaced(), listenTogetherGate = replaced(),
        statePersistClock = replaced(), statePersistenceWriter = replaced(),
        statePersistenceCoordinator = PlaybackStatePersistenceCoordinator(), heartbeat = heartbeat,
        listenTogetherStreams = replaced(), downloads = { replaced() }, gson = Gson(), port = replaced()
    ).apply { replaceScheduleForTest { _, _, debounceMs -> steps += "saved after $debounceMs ms" } }

    private val commands = PlaybackQueueCommands(
        engine = engine,
        nowPlaying = nowPlaying,
        queueStore = queue,
        queueEdits = PlayerQueueEditOwner(AppQueueSongIdentity),
        playbackStatus = status,
        playbackResume = resume,
        playbackAttempt = attempt,
        heartbeat = heartbeat,
        persistence = persistence,
        genericUrlPrefetch = mock(GenericUrlPrefetchOwner::class.java) { call ->
            if (call.method.name == "retargetNextTrack") steps += "next song"
            RETURNS_DEFAULTS.answer(call)
        },
        port = mock(PlaybackQueueCommandsPort::class.java) { call ->
            note(call)
            when (call.method.name) {
                "updateCurrentQueue" -> queue.update(call.getArgument(1))
                "isTransportActiveWithoutInitialization" -> transportActive
                else -> RETURNS_DEFAULTS.answer(call)
            }
        }
    )

    private fun song(id: Long) = SongItem(id, "Song $id", "Artist", "", 0L, 0L, null, channelId = "netease")
}
