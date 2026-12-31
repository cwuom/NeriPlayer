package moe.ouom.neriplayer.ui.component.playback

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.R as CoreCommonR
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlaybackTitleAndBadgeComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val titleStyle = TextStyle(fontSize = 20.sp)

    @Test
    fun `source badge shows the icon and label of each playback source`() {
        var source by mutableStateOf(PlaybackSourceType.NETEASE)
        composeRule.setContent { PlaybackSourceBadge(source = source) }
        val expected = listOf(
            Triple(PlaybackSourceType.NETEASE, CoreCommonR.string.cd_netease, CoreCommonR.string.nowplaying_netease_cloud),
            Triple(PlaybackSourceType.BILIBILI, CoreCommonR.string.cd_bilibili, CoreCommonR.string.nowplaying_bilibili),
            Triple(PlaybackSourceType.YOUTUBE_MUSIC, CoreCommonR.string.common_youtube, CoreCommonR.string.nowplaying_youtube_music),
            Triple(PlaybackSourceType.LOCAL, CoreCommonR.string.local_files, CoreCommonR.string.local_files)
        )

        expected.forEach { (type, iconDescription, label) ->
            source = type
            composeRule.waitForIdle()
            composeRule.onNodeWithContentDescription(context.getString(iconDescription)).assertExists()
            composeRule.onNodeWithText(context.getString(label)).assertExists()
        }
    }

    @Test
    fun `source badge keeps only the icon when the cover is too small for the label`() {
        val label = context.getString(CoreCommonR.string.local_files)
        var width by mutableStateOf(300.dp)
        composeRule.setContent {
            Box(Modifier.width(width)) { PlaybackSourceBadge(source = PlaybackSourceType.LOCAL) }
        }
        composeRule.onNodeWithText(label).assertIsDisplayed()

        width = 40.dp

        composeRule.onNodeWithText(label).assertIsNotDisplayed()
        composeRule.onNodeWithContentDescription(label).assertIsDisplayed()
    }

    @Test
    fun `local files and music servers use different icons`() {
        var source by mutableStateOf(PlaybackSourceType.LOCAL)
        lateinit var view: View
        composeRule.setContent {
            view = LocalView.current
            Box(Modifier.width(40.dp)) { PlaybackSourceBadge(source = source) }
        }
        fun picture(): Bitmap = composeRule.runOnIdle {
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        val local = picture()
        // 同一来源画两次应当一样，下面的不同才说明换了图标
        assertTrue(local.sameAs(picture()))

        source = PlaybackSourceType.SUBSONIC

        assertFalse(local.sameAs(picture()))
    }

    @Test
    fun `mod badge names the source and keeps long names off the cover`() {
        var name by mutableStateOf<String?>("星尘音乐源")
        composeRule.setContent { PlaybackSourceBadge(source = PlaybackSourceType.MOD, modName = name) }
        composeRule.onNodeWithText("星尘音乐源").assertExists()

        name = "很长的名字".repeat(20)
        composeRule.onNodeWithText(name.orEmpty()).assertWidthIsEqualTo(160.dp)

        name = null
        composeRule.onNodeWithText(context.getString(CoreCommonR.string.mod_source)).assertExists()
    }

    @Test
    fun `title shows a distinct subtitle with or without marquee`() {
        var subtitle by mutableStateOf<String?>("幻昼")
        var marquee by mutableStateOf(false)
        composeRule.setContent {
            NowPlayingSongTitle(
                text = "Illusionary Daytime",
                subtitle = subtitle,
                marqueeEnabled = marquee,
                color = Color.Black,
                style = titleStyle
            )
        }
        val title = composeRule.onNodeWithText("Illusionary Daytime（幻昼）").assertIsDisplayed()
        val text = title.fetchSemanticsNode().config[SemanticsProperties.Text].single()
        val subtitleStyle = text.spanStyles.single().item
        assertEquals(SpanStyle(color = Color.Black.copy(alpha = 0.68f)), subtitleStyle)
        marquee = true
        composeRule.onNodeWithText("Illusionary Daytime（幻昼）").assertIsDisplayed()
        subtitle = " Illusionary Daytime "
        composeRule.onNodeWithText("Illusionary Daytime").assertIsDisplayed()
        subtitle = null
        composeRule.onNodeWithText("Illusionary Daytime").assertIsDisplayed()
    }

    @Test
    fun `title without marquee stays put`() {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            NowPlayingSongTitle(
                text = LONG_TITLE,
                marqueeEnabled = false,
                style = titleStyle,
                modifier = Modifier.width(80.dp)
            )
        }
        composeRule.mainClock.advanceTimeBy(100L)
        val start = titleLeft()

        composeRule.mainClock.advanceTimeBy(3_000L)

        assertEquals(start, titleLeft(), 0f)
    }

    @Test
    fun `marquee title that fits does not move`() {
        setMarqueeTitle("Short")
        val start = titleLeft("Short")

        composeRule.mainClock.advanceTimeBy(3_000L)

        assertEquals(start, titleLeft("Short"), 0f)
    }

    @Test
    fun `marquee title that overflows scrolls after the initial pause`() {
        setMarqueeTitle(LONG_TITLE)
        val start = titleLeft()

        composeRule.mainClock.advanceTimeBy(500L)
        assertEquals(start, titleLeft(), 0f)
        composeRule.mainClock.advanceTimeBy(2_000L)
        val scrolled = titleLeft()

        assertTrue("title should scroll left: $start -> $scrolled", scrolled < start)
    }

    private fun setMarqueeTitle(text: String) {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            NowPlayingSongTitle(
                text = text,
                marqueeEnabled = true,
                style = titleStyle,
                modifier = Modifier.width(240.dp)
            )
        }
        composeRule.mainClock.advanceTimeBy(100L)
    }

    private fun titleLeft(text: String = LONG_TITLE): Float =
        composeRule.onNodeWithText(text).fetchSemanticsNode().positionInRoot.x

    private companion object {
        const val LONG_TITLE = "An exceptionally long song title that cannot fit on one line"
    }
}
