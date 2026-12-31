package moe.ouom.neriplayer.core.player.lyrics

import moe.ouom.neriplayer.core.player.lyrics.floating.FloatingLyricsContent
import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.model.settings.lyrics.FLOATING_LYRICS_ALIGNMENT_LEFT
import moe.ouom.neriplayer.data.model.settings.lyrics.FLOATING_LYRICS_ALIGNMENT_RIGHT
import moe.ouom.neriplayer.data.model.settings.lyrics.FloatingLyricsPreferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadow.api.Shadow
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSettings
import org.robolectric.shadows.ShadowWindowManagerImpl
import java.time.Duration

@RunWith(AndroidJUnit4::class)
class FloatingLyricsOverlayManagerTest {
    private val overlay = FloatingLyricsOverlayController()

    @Test
    @Config(sdk = [29, 36])
    fun `sentence count changes immediately and previews clear at song end`() {
        val preferences = FloatingLyricsPreferences(enabled = true, sentenceCount = 3, revealAnimationEnabled = false)
        overlay.updatePreferences(preferences)
        overlay.updateContent(
            FloatingLyricsContent(
                lyric = "current", translation = "译文", nextLyric = "next", secondNextLyric = "last"
            )
        )
        idle()
        val root = overlayRoot()
        assertEquals(listOf(View.VISIBLE, View.VISIBLE, View.VISIBLE, View.VISIBLE),
            (0 until root.childCount).map { root.getChildAt(it).visibility })
        overlay.updatePreferences(preferences.copy(sentenceCount = 1))
        assertEquals(listOf(View.VISIBLE, View.VISIBLE, View.GONE, View.GONE),
            (0 until root.childCount).map { root.getChildAt(it).visibility })
        overlay.updatePreferences(preferences.copy(sentenceCount = 2))
        assertEquals(View.VISIBLE, root.getChildAt(2).visibility)
        assertEquals(View.GONE, root.getChildAt(3).visibility)
        overlay.updateContent(
            FloatingLyricsContent(lyric = "last")
        )
        idle()
        assertEquals(View.GONE, root.getChildAt(1).visibility)
        assertEquals(View.GONE, root.getChildAt(2).visibility)
        overlay.updateContent(null, null)
        idle()
        assertTrue(overlayViews().isEmpty())
    }

    @Test
    @Config(sdk = [29, 36])
    fun `requested width is bounded by the current screen`() {
        overlay.updatePreferences(FloatingLyricsPreferences(
            enabled = true, maxWidthDp = 420f, landscapeMaxWidthDp = 1200f,
            longLineMode = "wrap", sentenceCount = 3
        ))
        overlay.updateContent("current", null)
        idle()
        val screenWidth = app.resources.displayMetrics.widthPixels
        assertTrue(overlayParams().width in 1..screenWidth)
    }

    @Test
    @Config(sdk = [29, 36])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `line spacing immediately changes visible row gaps without changing their text heights`() {
        val preferences = FloatingLyricsPreferences(enabled = true, sentenceCount = 3, revealAnimationEnabled = false)
        overlay.updatePreferences(preferences)
        overlay.updateContent(FloatingLyricsContent(
            lyric = "current", translation = "译文", nextLyric = "next", secondNextLyric = "last"
        ))
        idle()
        val root = overlayRoot()
        val defaultHeight = root.minimumHeight
        val lyric = root.getChildAt(0) as AnimatedOutlinedLyricTextView
        val defaultLyricHeight = lyric.preferredMeasuredHeightPx()

        overlay.updatePreferences(preferences.copy(lineSpacingScale = 2f))
        assertTrue(root.minimumHeight > defaultHeight)
        assertEquals(defaultLyricHeight, lyric.preferredMeasuredHeightPx())

        overlay.updatePreferences(preferences.copy(lineSpacingScale = 0.5f))
        assertTrue(root.minimumHeight < defaultHeight)
        assertEquals(defaultLyricHeight, lyric.preferredMeasuredHeightPx())

        overlay.updatePreferences(preferences)
        assertEquals(defaultHeight, root.minimumHeight)
    }
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val windowShadow: ShadowWindowManagerImpl
        get() = Shadow.extract(app.getSystemService(Context.WINDOW_SERVICE))

    @Before
    fun setUp() {
        ShadowSettings.setCanDrawOverlays(true)
        overlay.initialize(app)
    }

    @After
    fun tearDown() {
        overlay.release()
        overlay.updatePreferences(FloatingLyricsPreferences())
        overlay.updateContent(null, null)
        idle()
    }

