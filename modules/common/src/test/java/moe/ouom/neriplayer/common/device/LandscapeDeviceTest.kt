package moe.ouom.neriplayer.common.device

import android.view.Surface
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LandscapeDeviceTest {
    @Test
    fun `a head unit or a tv is landscape without any rotation`() {
        assertTrue(isLandscapeDevice(Surface.ROTATION_0, 1024, 600))
        assertTrue(isLandscapeDevice(Surface.ROTATION_180, 1920, 1080))
    }

    @Test
    fun `a head unit turned to portrait by another app is still landscape`() {
        assertTrue(isLandscapeDevice(Surface.ROTATION_90, 600, 1024))
        assertTrue(isLandscapeDevice(Surface.ROTATION_270, 600, 1024))
    }

    @Test
    fun `a phone held sideways is not a landscape device`() {
        assertFalse(isLandscapeDevice(Surface.ROTATION_0, 1080, 2400))
        assertFalse(isLandscapeDevice(Surface.ROTATION_90, 2400, 1080))
        assertFalse(isLandscapeDevice(Surface.ROTATION_270, 2400, 1080))
    }

    @Test
    fun `nearly square foldables and unknown sizes are left alone`() {
        assertFalse(isLandscapeDevice(Surface.ROTATION_0, 2488, 2224))
        assertFalse(isLandscapeDevice(Surface.ROTATION_0, 0, 0))
        assertFalse(isLandscapeDevice(Surface.ROTATION_90, 0, 1080))
    }
}
