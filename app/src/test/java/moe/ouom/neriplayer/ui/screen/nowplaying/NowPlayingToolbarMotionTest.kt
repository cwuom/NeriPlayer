package moe.ouom.neriplayer.ui.screen.nowplaying

import androidx.activity.ComponentActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NowPlayingToolbarMotionTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private var lyrics by mutableStateOf(false)

    @OptIn(ExperimentalSharedTransitionApi::class)
    private fun setPages() {
        composeRule.setContent {
            SharedTransitionLayout(Modifier.requiredSize(300.dp, 100.dp)) {
                AnimatedContent(
                    targetState = lyrics,
                    transitionSpec = {
                        fadeIn(tween(DurationMillis, easing = LinearEasing)) togetherWith
                            fadeOut(tween(DurationMillis, easing = LinearEasing))
                    }
                ) { onLyrics ->
                    Box(Modifier.fillMaxSize()) {
                        // 两页的按钮位置不同，共享以后中途画在两者之间
                        Box(
                            Modifier.offset(x = if (onLyrics) LyricsX else 0.dp).size(40.dp)
                                .nowPlayingToolbarElement("karaoke", this@SharedTransitionLayout, this@AnimatedContent)
                                .testTag(if (onLyrics) "lyrics" else "cover")
                                .background(Color.Black)
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false
    }

    private fun switchToLyrics() {
        lyrics = true
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeBy(FrameMillis * 3)
    }

    @Test
    fun `only one shared toolbar button is placed while switching pages`() {
        setPages()
        val end = with(composeRule.density) { LyricsX.toPx() }

        switchToLyrics()

        // 共享时新页的按钮从旧位置飞过来；没共享的话它一开始就在自己的位置，两页的按钮叠在一起各画一份
        val left = composeRule.onNodeWithTag("lyrics").fetchSemanticsNode().boundsInRoot.left
        assertTrue("left=$left end=$end", left > 0f && left < end)
        assertEquals(left, composeRule.onNodeWithTag("cover").fetchSemanticsNode().boundsInRoot.left, 0.5f)
        composeRule.mainClock.advanceTimeBy(DurationMillis * 4L)
        assertEquals(end, composeRule.onNodeWithTag("lyrics").fetchSemanticsNode().boundsInRoot.left, 0.5f)
    }

    @Test
    fun `without a page transition the button keeps its own modifier`() {
        var modifier: Modifier? = null
        composeRule.setContent {
            modifier = Modifier.nowPlayingToolbarElement("karaoke", null, null)
        }
        composeRule.waitForIdle()

        assertSame(Modifier, modifier)
    }

    private companion object {
        const val DurationMillis = 300
        const val FrameMillis = 16L
        val LyricsX = 200.dp
    }
}
