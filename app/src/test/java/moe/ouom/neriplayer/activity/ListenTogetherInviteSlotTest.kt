package moe.ouom.neriplayer.activity

import moe.ouom.neriplayer.data.model.ltw.session.ListenTogetherInvite
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ListenTogetherInviteSlotTest {
    private val joined = ListenTogetherInvite(roomId = "ROOMA1", joinSecret = "a")

    @Test
    fun `finishing a join clears the invite it handled`() {
        assertNull(pendingInviteAfterJoin(joined.copy(), joined))
    }

    @Test
    fun `an invite opened while joining stays for the user`() {
        val later = ListenTogetherInvite(roomId = "ROOMB2", joinSecret = "b")

        assertEquals(later, pendingInviteAfterJoin(later, joined))
    }

    @Test
    fun `an empty slot stays empty`() {
        assertNull(pendingInviteAfterJoin(null, joined))
    }
}
