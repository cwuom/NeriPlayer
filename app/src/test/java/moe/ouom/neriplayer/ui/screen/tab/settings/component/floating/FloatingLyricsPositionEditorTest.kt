package moe.ouom.neriplayer.ui.screen.tab.settings.component.floating

import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.activity.ComponentActivity
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.lyrics.FloatingLyricsPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "en-w400dp-h800dp")
class FloatingLyricsPositionEditorTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val geometry = EditorGeometry(
        screenWidthPx = 1000f,
        screenHeightPx = 2000f,
        blockWidthPx = 400f,
        blockHeightPx = 200f
    )

    @Test
    fun `moving clamps to the screen and maps to overlay fractions`() {
        val move = resolveEditorMove(rawLeftPx = -50f, rawTopPx = 900f, geometry = geometry, snapDistancePx = 10f)
        assertEquals(0f, move.fractionX)
        assertEquals(0.5f, move.fractionY)
        assertFalse(move.snappedToCenter)

        val bottomRight = resolveEditorMove(5000f, 5000f, geometry, 10f)
        assertEquals(1f, bottomRight.fractionX)
        assertEquals(1f, bottomRight.fractionY)
    }

    @Test
    fun `center snap holds near the middle and releases past the threshold`() {
        // rangeX = 600，中线在 300
        assertTrue(resolveEditorMove(308f, 0f, geometry, 10f).snappedToCenter)
        assertEquals(0.5f, resolveEditorMove(308f, 0f, geometry, 10f).fractionX)
        val released = resolveEditorMove(330f, 0f, geometry, 10f)
        assertFalse(released.snappedToCenter)
        assertEquals(330f / 600f, released.fractionX)
    }

    @Test
    fun `resizing keeps the opposite edge fixed and respects limits`() {
        val grow = resolveEditorResize(
            startLeftPx = 100f, startWidthPx = 400f, deltaPx = 200f, fromStartEdge = false,
            minWidthPx = 80f, maxWidthPx = 1200f, screenWidthPx = 1000f
        )
        assertEquals(600f, grow.widthPx)
        assertEquals(100f / 400f, grow.fractionX)

        val pastScreen = resolveEditorResize(100f, 400f, 5000f, false, 80f, 1200f, 1000f)
        assertEquals(900f, pastScreen.widthPx)

        // 拖左手柄：右边缘 500 保持不动
        val shrinkFromLeft = resolveEditorResize(100f, 400f, 300f, true, 80f, 1200f, 1000f)
        assertEquals(100f, shrinkFromLeft.widthPx)
        assertEquals(400f / 900f, shrinkFromLeft.fractionX)

        val tooSmall = resolveEditorResize(100f, 400f, 1000f, true, 80f, 1200f, 1000f)
        assertEquals(80f, tooSmall.widthPx)
    }

    @Test
    fun `only tap through on android 12 and later caps the opacity`() {
        val locked = FloatingLyricsPreferences(longPressDragEnabled = false)
        assertTrue(locked.isOpacityCappedByClickThrough(Build.VERSION_CODES.S))
        assertFalse(locked.isOpacityCappedByClickThrough(Build.VERSION_CODES.R))
        assertFalse(locked.copy(clickThroughEnabled = false).isOpacityCappedByClickThrough(Build.VERSION_CODES.S))
        assertFalse(FloatingLyricsPreferences().isOpacityCappedByClickThrough(Build.VERSION_CODES.S))
    }

    @Test
    fun `dragging in the editor previews live and only saves on done`() {
        val previews = mutableListOf<FloatingLyricsPreferences>()
        var done = false
        val initial = FloatingLyricsPreferences()
        composeRule.setContent {
            MaterialTheme {
                FloatingLyricsPositionEditor(
                    preferences = initial,
                    landscape = false,
                    onChange = { previews += it },
                    onCancel = {},
                    onDone = { done = true }
                )
            }
        }
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT,
            composeRule.activity.requestedOrientation
        )
        composeRule.onAllNodesWithText(context.getString(CoreCommonR.string.settings_floating_lyrics_preview_line))
            .onFirst()
            .performTouchInput { swipeUp() }
        composeRule.runOnIdle {
            assertTrue(previews.isNotEmpty())
            assertTrue(previews.last().positionY < initial.positionY)
            assertEquals(initial.landscapePositionY, previews.last().landscapePositionY)
            assertFalse(done)
        }
        composeRule.onNodeWithText(context.getString(CoreCommonR.string.action_done)).performClick()
        composeRule.runOnIdle { assertTrue(done) }
    }

    @Test
    fun `the real overlay stays hidden while the editor is open`() {
        val hiddenStates = mutableListOf<Boolean>()
        val open = androidx.compose.runtime.mutableStateOf(true)
        composeRule.setContent {
            MaterialTheme {
                if (open.value) {
                    FloatingLyricsPositionEditor(
                        preferences = FloatingLyricsPreferences(),
                        landscape = false,
                        onChange = {},
                        onCancel = {},
                        onDone = {},
                        onOverlayHiddenChange = { hiddenStates += it }
                    )
                }
            }
        }
        composeRule.runOnIdle {
            assertEquals(listOf(true), hiddenStates)
            open.value = false
        }
        composeRule.runOnIdle { assertEquals(listOf(true, false), hiddenStates) }
    }

    @Test
    fun `center button moves only the edited orientation`() {
        val previews = mutableListOf<FloatingLyricsPreferences>()
        val initial = FloatingLyricsPreferences(positionX = 0.1f, landscapePositionX = 0.2f)
        composeRule.setContent {
            MaterialTheme {
                FloatingLyricsPositionEditor(
                    preferences = initial,
                    landscape = true,
                    onChange = { previews += it },
                    onCancel = {},
                    onDone = {}
                )
            }
        }
        composeRule.onNodeWithText(context.getString(CoreCommonR.string.settings_floating_lyrics_editor_center))
            .performClick()
        composeRule.runOnIdle {
            assertEquals(0.5f, previews.last().landscapePositionX)
            assertEquals(0.1f, previews.last().positionX)
            assertNotEquals(ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT, composeRule.activity.requestedOrientation)
        }
    }
}
