package moe.ouom.neriplayer.core.download.manager.state

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PostponedArtifactRecoverySlotTest {
    private val slot = PostponedArtifactRecoverySlot()
    private val recovery = PostponedArtifactRecovery(rootKey = "tree:music", admissionTicket = 3L)

    @Test
    fun `looking at the postponed recovery does not use it up`() {
        assertNull(slot.current())

        slot.postpone(recovery)

        assertEquals(recovery, slot.current())
        assertEquals(recovery, slot.current())
    }

    @Test
    fun `a postponed recovery can be claimed once per start`() {
        assertFalse(slot.claim(recovery))
        slot.postpone(recovery)
        assertTrue(slot.claim(recovery))

        slot.postpone(recovery)

        assertNull(slot.current())
        assertFalse(slot.claim(recovery))
    }

    @Test
    fun `claiming another recovery leaves the postponed one alone`() {
        slot.postpone(recovery)

        assertFalse(slot.claim(recovery.copy(admissionTicket = 4L)))

        assertEquals(recovery, slot.current())
    }
}
