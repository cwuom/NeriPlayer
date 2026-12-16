package moe.ouom.neriplayer.ui.screen.nowplaying

import android.app.Application
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w360dp-h800dp-port-mdpi")
class NowPlayingPortraitLayoutTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun `standard portrait limits artwork by width and leaves the remaining space for lyrics`() {
        composeRule.setContent {
            NowPlayingPortraitLayout(
                modifier = Modifier.size(300.dp, 500.dp),
                beforeCoverSpacing = 16.dp,
                topBar = { Spacer(Modifier.height(48.dp)) },
                cover = { Spacer(Modifier.fillMaxSize()) },
                leadingContent = { Spacer(Modifier.height(112.dp)) },
                middleContent = { Spacer(Modifier.fillMaxSize().testTag("lyrics")) },
                trailingContent = { Spacer(Modifier.fillMaxWidth().height(64.dp).testTag("toolbar")) },
                fold = null
            )
        }
        composeRule.onNodeWithTag("nowPlayingPhonePortraitCover").assertHeightIsEqualTo(216.dp)
        composeRule.onNodeWithTag("lyrics").assertHeightIsEqualTo(44.dp)
        assertEquals(bounds("lyrics").bottom, bounds("toolbar").top)
        assertEquals(bounds("nowPlayingPhonePortraitLayout").bottom, bounds("toolbar").bottom)
    }

    @Test
    fun `immersive portrait reserves controls and can scroll only when controls overflow`() {
        var height by mutableStateOf(400.dp)
        composeRule.setContent {
            NowPlayingPortraitLayout(
                modifier = Modifier.size(300.dp, height),
                beforeCoverSpacing = 16.dp,
                topBar = { Spacer(Modifier.fillMaxWidth().height(48.dp).testTag("back")) },
                cover = { Spacer(Modifier.fillMaxSize()) },
                leadingContent = { Spacer(Modifier.fillMaxWidth().height(112.dp).testTag("controls")) },
                trailingContent = { Spacer(Modifier.fillMaxWidth().height(64.dp).testTag("toolbar")) },
                fold = null
            )
        }
        val layout = "nowPlayingImmersivePortraitLayout"
        composeRule.onNodeWithTag("nowPlayingImmersiveCover").assertHeightIsEqualTo(160.dp)
        assertEquals(bounds("controls").bottom, bounds("toolbar").top)
        assertEquals(bounds(layout).bottom, bounds("toolbar").bottom)
        composeRule.runOnIdle { height = 200.dp }
        composeRule.onNodeWithTag("nowPlayingImmersiveCover").assertHeightIsEqualTo(0.dp)
        composeRule.onNodeWithTag("toolbar").performScrollTo()
        assertEquals(bounds(layout).bottom, bounds("toolbar").bottom)
        assertEquals(bounds("controls").bottom, bounds("toolbar").top)
        composeRule.onNodeWithTag("back").performScrollTo()
        assertEquals(bounds(layout).top, bounds("back").top)
    }

    private fun bounds(tag: String) = composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot()
}
