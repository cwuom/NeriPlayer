package moe.ouom.neriplayer.core.player.playback.start

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.testing.PlayerTestEnvironment
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test

class PlaybackStartReadinessTest {
    private val previousQueue = PlayerManager.currentQueueSnapshot()
    private val previousInitialized = PlayerManager.engine.initialized
    private val previousInitializationInProgress = PlayerManager.engine.initializationInProgress

    @Before
    fun setUp() {
        PlayerTestEnvironment.install()
    }

    @After
    fun tearDown() {
        PlayerManager.engine.installForTest(
            initialized = previousInitialized,
            initializationInProgress = previousInitializationInProgress
        )
        PlayerManager.publishCurrentQueue(previousQueue.playlist, previousQueue.currentIndex)
        PlayerTestEnvironment.reset()
    }

    @Test
    fun `a play tap while the player cannot start is ignored instead of crashing`() {
        // 初始化还在进行或刚回滚时，懒初始化不会启动播放器
        PlayerManager.engine.installForTest(initialized = false, initializationInProgress = true)
        PlayerManager.publishCurrentQueue(emptyList(), -1)

        PlayerManager.playPlaylist(listOf(song(1L), song(2L)), 1)

        assertFalse(PlayerManager.initialized)
        assertEquals(emptyList<SongItem>(), PlayerManager.currentQueueSnapshot().playlist)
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
