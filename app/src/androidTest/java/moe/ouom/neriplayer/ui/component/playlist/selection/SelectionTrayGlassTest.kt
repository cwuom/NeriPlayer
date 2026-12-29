package moe.ouom.neriplayer.ui.component.playlist.selection

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import kotlin.math.abs
import kotlin.math.roundToInt
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.settings.appearance.AdvancedBlurQuality
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.testutil.assumeComposeHostAvailable
import moe.ouom.neriplayer.testutil.captureCommittedFrame
import moe.ouom.neriplayer.ui.effect.glass.ADVANCED_GLASS_MIN_SDK
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassController
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassHost
import moe.ouom.neriplayer.ui.effect.glass.captureAdvancedGlassBackdrop
import moe.ouom.neriplayer.ui.effect.glass.rememberAdvancedGlassBackdrop
import moe.ouom.neriplayer.ui.theme.LocalHasCustomBackground
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 页面左边是红白细条，右边是蓝白细条。模糊以后细条混成一片，左右的颜色还分得出来 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = Build.VERSION_CODES.TIRAMISU)
class SelectionTrayGlassTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var blurOn by mutableStateOf(true)
    private var quality by mutableStateOf(AdvancedBlurQuality.Default)
    private var left by mutableStateOf(Color.Red)
    private var selecting by mutableStateOf(true)
    private var trayColor = Color.Unspecified

    @Before
    fun assumeDeviceUnlocked() = assumeComposeHostAvailable()

    @Test
    fun thePageShowsThroughTheTrayBlurred() {
        showPage()
        for (each in AdvancedBlurQuality.entries) {
            composeRule.runOnIdle { quality = each }
            capture { page, tray ->
                assertFrosted("$each", page, tray)
                val above = page.stripes((tray.top - ABOVE_TRAY_PX).roundToInt(), tray)
                assertTrue("$each leaves the page above the tray sharp, contrast $above", above > 0.9f)
            }
        }
    }

    @Test
    fun theGlassFollowsThePageBehindIt() {
        showPage()
        capture { page, tray -> assertTrue(page.leftEdge(tray).let { it.red > it.green + VISIBLE_TINT }) }
        composeRule.runOnIdle { left = Color.Green }
        capture { page, tray -> assertTrue(page.leftEdge(tray).let { it.green > it.red + VISIBLE_TINT }) }
    }

    @Test
    fun theTrayIsSolidWithoutAdvancedBlur() {
        blurOn = false
        showPage()
        capture { page, tray ->
            for (x in tray.innerColumns()) {
                assertClose("at $x", trayColor, page[x, tray.edgeRow()])
            }
        }
    }

    @Test
    fun aBackgroundPictureUnderThePageIsBlurredAsWell() {
        showPage(pictureUnderPage = true)
        capture { page, tray -> assertFrosted("a background picture", page, tray) }
    }

    @Test
    fun thePageIsSharpAgainOnceTheTrayIsGone() {
        showPage()
        lateinit var tray: Rect
        capture { _, bounds -> tray = bounds }
        composeRule.runOnIdle { selecting = false }
        composeRule.onNodeWithTag(SELECTION_TRAY_TAG).assertDoesNotExist()
        val contrast = pixels().stripes(tray.edgeRow(), tray)
        assertTrue("nothing is left of the glass, contrast $contrast", contrast > 0.9f)
    }

    private fun assertFrosted(what: String, page: PixelMap, tray: Rect) {
        val leftEdge = page.leftEdge(tray)
        val rightEdge = page.rightEdge(tray)
        assertTrue("$what shows red on the left: $leftEdge", leftEdge.red > leftEdge.blue + VISIBLE_TINT)
        assertTrue("$what shows blue on the right: $rightEdge", rightEdge.blue > rightEdge.red + VISIBLE_TINT)
        val contrast = page.stripes(tray.edgeRow(), tray)
        assertTrue("$what is blurred under the tray, contrast $contrast", contrast < 0.05f)
    }

    private fun showPage(pictureUnderPage: Boolean = false) = composeRule.setContent {
        NeriTheme(
            followSystemDark = false, forceDark = false, dynamicColor = false,
            seedColorHex = "885522", uiStyle = UiStyle.Clean, animateColors = false
        ) {
            trayColor = MaterialTheme.colorScheme.surfaceContainerLow
            val picture = rememberAdvancedGlassBackdrop()
            CompositionLocalProvider(LocalHasCustomBackground provides pictureUnderPage) {
                AdvancedGlassHost(controller(), backgroundBackdrop = picture, contentBackdrop = rememberAdvancedGlassBackdrop()) {
                    Box(Modifier.size(360.dp, 400.dp).testTag(SCREEN)) {
                        if (pictureUnderPage) Stripes(Modifier.captureAdvancedGlassBackdrop(picture))
                        Page { if (!pictureUnderPage) Stripes() }
                    }
                }
            }
        }
    }

    @Composable
    private fun Page(content: @Composable () -> Unit) {
        SelectionTrayHost(
            selecting = selecting,
            songs = { listOf(SongItem(1L, "Song", "Artist", "Album", 1L, 1_000L, null)) },
            onDone = {},
            tools = SelectionTools(onMove = SelectionAction {}, onSync = SelectionAction {}, removal = SelectionRemoval {}),
            modifier = Modifier.fillMaxSize()
        ) { content() }
    }

    @Composable
    private fun Stripes(modifier: Modifier = Modifier) = Box(
        modifier.fillMaxSize().background(Color.White).drawBehind {
            val stripe = STRIPE.toPx()
            for (index in 0..(size.width / stripe).toInt() step 2) {
                val x = index * stripe
                drawRect(if (x < size.width / 2) left else Color.Blue, Offset(x, 0f), Size(stripe, size.height))
            }
        }
    )

    private fun controller() = AdvancedGlassController(
        sdkInt = ADVANCED_GLASS_MIN_SDK,
        advancedBlurEnabled = blurOn,
        enhancedAdvancedBlurEnabled = false,
        backendReady = true,
        advancedBlurQuality = quality
    )

    private fun capture(check: (page: PixelMap, tray: Rect) -> Unit) {
        val screen = composeRule.onNodeWithTag(SCREEN).fetchSemanticsNode().boundsInRoot
        val tray = composeRule.onNodeWithTag(SELECTION_TRAY_TAG).fetchSemanticsNode().boundsInRoot
        check(pixels(), tray.translate(-screen.topLeft))
    }

    private fun pixels(): PixelMap {
        val bitmap = composeRule.captureCommittedFrame(composeRule.onNodeWithTag(SCREEN))
        return try {
            bitmap.asImageBitmap().toPixelMap()
        } finally {
            bitmap.recycle()
        }
    }

    /** 托盘最上面这一行没有图标和按钮，只有托盘自己的底 */
    private fun Rect.edgeRow(): Int = (top + EDGE_ROW * density).roundToInt()

    /** 避开两头的圆角 */
    private fun Rect.innerColumns(): IntRange =
        (left + CORNER * density).roundToInt()..(right - CORNER * density).roundToInt()

    private fun PixelMap.leftEdge(tray: Rect): Color = this[tray.innerColumns().first, tray.edgeRow()]
    private fun PixelMap.rightEdge(tray: Rect): Color = this[tray.innerColumns().last, tray.edgeRow()]

    /** 左半边十根细条里最亮和最暗的差，细条清楚时接近 1 */
    private fun PixelMap.stripes(y: Int, tray: Rect): Float {
        val start = tray.innerColumns().first
        val greens = (start until start + (STRIPE.value * density * 10).roundToInt()).map { this[it, y].green }
        return greens.max() - greens.min()
    }

    private fun assertClose(message: String, expected: Color, actual: Color) = assertEquals(
        "$message: expected $expected, was $actual", 0f,
        maxOf(abs(expected.red - actual.red), abs(expected.green - actual.green), abs(expected.blue - actual.blue)), 0.02f
    )

    private val density: Float get() = composeRule.density.density

    private companion object {
        const val SCREEN = "screen"
        const val VISIBLE_TINT = 0.1f
        const val ABOVE_TRAY_PX = 40f
        const val EDGE_ROW = 4f
        const val CORNER = 32f
        val STRIPE = 4.dp
    }
}
