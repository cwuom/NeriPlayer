package moe.ouom.neriplayer.ui.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h640dp-mdpi")
class CleanPressMaskTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var hostView: View

    @Test
    fun `rounded surface keeps its highlight at the clipped edge until release`() {
        assertPressMask(
            shape = RoundedCornerShape(48.dp),
            cornerProbe = 8 to 8,
            cancel = false
        )
    }

    @Test
    fun `circular surface keeps its highlight at the clipped edge until cancel`() {
        assertPressMask(
            shape = CircleShape,
            cornerProbe = 20 to 20,
            cancel = true
        )
    }

    @Test
    fun `transparent row highlights its empty space continuously to the rounded group edge`() {
        assertPressMask(
            shape = RoundedCornerShape(48.dp),
            contentSize = 60.dp,
            cornerProbe = 8 to 8,
            cancel = false
        )
    }

    private fun assertPressMask(
        shape: Shape,
        cornerProbe: Pair<Int, Int>,
        cancel: Boolean,
        contentSize: Dp = TargetSize
    ) {
        val interactions = MutableInteractionSource()
        val indication = CleanPressIndication(mutableStateOf(Color.Black))
        val press = PressInteraction.Press(Offset(TargetSizePx / 2f, TargetSizePx / 2f))
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            hostView = LocalView.current
            Box(
                Modifier.size(HostSize).background(Backdrop),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    Modifier.size(TargetSize)
                        .clip(shape)
                        .background(SurfaceColor)
                        .clickable(interactionSource = interactions, indication = indication) {},
                    contentAlignment = Alignment.Center
                ) {
                    Box(Modifier.size(contentSize).background(Color.Red))
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(SettleMs)
        val idle = capture()
        val (probeX, probeY) = cornerProbe
        val probes = listOf(
            probeX to probeY,
            TargetSizePx - 1 - probeX to probeY,
            probeX to TargetSizePx - 1 - probeY,
            TargetSizePx - 1 - probeX to TargetSizePx - 1 - probeY
        )
        for ((x, y) in probes) {
            assertEquals("按压前形状外必须露出背景 ($x, $y)", Backdrop.toArgb(), idle.targetPixel(x, y))
        }

        composeRule.runOnIdle { assertTrue(interactions.tryEmit(press)) }
        composeRule.mainClock.advanceTimeBy(SettleMs)
        val pressed = capture()
        val center = TargetSizePx / 2
        val idleCenter = idle.targetPixel(center, center)
        val pressedCenter = pressed.targetPixel(center, center)
        assertTrue(
            "真实内容必须保留按压高亮",
            android.graphics.Color.red(idleCenter) - android.graphics.Color.red(pressedCenter) >= 8
        )
        assertEquals("按压内容应保持不透明", 255, android.graphics.Color.alpha(pressedCenter))
        for ((x, y) in probes) {
            assertEquals("外部裁剪必须限制高亮轮廓 ($x, $y)", idle.targetPixel(x, y), pressed.targetPixel(x, y))
        }
        val pressedEdge = pressed.targetPixel(1, center)
        assertTrue(
            "高亮必须贴合原轮廓, 不能随内容内收留下白缝",
            android.graphics.Color.red(SurfaceColor.toArgb()) - android.graphics.Color.red(pressedEdge) >= 8
        )
        if (contentSize < TargetSize) {
            assertEquals(
                "透明 row 的空白和 group 边缘必须连续高亮",
                pressed.targetPixel(40, center),
                pressedEdge
            )
        }

        composeRule.runOnIdle {
            val end = if (cancel) PressInteraction.Cancel(press) else PressInteraction.Release(press)
            assertTrue(interactions.tryEmit(end))
        }
        composeRule.mainClock.advanceTimeBy(SettleMs)
        assertTrue("结束按压后完整画面必须恢复", idle.sameAs(capture()))
    }

    private fun capture(): Bitmap = composeRule.runOnUiThread {
        Bitmap.createBitmap(hostView.width, hostView.height, Bitmap.Config.ARGB_8888).also { bitmap ->
            hostView.draw(Canvas(bitmap))
        }
    }

    private fun Bitmap.targetPixel(x: Int, y: Int): Int = getPixel(TargetInsetPx + x, TargetInsetPx + y)

    private companion object {
        val HostSize = 240.dp
        val TargetSize = 200.dp
        val Backdrop = Color(0xFFE6EFF4)
        val SurfaceColor = Color(0xFFFFFBF5)
        const val TargetInsetPx = 20
        const val TargetSizePx = 200
        const val SettleMs = 1_000L
    }
}
