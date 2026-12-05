package moe.ouom.neriplayer.core.player.runtime.progress

import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackStatusOwnerTest {
    @Test
    fun `starts stopped at the beginning with no recorded writer`() {
        val owner = PlaybackStatusOwner()

        assertEquals(0L, owner.positionMs.value)
        assertFalse(owner.isPlaying.value)
        assertNull(owner.lastPositionWriter)
        assertNull(owner.lastPlayingWriter)
    }

    @Test
    fun `publishes values unchanged and records the latest writer of each state`() {
        val owner = PlaybackStatusOwner()

        owner.publishPosition(PlaybackStatusWriter.ENGINE, 12_000L)
        owner.publishPlaying(PlaybackStatusWriter.DLNA, true)
        owner.publishPosition(PlaybackStatusWriter.USB_ROUTE, -5L)

        assertEquals(-5L, owner.positionMs.value)
        assertTrue(owner.isPlaying.value)
        assertEquals(PlaybackStatusWriter.USB_ROUTE, owner.lastPositionWriter)
        assertEquals(PlaybackStatusWriter.DLNA, owner.lastPlayingWriter)
    }

    @Test
    fun `the two states are written independently`() {
        val owner = PlaybackStatusOwner()

        owner.publishPlaying(PlaybackStatusWriter.LAN, true)
        owner.publishPlaying(PlaybackStatusWriter.LIFECYCLE, false)

        assertEquals(0L, owner.positionMs.value)
        assertNull(owner.lastPositionWriter)
        assertFalse(owner.isPlaying.value)
        assertEquals(PlaybackStatusWriter.LIFECYCLE, owner.lastPlayingWriter)
    }

    @Test
    fun `exposed flows cannot be cast back to writable state`() {
        val owner = PlaybackStatusOwner()

        assertFalse(owner.positionMs is MutableStateFlow<*>)
        assertFalse(owner.isPlaying is MutableStateFlow<*>)
    }
}
