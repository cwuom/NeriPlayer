package moe.ouom.neriplayer.core.player.persistence

import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.testing.PlayerTestEnvironment
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.core.player.lan.queue.LanPlayerQueueBinding
import moe.ouom.neriplayer.data.model.lan.LanQueueEntry
import moe.ouom.neriplayer.data.model.lan.LanQueueState
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify

class PlayerManagerStatePersistenceGuardTest {
    private val previousQueue = PlayerManager.currentQueueSnapshot()
    private val previousPersistAtMs = PlayerManager.statePersistClock.lastPersistAtMs

    @Before
    fun setUp() {
        PlayerTestEnvironment.install()
    }

    @After
    fun tearDown() {
        LanPlaybackBinding.clear()
        PlayerManager.publishCurrentQueue(previousQueue.playlist, previousQueue.currentIndex)
        PlayerManager.statePersistClock.markPersisted(previousPersistAtMs)
        PlayerTestEnvironment.reset()
    }

    @Test
    fun `lan source detection scans each owned playlist once and rejects a replacement room queue`() {
        val probe = mock(SongItem::class.java)
        val songs = List(9_999) { song(it + 1L) } + probe
        PlayerManager.publishCurrentQueue(songs, 0)
        repeat(10) { PlayerManager.statePersistence.prepareStatePersist(it.toLong(), false) }
        verify(probe, times(1)).sourceStableKey

        val room = song(10_000L).copy(sourceStableKey = "lan-session:guest")
        PlayerManager.publishCurrentQueue(songs + room, 0)
        assertNull(PlayerManager.statePersistence.prepareStatePersist(100L, false))
        assertNull(PlayerManager.statePersistence.prepareStatePersist(200L, false))
        verify(probe, times(2)).sourceStableKey
    }

    @Test
    fun `an unconfirmed room move cannot become the persisted queue`() {
        val songs = listOf(song(1), song(2))
        val entries = songs.map { item -> LanQueueEntry(item.id.toString(), ListenTogetherTrack(
            "netease:${item.id}", "netease", item.id.toString(), name = item.name, artist = item.artist)) }
        LanPlaybackBinding.command = { _, _, _ -> }
        LanPlayerQueueBinding.onCommand = {}
        LanPlayerQueueBinding.accept(LanQueueState(1, entries, "1"), false) { track ->
            songs.first { it.id.toString() == track.audioId }
        }
        PlayerManager.publishCurrentQueue(songs, 0)

        assertTrue(LanPlayerQueueBinding.moveEntry("2", null, "prepend"))
        assertTrue(LanPlaybackBinding.pendingQueueEdits)
        assertNull(PlayerManager.statePersistence.prepareStatePersist(positionMs = 0, shouldResumePlayback = false))

        LanPlayerQueueBinding.clearPendingMoves()
        assertFalse(LanPlaybackBinding.pendingQueueEdits)
    }

    @Test
    fun `state is not persisted before the player is initialized`() = runTest {
        assertFalse(PlayerManager.initialized)

        PlayerManager.publishCurrentQueue(emptyList(), -1)
        assertFalse(PlayerManager.statePersistence.persistStateNow(reason = "empty_queue"))

        PlayerManager.publishCurrentQueue(listOf(song(7L)), 0)
        assertFalse(PlayerManager.statePersistence.persistStateNow(reason = "queued"))
        assertFalse(
            PlayerManager.statePersistence.persistStateNow(
                positionMs = 1_000L,
                shouldResumePlayback = true,
                reason = "explicit"
            )
        )
    }

    @Test
    fun `failed state writes are contained and not recorded as persisted`() = runTest {
        assertFalse(PlayerManager.isApplicationInitialized())
        PlayerManager.statePersistClock.markPersisted(123L)

        PlayerManager.publishCurrentQueue(emptyList(), -1)
        PlayerManager.statePersistence.persistStateImpl()
        PlayerManager.publishCurrentQueue(listOf(song(8L)), 0)
        PlayerManager.statePersistence.persistStateImpl()
        PlayerManager.statePersistence.persistStateImpl(positionMs = 5_000L, shouldResumePlayback = false)

        assertEquals(123L, PlayerManager.statePersistClock.lastPersistAtMs)
    }

    private fun song(id: Long) = SongItem(
        id = id,
        name = "Song $id",
        artist = "Artist",
        album = "Album",
        albumId = 0L,
        durationMs = 180_000L,
        coverUrl = null
    )
}
