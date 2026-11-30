package moe.ouom.neriplayer.ui.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchCandidate
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchSource
import moe.ouom.neriplayer.data.model.lyrics.matching.RankedEditableLyricMatch
import moe.ouom.neriplayer.ui.screen.nowplaying.lyrics.LyricMatchResultsContent
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsPageGroupCard
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage
import moe.ouom.neriplayer.ui.screen.tab.settings.page.settingsPageRowTestTag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h900dp-mdpi")
class CleanPressMaskComponentTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var hostView: View

    @Test
    fun `settings first row highlights continuously to its parent group outline`() {
        setContent {
            Box(Modifier.padding(20.dp).width(320.dp)) {
                MiuixSettingsPageGroupCard(
                    pages = listOf(SettingsPage.General, SettingsPage.Language),
                    onPageClick = {},
                    modifier = Modifier.testTag(GroupTag)
                )
            }
        }
        val groupBounds = composeRule.onNodeWithTag(GroupTag).fetchSemanticsNode().boundsInRoot
        val row = composeRule.onNodeWithTag(settingsPageRowTestTag(SettingsPage.General))
            .assertIsDisplayed()
        val rowBounds = row.fetchSemanticsNode().boundsInRoot
        val centerX = rowBounds.width.toInt() / 2
        val centerY = rowBounds.height.toInt() / 2
        val idle = capture()
        assertEquals(SurfaceColor.toArgb(), idle.pixel(rowBounds, centerX, 1))
        assertEquals(SurfaceColor.toArgb(), idle.pixel(rowBounds, 1, centerY))

        row.performTouchInput { down(center) }
        composeRule.mainClock.advanceTimeBy(SettleMs)
        val pressed = capture()
        val topInside = pressed.pixel(rowBounds, centerX, 6)
        val leftInside = pressed.pixel(rowBounds, 6, centerY)
        assertDarker("首行内部必须实际绘制高亮", idle.pixel(rowBounds, centerX, 6), topInside)
        assertEquals("上侧高亮必须贴住 group 轮廓", topInside, pressed.pixel(rowBounds, centerX, 1))
        assertEquals("左侧高亮必须贴住 group 轮廓", leftInside, pressed.pixel(rowBounds, 1, centerY))
        assertCornersUnchanged(idle, pressed, groupBounds)

        row.performTouchInput { up() }
        composeRule.mainClock.advanceTimeBy(SettleMs)
        assertTrue("释放后设置卡片必须恢复完整原图", idle.sameAs(capture()))
    }

    @Test
    fun `lyric match result keeps its highlight inside the real card corners`() {
        val result = RankedEditableLyricMatch(
            EditableLyricMatchCandidate(
                "press-candidate", EditableLyricMatchSource.KUGOU,
                "Matched lyric title", "Matched lyric artist", lyrics = "[00:01.00]A lyric"
            ),
            score = 90,
            durationDeltaMs = 0L
        )
        setContent {
            LyricMatchResultsContent(
                query = "Fixture Song", onQueryChange = {}, results = listOf(result),
                isLoading = false, errorMessage = null, hasSearched = true,
                selectedSources = setOf(EditableLyricMatchSource.KUGOU),
                onSourceToggle = {}, onSearch = {}, onApply = {}, onDismiss = {}
            )
        }
        val card = composeRule.onNodeWithTag("lyrics-match-result-${result.candidate.id}")
            .assertIsDisplayed()
        val bounds = card.fetchSemanticsNode().boundsInRoot
        val insideX = bounds.width.toInt() - 8
        val insideY = bounds.height.toInt() / 2
        val idle = capture()

        card.performTouchInput { down(center) }
        composeRule.mainClock.advanceTimeBy(SettleMs)
        val pressed = capture()
        assertDarker(
            "实际歌词候选卡片必须绘制按压高亮",
            idle.pixel(bounds, insideX, insideY), pressed.pixel(bounds, insideX, insideY)
        )
        assertCornersUnchanged(idle, pressed, bounds)

        card.performTouchInput { cancel() }
        composeRule.mainClock.advanceTimeBy(SettleMs)
        assertTrue("取消后歌词候选卡片必须恢复完整原图", idle.sameAs(capture()))
    }

    private fun setContent(content: @Composable () -> Unit) {
        val indication = CleanPressIndication(mutableStateOf(Color.Black))
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            MaterialTheme(
                colorScheme = lightColorScheme(
                    onSurface = Color.Black,
                    surface = Backdrop,
                    background = Backdrop,
                    surfaceContainerLow = SurfaceColor
                )
            ) {
                CompositionLocalProvider(
                    LocalNeriDesign provides CleanDesignTokens,
                    LocalIndication provides indication,
                    LocalHasCustomBackground provides false
                ) {
                    hostView = LocalView.current
                    Box(Modifier.fillMaxSize().background(Backdrop)) { content() }
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(SettleMs)
    }

    private fun assertCornersUnchanged(idle: Bitmap, pressed: Bitmap, bounds: Rect) {
        val farX = bounds.width.toInt() - 1 - CornerProbePx
        val farY = bounds.height.toInt() - 1 - CornerProbePx
        for ((x, y) in listOf(
            CornerProbePx to CornerProbePx, farX to CornerProbePx,
            CornerProbePx to farY, farX to farY
        )) {
            assertEquals("常态圆角外必须露出背景 ($x, $y)", Backdrop.toArgb(), idle.pixel(bounds, x, y))
            assertEquals("按压高亮不得溢出实际圆角 ($x, $y)", idle.pixel(bounds, x, y), pressed.pixel(bounds, x, y))
        }
    }

    private fun assertDarker(message: String, idle: Int, pressed: Int) {
        assertTrue(message, android.graphics.Color.red(idle) - android.graphics.Color.red(pressed) >= 8)
    }

    private fun capture(): Bitmap = composeRule.runOnUiThread {
        Bitmap.createBitmap(hostView.width, hostView.height, Bitmap.Config.ARGB_8888).also { bitmap ->
            hostView.draw(Canvas(bitmap))
        }
    }

    private fun Bitmap.pixel(bounds: Rect, x: Int, y: Int): Int =
        getPixel(bounds.left.toInt() + x, bounds.top.toInt() + y)

    private companion object {
        const val GroupTag = "press-settings-group"
        const val CornerProbePx = 4
        const val SettleMs = 1_000L
        val Backdrop = Color(0xFFE6EFF4)
        val SurfaceColor = Color(0xFFFFFBF5)
    }
}
