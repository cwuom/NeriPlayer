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
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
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

    @OptIn(ExperimentalSharedTransitionApi::class)
    @Test
    fun `the shared toolbar button moves its tint from the other page to its own`() {
        var lyrics by mutableStateOf(false)
        var enteringTint = Color.Unspecified
        composeRule.setContent {
            SharedTransitionLayout {
                AnimatedContent(
                    targetState = lyrics,
                    transitionSpec = {
                        fadeIn(tween(DurationMillis, easing = LinearEasing)) togetherWith
                            fadeOut(tween(DurationMillis, easing = LinearEasing))
                    }
                ) { onLyrics ->
                    val tint = nowPlayingToolbarTint(this, if (onLyrics) LyricsTint else CoverTint, if (onLyrics) CoverTint else LyricsTint)
                    if (onLyrics) enteringTint = tint
                    Box(
                        Modifier.size(40.dp)
                            .nowPlayingToolbarElement("karaoke", this@SharedTransitionLayout, this)
                            .background(tint)
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false

        lyrics = true
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeBy(FrameMillis * 3)
        // 刚开始切换时还是封面页的颜色，不会一下子跳到歌词页的
        assertNotEquals(Color.Unspecified, enteringTint)
        assertNotEquals(LyricsTint, enteringTint)

        composeRule.mainClock.advanceTimeBy(DurationMillis * 4L)
        assertEquals(LyricsTint, enteringTint)
    }

    @Test
    fun `without a page transition the button keeps its own tint and modifier`() {
        var tint = Color.Unspecified
        var modifier: Modifier? = null
        composeRule.setContent {
            tint = nowPlayingToolbarTint(null, LyricsTint, CoverTint)
            modifier = Modifier.nowPlayingToolbarElement("karaoke", null, null)
        }
        composeRule.waitForIdle()

        assertEquals(LyricsTint, tint)
        assertSame(Modifier, modifier)
    }

    private companion object {
        const val DurationMillis = 300
        const val FrameMillis = 16L
        val LyricsTint = Color.White
        val CoverTint = Color.Black
    }
}
