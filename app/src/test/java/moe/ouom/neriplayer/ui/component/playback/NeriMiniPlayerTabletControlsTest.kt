package moe.ouom.neriplayer.ui.component.playback

import android.content.res.Configuration
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NeriMiniPlayerTabletControlsTest {
    @Test
    fun widePhoneDoesNotGainTabletControls() {
        assertFalse(shouldShowMiniPlayerSkipControls(360, 1280.dp))
        assertFalse(shouldShowMiniPlayerSkipControls(599, 800.dp))
    }

    @Test
    fun carControlsRequireRoomForTheSameMetadataAndTouchTargetsAsTablets() {
        val carMode = Configuration.UI_MODE_TYPE_CAR or Configuration.UI_MODE_NIGHT_YES
        assertFalse(shouldShowMiniPlayerSkipControls(320, 375.dp, carMode))
        assertTrue(shouldShowMiniPlayerSkipControls(320, 376.dp, carMode))
        assertFalse(shouldShowMiniPlayerSkipControls(320, 800.dp, Configuration.UI_MODE_TYPE_DESK))
    }

    @Test
    fun tabletPortraitAndLandscapeBothShowSkipControls() {
        assertTrue(shouldShowMiniPlayerSkipControls(600, 784.dp))
        assertTrue(shouldShowMiniPlayerSkipControls(800, 1264.dp))
    }

    @Test
    fun narrowTabletReservesMetadataBeforeShowingThreeControls() {
        assertFalse(shouldShowMiniPlayerSkipControls(800, 344.dp))
        assertFalse(shouldShowMiniPlayerSkipControls(800, 375.dp))
        assertTrue(shouldShowMiniPlayerSkipControls(800, 376.dp))
    }
}