    @Test
    fun `facade reads the current overlay permission`() {
        ShadowSettings.setCanDrawOverlays(false)
        assertFalse(FloatingLyricsOverlayManager.hasOverlayPermission(app))
        ShadowSettings.setCanDrawOverlays(true)
        assertTrue(FloatingLyricsOverlayManager.hasOverlayPermission(app))
    }

    @Test
    fun `overlay appears only once an enabled overlay has a lyric line`() {
        overlay.updatePreferences(FloatingLyricsPreferences(enabled = true))
        assertTrue(overlayViews().isEmpty())

        overlay.updateContent("   ", "translation")
        idle()
        assertTrue(overlayViews().isEmpty())

        overlay.updateContent("  First line  ", null)
        overlay.updateContent("Second line", "  ")
        idle()

        val root = overlayRoot()
        assertEquals(4, root.childCount)
        assertEquals(View.GONE, root.getChildAt(1).visibility)
        assertEquals(1, overlayViews().size)
    }

    @Test
    fun `translation preference applies from the next lyric line`() {
        showOverlay(FloatingLyricsPreferences(enabled = true), translation = "Translated")
        assertEquals(View.VISIBLE, overlayRoot().getChildAt(1).visibility)

        overlay.updatePreferences(
            FloatingLyricsPreferences(
                enabled = true,
                showTranslation = false,
                revealAnimationEnabled = false,
                alignment = FLOATING_LYRICS_ALIGNMENT_LEFT
            )
        )
        idle()
        assertEquals(View.VISIBLE, overlayRoot().getChildAt(1).visibility)
        overlay.updateContent("Next line", "Next translation")
        idle()
        assertEquals(View.GONE, overlayRoot().getChildAt(1).visibility)

        overlay.updatePreferences(
            FloatingLyricsPreferences(enabled = true, alignment = FLOATING_LYRICS_ALIGNMENT_RIGHT, maxWidthDp = 260f)
        )
        overlay.updateContent("Third line", "Third translation")
        idle()
        assertEquals(View.VISIBLE, overlayRoot().getChildAt(1).visibility)
    }

    @Test
    fun `lyric line pending while preferences change is still shown`() {
        overlay.updateContent("Pending line", null)
        overlay.updatePreferences(FloatingLyricsPreferences(enabled = true))
        idle()

        assertEquals(1, overlayViews().size)
    }

    @Test
    fun `overlay requires permission and an enabled preference`() {
        ShadowSettings.setCanDrawOverlays(false)
        showOverlay(FloatingLyricsPreferences(enabled = true))
        assertTrue(overlayViews().isEmpty())
        assertFalse(overlay.hasOverlayPermission(app))

        ShadowSettings.setCanDrawOverlays(true)
        overlay.updatePreferences(FloatingLyricsPreferences(enabled = true))
        assertEquals(1, overlayViews().size)

        overlay.updatePreferences(FloatingLyricsPreferences(enabled = false))
        assertTrue(overlayViews().isEmpty())
    }

    @Test
    fun `hide in app removes the overlay while an activity is started`() {
        showOverlay(FloatingLyricsPreferences(enabled = true, hideInApp = true))
        assertEquals(1, overlayViews().size)

        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        assertTrue(overlayViews().isEmpty())

        controller.pause().stop()
        idle()
        assertEquals(1, overlayViews().size)
        controller.destroy()
    }

