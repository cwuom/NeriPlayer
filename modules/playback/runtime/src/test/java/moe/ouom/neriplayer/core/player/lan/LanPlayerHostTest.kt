package moe.ouom.neriplayer.core.player.lan

import kotlinx.coroutines.flow.MutableStateFlow
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class LanPlayerHostTest {
    @Test fun selectedTrackReportsPositionWhenItBecomesTheCurrentSong() {
        val selected = SongItem(1, "Selected", "Artist", "Album", 0, 180_000, null,
            channelId = "netease", audioId = "1")
        val other = selected.copy(id = 2, name = "Other", audioId = "2")
        val host = object : LanPlayerHost by mock(LanPlayerHost::class.java) {
            override val currentQueueFlow = MutableStateFlow(listOf(selected, other))
            override val currentIndex = 0
            override val currentSongFlow = MutableStateFlow<SongItem?>(other)
            override val playbackPositionFlow = MutableStateFlow(2500L)
        }
        val adapter = LanPlayerAdapter(host) { true }

        assertEquals("netease:1", adapter.currentTrack()?.stableKey)
        assertEquals(0.0, adapter.positionSeconds(), 0.0)

        host.currentSongFlow.value = selected

        assertEquals(2.5, adapter.positionSeconds(), 0.0)
    }

    @Test fun playerManagerPortReturnsTheOriginalPositionFlow() {
        assertSame(PlayerManager.playbackPositionFlow, PlayerManagerLanHostPort.playbackPositionFlow)
    }
}
