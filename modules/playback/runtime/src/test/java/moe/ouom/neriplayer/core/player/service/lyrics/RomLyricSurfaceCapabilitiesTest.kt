package moe.ouom.neriplayer.core.player.service.lyrics

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RomLyricSurfaceCapabilitiesTest {

    @Test
    fun `a reported focus protocol decides super island support before the vendor`() {
        assertTrue(resolveXiaomiSuperIslandSupport("3", "Google", "google"))
        assertTrue(resolveXiaomiSuperIslandSupport(" 1 ", null, null))
        assertFalse(resolveXiaomiSuperIslandSupport("0", "Xiaomi", "Redmi"))
    }

    @Test
    fun `super island falls back to the xiaomi family when the protocol is unreadable`() {
        assertTrue(resolveXiaomiSuperIslandSupport(null, "Xiaomi", "Redmi"))
        assertTrue(resolveXiaomiSuperIslandSupport("", "unknown", "POCO"))
        assertTrue(resolveXiaomiSuperIslandSupport("not-a-number", " xiaomi ", null))
        assertFalse(resolveXiaomiSuperIslandSupport(null, "Google", "google"))
        assertFalse(resolveXiaomiSuperIslandSupport(null, null, null))
    }

    @Test
    fun `coloros lock-screen lyrics never show below the privileged writer's minimum sdk`() {
        assertFalse(
            resolveColorOsLockscreenLyricSupport(COLOROS_LOCKSCREEN_LYRICS_MIN_SDK - 1, true, "OPPO", "OPPO")
        )
    }

    @Test
    fun `the system ui asset decides coloros support before the vendor`() {
        val sdk = COLOROS_LOCKSCREEN_LYRICS_MIN_SDK
        assertTrue(resolveColorOsLockscreenLyricSupport(sdk, true, "Google", "google"))
        assertFalse(resolveColorOsLockscreenLyricSupport(sdk, false, "OnePlus", "OnePlus"))
    }

    @Test
    fun `coloros falls back to oplus vendors when the asset cannot be probed`() {
        val sdk = COLOROS_LOCKSCREEN_LYRICS_MIN_SDK
        assertTrue(resolveColorOsLockscreenLyricSupport(sdk, null, "OPPO", null))
        assertTrue(resolveColorOsLockscreenLyricSupport(sdk, null, null, "OnePlus"))
        assertTrue(resolveColorOsLockscreenLyricSupport(sdk, null, " realme ", null))
        assertFalse(resolveColorOsLockscreenLyricSupport(sdk, null, "Xiaomi", "Xiaomi"))
    }
}
