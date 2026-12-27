package moe.ouom.neriplayer.ui.screen.tab.settings.component.floating

import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.Modifier
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeUp
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.performScrollTo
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
    @Config(qualifiers = "ar-ldrtl-w400dp-h800dp")
    fun `dragging and resizing follow the finger in RTL`() = checkHorizontalDrag(LayoutDirection.Rtl)

    @Test
    fun `dragging and resizing follow the finger in LTR`() = checkHorizontalDrag(LayoutDirection.Ltr)

    private fun checkHorizontalDrag(direction: LayoutDirection) {
        var draft = FloatingLyricsPreferences(maxWidthDp = 180f, positionX = 0.5f, positionY = 0.25f)
        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                MaterialTheme {
                    FloatingLyricsPositionEditor(draft, false, { draft = it }, {}, {}, {})
                }
            }
        }
        val handles = composeRule.onAllNodesWithContentDescription(
            context.getString(CoreCommonR.string.settings_floating_lyrics_editor_resize_handle)
        )
        fun edges() = handles.fetchSemanticsNodes().map { it.boundsInRoot.center.x }.sorted()
        val before = edges()
        val density = context.resources.displayMetrics.density
        val distance = 40f * density
        val screenWidth = composeRule.onAllNodes(isRoot()).fetchSemanticsNodes().maxOf { it.size.width }
        fun checkSavedPosition(edges: List<Float>) {
            val width = draft.maxWidthDp * density
            val left = (screenWidth - width) * draft.positionX
            assertEquals(left + width / 2, (edges.first() + edges.last()) / 2, 1f)
        }
        composeRule.onAllNodesWithText(context.getString(CoreCommonR.string.settings_floating_lyrics_preview_line))
            .onFirst().performTouchInput { swipe(center, center + Offset(distance, 0f)) }
        val moved = edges()
        assertTrue(moved.first() > before.first())
        assertTrue(draft.positionX > 0.5f)
        checkSavedPosition(moved)
        val movedX = draft.positionX

        val right = handles.fetchSemanticsNodes().indexOfFirst { it.boundsInRoot.center.x == moved.last() }
        handles[right].performTouchInput { swipe(center, center + Offset(distance, 0f)) }
        val wider = edges()
        assertTrue(wider.last() > moved.last())
        assertEquals(moved.first(), wider.first(), 1f)
        assertTrue(draft.positionX > movedX)
        checkSavedPosition(wider)
        val widerX = draft.positionX
        handles[1 - right].performTouchInput { swipe(center, center - Offset(distance, 0f)) }
        val both = edges()
        assertTrue(both.first() < wider.first())
        assertEquals(wider.last(), both.last(), 1f)
        assertTrue(draft.positionX < widerX)
        checkSavedPosition(both)
    }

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
    fun `dragging back from a boundary moves right away`() {
        // 范围 600，从 590 先往外拖 100，再往回拖 20：应立即回到 580
        val atEdge = accumulateEditorDrag(590f, 100f, 600f)
        assertEquals(600f, atEdge)
        assertEquals(580f, accumulateEditorDrag(atEdge, -20f, 600f))
        assertEquals(0f, accumulateEditorDrag(10f, -50f, 600f))
    }

    @Test
    fun `resize reports only the delta it could apply`() {
        assertEquals(500f, resolveEditorResize(100f, 400f, 5000f, false, 80f, 1200f, 1000f).appliedDeltaPx)
        assertEquals(320f, resolveEditorResize(100f, 400f, 1000f, true, 80f, 1200f, 1000f).appliedDeltaPx)
    }

    @Test
    fun `handles move back on screen when the block touches an edge`() {
        assertEquals(EditorHandleShift(0f, 0f), resolveEditorHandleShift(300f, 400f, 28f, 1000f))
        assertEquals(EditorHandleShift(28f, -28f), resolveEditorHandleShift(0f, 1000f, 28f, 1000f))
        assertEquals(EditorHandleShift(0f, -28f), resolveEditorHandleShift(600f, 400f, 28f, 1000f))
        assertEquals(EditorHandleShift(18f, 0f), resolveEditorHandleShift(10f, 400f, 28f, 1000f))
    }

    @Test
    fun `both resize handles stay on screen when the block fills the width`() {
        composeRule.setContent {
            MaterialTheme {
                FloatingLyricsPositionEditor(
                    preferences = FloatingLyricsPreferences(maxWidthDp = 420f),
                    landscape = false,
                    onChange = {},
                    onCancel = {},
                    onDone = {},
                    onOverlayHiddenChange = {}
                )
            }
        }
        val root = composeRule.onAllNodes(isRoot()).fetchSemanticsNodes().maxBy { it.size.width }
        val handles = composeRule.onAllNodesWithContentDescription(
            context.getString(CoreCommonR.string.settings_floating_lyrics_editor_resize_handle)
        ).fetchSemanticsNodes().sortedBy { it.boundsInRoot.left }
        assertEquals(2, handles.size)
        assertTrue(handles.first().boundsInRoot.left >= 0f)
        assertTrue(handles.last().boundsInRoot.right <= root.size.width.toFloat())
    }

    @Test
    fun `editor draws the saved width in overlay pixels regardless of the in-app ui scale`() {
        val appDensity = context.resources.displayMetrics.density
        composeRule.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density * 1.2f, base.fontScale)) {
                MaterialTheme {
                    FloatingLyricsPositionEditor(
                        // 居中放置，避免手柄贴边内移影响间距测量
                        preferences = FloatingLyricsPreferences(maxWidthDp = 300f, positionX = 0.5f),
                        landscape = false,
                        onChange = {},
                        onCancel = {},
                        onDone = {},
                        onOverlayHiddenChange = {}
                    )
                }
            }
        }
        val handles = composeRule.onAllNodesWithContentDescription(
            context.getString(CoreCommonR.string.settings_floating_lyrics_editor_resize_handle)
        ).fetchSemanticsNodes()
        assertEquals(2, handles.size)
        val gap = handles[1].boundsInRoot.left - handles[0].boundsInRoot.right
        assertEquals(300f * appDensity, gap, 1f)
    }

    @Test
    @Config(qualifiers = "de-rDE-w360dp-h260dp-mdpi")
    fun `done can be reached in a shallow window with long labels`() {
        var done = 0
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale = 1.3f)) {
                MaterialTheme {
                    FloatingLyricsPositionEditor(
                        preferences = FloatingLyricsPreferences(),
                        landscape = true,
                        onChange = {},
                        onCancel = {},
                        onDone = { done++ },
                        onOverlayHiddenChange = {}
                    )
                }
            }
        }
        composeRule.onNodeWithText(context.getString(CoreCommonR.string.action_done)).performScrollTo().performClick()
        composeRule.runOnIdle { assertEquals(1, done) }
    }

    @Test
    fun `live editor stays open when the settings layout swaps branches`() {
        val split = androidx.compose.runtime.mutableStateOf(false)
        composeRule.setContent {
            MaterialTheme {
                if (split.value) {
                    Row { FloatingLyricsPositionPage(FloatingLyricsPreferences(), {}) }
                } else {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        FloatingLyricsPositionPage(FloatingLyricsPreferences(), {})
                    }
                }
            }
        }
        // 英文里方向分段按钮也叫 Landscape，实景调整按钮在它上面
        composeRule.onAllNodesWithText(context.getString(CoreCommonR.string.settings_floating_lyrics_live_adjust_landscape))
            .onFirst()
            .performClick()
        val done = context.getString(CoreCommonR.string.action_done)
        composeRule.onNodeWithText(done).assertExists()

        // 模拟平板转屏后单栏切到分栏，页面在另一棵组合树里重建
        composeRule.runOnIdle { split.value = true }
        composeRule.onNodeWithText(done).assertExists()
    }

    @Test
    fun `live editor keeps its unsaved draft when the settings layout swaps branches`() {
        val split = androidx.compose.runtime.mutableStateOf(false)
        val saved = mutableListOf<FloatingLyricsPreferences>()
        val initial = FloatingLyricsPreferences(positionX = 0.1f)
        composeRule.setContent {
            MaterialTheme {
                if (split.value) {
                    Row { FloatingLyricsPositionPage(initial, { saved += it }) }
                } else {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        FloatingLyricsPositionPage(initial, { saved += it })
                    }
                }
            }
        }
        // 英文里方向分段按钮也叫 Portrait、对齐也有 Center，按位置和所在弹窗区分
        composeRule.onAllNodesWithText(context.getString(CoreCommonR.string.settings_floating_lyrics_live_adjust_portrait))
            .onFirst()
            .performClick()
        composeRule.onNode(
            hasText(context.getString(CoreCommonR.string.settings_floating_lyrics_editor_center)) and hasAnyAncestor(isDialog())
        ).performClick()
        composeRule.runOnIdle { split.value = true }
        composeRule.onNodeWithText(context.getString(CoreCommonR.string.action_done)).performClick()
        composeRule.runOnIdle { assertEquals(0.5f, saved.last().positionX) }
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
