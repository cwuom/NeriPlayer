package moe.ouom.neriplayer.core.player.playback.start.stage

import moe.ouom.neriplayer.core.player.heartbeat.DislikesFixture
import moe.ouom.neriplayer.core.player.heartbeat.dislikedSong
import moe.ouom.neriplayer.core.player.playback.start.SongPlaybackStartFixture.Companion.song
import moe.ouom.neriplayer.core.player.playback.start.SongPlaybackStartFixture.Companion.withFixture
import moe.ouom.neriplayer.core.player.playback.start.SongPlaybackStartFixture.Companion.youtube
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 这首有了地址才轮到下一首，免得两首抢着解析 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class PlaybackStartPrefetchTest {
    @Test
    fun `the next song is prepared as soon as this one has its address`() {
        assertEquals(
            listOf("YouTubePrefetchOwner.prefetchQueueWindow([song2, song3], 0, after_current_resolved)"),
            prepared(playing = youtube(1L))
        )
    }

    @Test
    fun `songs that will be skipped are not prepared`() {
        DislikesFixture(dislikedSong(youtube(2L))).installedDuring {
            assertEquals(
                listOf("YouTubePrefetchOwner.prefetchQueueWindow([song3], 0, after_current_resolved)"),
                prepared(playing = youtube(1L))
            )
        }
        DislikesFixture(dislikedSong(youtube(3L))).installedDuring {
            assertEquals("the last one that plays", emptyList<String>(), prepared(playing = youtube(2L), index = 1))
        }
    }

    @Test
    fun `nothing is prepared too early or for another service`() {
        val nothing = emptyList<String>()
        assertEquals("nothing is playing", nothing, prepared(playing = null))
        assertEquals("another service", nothing, prepared(playing = song(1L)))
        assertEquals("no address yet", nothing, prepared(playing = youtube(1L), resolvedAtMs = 0L))
        assertEquals("the last one", nothing, prepared(playing = youtube(3L), index = 2))
    }

    private fun prepared(playing: SongItem?, index: Int = 0, resolvedAtMs: Long = 1L): List<String> {
        var calls = emptyList<String>()
        withFixture(youtube(1L), youtube(2L), youtube(3L)) {
            queue.publish(queue.snapshot().playlist, index)
            nowPlaying.publishCurrentSong(playing)
            currentMedia.markResolvedAt(resolvedAtMs)
            prefetch().warmNextYouTubeMusic()
            calls = callsTo("YouTubePrefetchOwner")
        }
        return calls
    }
}
