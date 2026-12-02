package moe.ouom.neriplayer.core.player.state

import moe.ouom.neriplayer.data.model.playback.RestoredPlaybackState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackResumeOwnerTest {
    private val updates = mutableListOf<Boolean>()
    private val owner = PlaybackResumeOwner { updates += it }

    @Test
    fun `every resume request update runs the side effect, even when unchanged`() {
        owner.updateResumeRequested(true)
        owner.updateResumeRequested(true)
        owner.updateResumeRequested(false)

        assertFalse(owner.resumeRequested)
        assertEquals(listOf(true, true, false), updates)
    }

    @Test
    fun `side effect observes the new value`() {
        val seen = mutableListOf<Boolean>()
        lateinit var observed: PlaybackResumeOwner
        observed = PlaybackResumeOwner { seen += observed.resumeRequested }

        observed.updateResumeRequested(true)

        assertEquals(listOf(true), seen)
    }

    @Test
    fun `auto resume suppression toggles for the session`() {
        assertFalse(owner.autoResumeSuppressedForSession)
        owner.suppressAutoResumeForSession()
        assertTrue(owner.autoResumeSuppressedForSession)
        owner.allowAutoResumeForSession()
        assertFalse(owner.autoResumeSuppressedForSession)
    }

    @Test
    fun `restored playback is set, suppressed and cleared`() {
        assertSame(RestoredPlaybackState.None, owner.restoredSnapshot())

        owner.setRestored(positionMs = 42_000L, shouldResume = true)
        assertEquals(RestoredPlaybackState.ResumePending(42_000L), owner.restoredSnapshot())
        assertEquals(42_000L, owner.restoredResumePositionMs)
        assertTrue(owner.restoredShouldResume)

        owner.suppressRestoredAutoResume()
        assertEquals(RestoredPlaybackState.Paused(42_000L), owner.restoredSnapshot())
        assertFalse(owner.restoredShouldResume)
        assertEquals(42_000L, owner.restoredResumePositionMs)

        owner.clearRestored()
        assertSame(RestoredPlaybackState.None, owner.restoredSnapshot())
        assertEquals(0L, owner.restoredResumePositionMs)
    }

    @Test
    fun `consume only clears the snapshot it was given`() {
        owner.setRestored(positionMs = 1_000L, shouldResume = true)
        val stale = owner.restoredSnapshot()
        owner.setRestored(positionMs = 2_000L, shouldResume = true)

        assertFalse(owner.consumeRestored(stale))
        assertEquals(2_000L, owner.restoredResumePositionMs)

        assertTrue(owner.consumeRestored(owner.restoredSnapshot()))
        assertSame(RestoredPlaybackState.None, owner.restoredSnapshot())
    }
}
