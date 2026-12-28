package moe.ouom.neriplayer.core.player.persistence

import moe.ouom.neriplayer.core.player.heartbeat.PlaybackHeartbeat
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.prefetch.GenericUrlPrefetchOwner
import moe.ouom.neriplayer.core.player.queue.policy.PlayerQueueEditOwner
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.core.player.session.AppQueueSongIdentity
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.state.PlaybackResumeOwner
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.queue.QueueBatchResult
import moe.ouom.neriplayer.data.model.playback.queue.QueueInsertPlacement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock

/** 队列是空的时候，放进很多首歌就是从第一首放起。要先问用户音量时，用户确认了才算放进去 */
class PlaybackQueueStartTest {
    private val chosen = listOf(song(1L), song(2L))
    private val offered = mutableListOf<List<SongItem>>()
    private val later = mutableListOf<QueueBatchResult>()
    private var asksAboutVolume = false
    private var inRoom = false
    private var confirmed: () -> Unit = {}

    @Test
    fun `songs that wait for the volume question count only after the user agreed`() {
        asksAboutVolume = true

        for (placement in QueueInsertPlacement.entries) {
            later.clear()
            assertEquals(QueueBatchResult(0), add(chosen + chosen, placement))
            assertTrue("not before the answer", later.isEmpty())
            confirmed()
            assertEquals(listOf(QueueBatchResult(4)), later)
        }

        assertEquals("a song chosen twice plays once", listOf(chosen, chosen), offered)
    }

    @Test
    fun `songs the room refused are told once, not again after the question`() {
        asksAboutVolume = true
        inRoom = true

        assertEquals(QueueBatchResult(0, refusedByRoom = 1), add(chosen + song(3L).copy(localFilePath = "/music/3.flac"), QueueInsertPlacement.END))
        confirmed()

        assertEquals(listOf(QueueBatchResult(2)), later)
    }

    @Test
    fun `songs that start at once are told by the result alone`() {
        assertEquals(QueueBatchResult(2), add(chosen, QueueInsertPlacement.END))

        assertTrue("nobody hears it twice", later.isEmpty())
        assertEquals(listOf(chosen), offered)
    }

    private fun add(songs: List<SongItem>, placement: QueueInsertPlacement) =
        commands.addAllToQueueImpl(songs, placement) { later += it }

    private fun start(songs: List<SongItem>, onStarted: () -> Unit): Boolean {
        offered += songs
        if (asksAboutVolume) confirmed = onStarted else onStarted()
        return !asksAboutVolume
    }

    private val commands = PlaybackQueueCommands(
        engine = mock(PlayerEngineHandles::class.java).also { `when`(it.initialized).thenReturn(true) },
        nowPlaying = NowPlayingStateOwner(),
        queueStore = PlayerQueueStateStore(AppQueueSongIdentity),
        queueEdits = PlayerQueueEditOwner(AppQueueSongIdentity),
        playbackStatus = PlaybackStatusOwner(),
        playbackResume = mock(PlaybackResumeOwner::class.java),
        playbackAttempt = mock(PlaybackAttemptOwner::class.java),
        heartbeat = mock(PlaybackHeartbeat::class.java),
        persistence = mock(PlayerStatePersistence::class.java),
        genericUrlPrefetch = mock(GenericUrlPrefetchOwner::class.java),
        port = mock(PlaybackQueueCommandsPort::class.java) { call ->
            when (call.method.name) {
                "startQueue" -> start(call.getArgument(0), call.getArgument(1))
                "isListenTogetherActive" -> inRoom
                "isLocalSong" -> call.getArgument<SongItem>(0).localFilePath != null
                else -> RETURNS_DEFAULTS.answer(call)
            }
        }
    )

    private fun song(id: Long) = SongItem(id, "Song $id", "Artist", "", 0L, 0L, null, channelId = "netease")
}
