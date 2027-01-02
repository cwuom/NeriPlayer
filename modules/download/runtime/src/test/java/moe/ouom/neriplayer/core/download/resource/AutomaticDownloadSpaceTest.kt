package moe.ouom.neriplayer.core.download.resource

import android.os.Environment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class AutomaticDownloadSpaceTest {
    @Test
    fun `less than 32 GB is short and exactly 32 GB is not`() {
        reportFreeSpace(LIMIT_BLOCKS)
        assertFalse(AutomaticDownloadSpace.isShort())
        reportFreeSpace(LIMIT_BLOCKS - 1)
        assertTrue(AutomaticDownloadSpace.isShort())
    }

    @Test
    fun `a completely full phone is short`() {
        reportFreeSpace(0)
        assertEquals(0L, AutomaticDownloadSpace.freeBytes())
        assertTrue(AutomaticDownloadSpace.isShort())
    }

    @Test
    fun `unknown free space does not hold anything back`() {
        assertNull(AutomaticDownloadSpace.freeBytes())
        assertFalse(AutomaticDownloadSpace.isShort())
    }

    private fun reportFreeSpace(blocks: Int) =
        ShadowStatFs.registerStats(Environment.getDataDirectory().path, 2 * LIMIT_BLOCKS, blocks, blocks)

    private companion object {
        const val LIMIT_BLOCKS = 32 * ((1 shl 30) / ShadowStatFs.BLOCK_SIZE)
    }
}
