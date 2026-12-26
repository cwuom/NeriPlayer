package moe.ouom.neriplayer.ui.component.sheet

import android.content.res.Configuration
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HalfExpandableSheetPolicyTest {
    @Test
    fun `only short landscape windows give up the half height`() {
        assertTrue(isShortLandscapeWindow(Configuration.ORIENTATION_LANDSCAPE, 411.dp))
        assertFalse(isShortLandscapeWindow(Configuration.ORIENTATION_LANDSCAPE, 800.dp))
        assertFalse(isShortLandscapeWindow(Configuration.ORIENTATION_PORTRAIT, 411.dp))
    }
}
