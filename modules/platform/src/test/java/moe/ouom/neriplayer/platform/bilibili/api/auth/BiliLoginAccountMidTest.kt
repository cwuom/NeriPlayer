package moe.ouom.neriplayer.platform.bilibili.api.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BiliLoginAccountMidTest {
    @Test
    fun `login mid needs both a session and a stored account id`() {
        assertEquals(7L, biliLoginAccountMid(mapOf("SESSDATA" to "s", "DedeUserID" to "7")))
        assertNull(biliLoginAccountMid(mapOf("SESSDATA" to "s")))
        assertNull(biliLoginAccountMid(mapOf("SESSDATA" to " ", "DedeUserID" to "7")))
        assertNull(biliLoginAccountMid(mapOf("SESSDATA" to "s", "DedeUserID" to "0")))
        assertNull(biliLoginAccountMid(mapOf("SESSDATA" to "s", "DedeUserID" to "abc")))
    }
}
