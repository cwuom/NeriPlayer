package moe.ouom.neriplayer.data.model.server

import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Test

class ServerRadioTimeTest {
    @Test fun `only live stations have no fixed length and position`() {
        val station = ServerRadioRef("9e8a8fc4-1e35-4b5a-884d-8bb2423cc791", "a").toSong("Night", "night.test", null)
        val song = SongItem(1L, "Song", "", "", 0L, 200_000L, null)
        assertEquals(0L, station.fixedTimeMs(24_000L))
        assertEquals(24_000L, song.fixedTimeMs(24_000L))
        assertEquals(24_000L, null.fixedTimeMs(24_000L))
    }
}