    @Test
    fun `hide on pause keeps the overlay window hidden until playback resumes`() {
        overlay.updatePreferences(FloatingLyricsPreferences(enabled = true, hideOnPause = true))
        overlay.updatePlaybackState(true)
        overlay.updateContent("Line", null)
        idle()
        val root = overlayRoot()
        assertEquals(View.VISIBLE, root.visibility)

        overlay.updatePlaybackState(false)
        idle()
        assertSame(root, overlayRoot())
        assertEquals(View.INVISIBLE, root.visibility)
        assertTrue(overlayParams().flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)

        overlay.updateContent("Next line", null)
        idle()
        assertSame(root, overlayRoot())
        assertEquals(View.INVISIBLE, root.visibility)

        overlay.updatePlaybackState(true)
        idle()
        assertSame(root, overlayRoot())
        assertEquals(View.VISIBLE, root.visibility)
        assertEquals(0, overlayParams().flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
    }

    @Test
    fun `paused hidden overlay is not created before playback starts`() {
        overlay.updatePreferences(FloatingLyricsPreferences(enabled = true, hideOnPause = true))
        overlay.updateContent("Line", null)
        idle()
        assertTrue(overlayViews().isEmpty())

        overlay.updatePlaybackState(true)
        idle()
        assertEquals(View.VISIBLE, overlayRoot().visibility)
    }

    @Test
    fun `buffering keeps the overlay visible until playback actually pauses`() {
        overlay.updatePreferences(FloatingLyricsPreferences(enabled = true, hideOnPause = true))
        overlay.updatePlaybackState(true)
        overlay.updateContent("Line", null)
        idle()
        val root = overlayRoot()
        assertEquals(View.VISIBLE, root.visibility)

        overlay.updatePlaybackState(isPlaying = false, paused = false)
        idle()
        assertSame(root, overlayRoot())
        assertEquals(View.VISIBLE, root.visibility)

        overlay.updatePlaybackState(isPlaying = false, paused = true)
        idle()
        assertSame(root, overlayRoot())
        assertEquals(View.INVISIBLE, root.visibility)
    }

    @Test
    fun `hide on pause keeps the hidden overlay across app foreground changes until playback resumes`() {
        val preferences = FloatingLyricsPreferences(enabled = true, hideOnPause = true, hideInApp = true)
        overlay.updatePreferences(preferences)
        overlay.updatePlaybackState(true)
        overlay.updateContent("Line", null)
        idle()
        val root = overlayRoot()

        overlay.updatePlaybackState(false)
        idle()
        assertSame(root, overlayRoot())
        assertEquals(View.INVISIBLE, root.visibility)

        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        idle()
        assertSame(root, overlayRoot())
        assertEquals(View.INVISIBLE, root.visibility)

        activity.pause().stop()
        idle()
        assertSame(root, overlayRoot())
        assertEquals(View.INVISIBLE, root.visibility)

        overlay.updatePlaybackState(true)
        idle()
        assertSame(root, overlayRoot())
        assertEquals(View.VISIBLE, root.visibility)

        overlay.updatePlaybackState(false)
        idle()
        ShadowSettings.setCanDrawOverlays(false)
        overlay.updatePreferences(preferences)
        assertTrue(overlayViews().isEmpty())
        ShadowSettings.setCanDrawOverlays(true)
        activity.destroy()
    }

    @Test
    fun `paused hidden overlay is removed when disabled or content clears`() {
        overlay.updatePreferences(FloatingLyricsPreferences(enabled = true, hideOnPause = true))
        overlay.updatePlaybackState(true)
        overlay.updateContent("Line", null)
        idle()
        overlay.updatePlaybackState(false)
        idle()
        assertEquals(View.INVISIBLE, overlayRoot().visibility)

        overlay.updatePreferences(FloatingLyricsPreferences(enabled = false, hideOnPause = true))
        assertTrue(overlayViews().isEmpty())

        overlay.updatePreferences(FloatingLyricsPreferences(enabled = true, hideOnPause = true))
        overlay.updatePlaybackState(true)
        overlay.updateContent("Line", null)
        idle()
        overlay.updatePlaybackState(false)
        idle()
        overlay.updateContent(null, null)
        idle()
        assertTrue(overlayViews().isEmpty())
    }

    @Test
    fun `hide on pause is off by default so pausing keeps the overlay visible`() {
        overlay.updatePreferences(FloatingLyricsPreferences(enabled = true))
        overlay.updatePlaybackState(true)
        overlay.updateContent("Line", null)
        idle()
        overlay.updatePlaybackState(false)
        idle()
        assertEquals(View.VISIBLE, overlayRoot().visibility)
    }

    @Test
    fun `disabling long press drag makes the overlay untouchable`() {
        showOverlay(FloatingLyricsPreferences(enabled = true))
        assertEquals(0, overlayParams().flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        assertTrue(overlayRoot().isLongClickable)

        overlay.updatePreferences(
            FloatingLyricsPreferences(enabled = true, longPressDragEnabled = false)
        )
        idle()

        assertTrue(overlayParams().flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)
        assertFalse(overlayRoot().isLongClickable)
    }

    @Test
    fun `temporarily hiding removes the overlay and showing it again restores it`() {
        showOverlay(FloatingLyricsPreferences(enabled = true))
        assertEquals(1, overlayViews().size)

        overlay.setTemporarilyHidden(true)
        idle()
        assertTrue(overlayViews().isEmpty())

        // 隐藏期间改位置也不能把悬浮窗重新顶出来
        overlay.updatePreferences(FloatingLyricsPreferences(enabled = true, positionY = 0.2f))
        idle()
        assertTrue(overlayViews().isEmpty())

        overlay.setTemporarilyHidden(false)
        idle()
        assertEquals(1, overlayViews().size)
    }

    @Test
    fun `turning click through off keeps a locked overlay touchable so it can stay fully opaque`() {
        showOverlay(
            FloatingLyricsPreferences(enabled = true, longPressDragEnabled = false, clickThroughEnabled = false)
        )
        // 系统只对带 FLAG_NOT_TOUCHABLE 的悬浮窗限制 80% 不透明度
        assertEquals(0, overlayParams().flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        assertFalse(overlayRoot().isLongClickable)
        assertEquals(1f, overlayParams().alpha)
    }

    @Test
    fun `long press drag moves the overlay and reports the normalized position`() {
        val reported = mutableListOf<Triple<Float, Float, Boolean>>()
        overlay.setPositionChangeListener { x, y, landscape ->
            reported += Triple(x, y, landscape)
        }
        showOverlay(FloatingLyricsPreferences(enabled = true, maxWidthDp = 120f, positionX = 0f, positionY = 0.5f))
        val root = overlayRoot()
        val startY = overlayParams().y

        root.dispatchTouchEvent(motion(MotionEvent.ACTION_DOWN, 10f, 10f))
        shadowOf(Looper.getMainLooper()).idleFor(
            Duration.ofMillis(ViewConfiguration.getLongPressTimeout() + 20L)
        )
        root.dispatchTouchEvent(motion(MotionEvent.ACTION_MOVE, 50f, 40f))
        root.dispatchTouchEvent(motion(MotionEvent.ACTION_UP, 50f, 40f))
        idle()

        assertEquals(40, overlayParams().x)
        assertEquals(startY + 30, overlayParams().y)
        val position = reported.single()
        assertTrue(position.first in 0f..1f && position.first > 0f)
        assertTrue(position.second in 0f..1f)
        assertFalse(position.third)
    }

    @Test
    fun `configuration changes keep the overlay inside the screen`() {
        showOverlay(FloatingLyricsPreferences(enabled = true, positionX = 1f, positionY = 1f))

        app.onConfigurationChanged(Configuration(app.resources.configuration))
        idle()

        val params = overlayParams()
        val screen = app.resources.displayMetrics
        assertTrue(params.x in 0..screen.widthPixels)
        assertTrue(params.y <= screen.heightPixels)
    }

    @Test
    fun `release removes the overlay and stops reacting to updates`() {
        showOverlay(FloatingLyricsPreferences(enabled = true))
        overlay.updatePlaybackState(true)
        overlay.updatePlaybackState(true)
        idle()
        assertEquals(1, overlayViews().size)

        overlay.release()
        overlay.release()
        overlay.updateContent("Another line", null)
        idle()

        assertTrue(overlayViews().isEmpty())
        app.onConfigurationChanged(Configuration(app.resources.configuration))
        idle()
        assertTrue(overlayViews().isEmpty())
    }

    @Test
    fun `overlay text resolution keeps translations only when requested and present`() {
        val shown = resolveFloatingLyricsOverlayText(FloatingLyricsPreferences(), "Line", "Translated")
        assertTrue(shown.showTranslation)
        assertEquals("Translated", shown.translation)
        assertEquals(
            AnimatedOutlinedLyricTextView.resolveRevealDurationMs("Translated"),
            shown.revealDurationMs
        )

        val blank = resolveFloatingLyricsOverlayText(FloatingLyricsPreferences(), null, " ")
        assertFalse(blank.showTranslation)
        assertEquals("", blank.lyric)
        assertEquals("", blank.translation)

        val hidden = resolveFloatingLyricsOverlayText(
            FloatingLyricsPreferences(showTranslation = false, revealAnimationEnabled = false),
            "Line",
            "Translated"
        )
        assertFalse(hidden.showTranslation)
        assertNull(hidden.revealDurationMs)
        assertFalse(hidden.revealAnimationEnabled)
    }

    private fun showOverlay(preferences: FloatingLyricsPreferences, translation: String? = null) {
        overlay.updatePreferences(preferences)
        overlay.updateContent("Line", translation)
        idle()
    }

    private fun overlayViews(): List<LinearLayout> = windowShadow.views.filterIsInstance<LinearLayout>()

    private fun overlayRoot(): LinearLayout = overlayViews().single()

    private fun overlayParams(): WindowManager.LayoutParams =
        overlayRoot().layoutParams as WindowManager.LayoutParams

    private fun motion(action: Int, x: Float, y: Float): MotionEvent {
        val now = SystemClock.uptimeMillis()
        return MotionEvent.obtain(now, now, action, x, y, 0)
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
    }
}
