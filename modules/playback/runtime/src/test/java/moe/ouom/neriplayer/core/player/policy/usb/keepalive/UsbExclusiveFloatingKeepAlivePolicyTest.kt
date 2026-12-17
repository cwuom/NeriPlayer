package moe.ouom.neriplayer.core.player.policy.usb.keepalive

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbExclusiveFloatingKeepAlivePolicyTest {
    @Test
    fun `floating keepalive needs both the user switch and overlay permission`() {
        assertTrue(shouldShowUsbExclusiveFloatingKeepAlive(preferenceEnabled = true) { true })
        assertFalse(shouldShowUsbExclusiveFloatingKeepAlive(preferenceEnabled = true) { false })
        assertFalse(shouldShowUsbExclusiveFloatingKeepAlive(preferenceEnabled = false) { true })
        assertFalse(shouldShowUsbExclusiveFloatingKeepAlive(preferenceEnabled = false) { false })
    }

    @Test
    fun `healthy ticks skip overlay checks when disabled and tolerate a revoked permission`() {
        repeat(60) {
            assertFalse(shouldShowUsbExclusiveFloatingKeepAlive(false) { throw AssertionError("unnecessary lookup") })
        }
        assertFalse(shouldShowUsbExclusiveFloatingKeepAlive(true) { throw SecurityException("blocked") })
    }
}
