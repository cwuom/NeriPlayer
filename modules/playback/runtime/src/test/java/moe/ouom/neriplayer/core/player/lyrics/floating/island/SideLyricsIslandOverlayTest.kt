package moe.ouom.neriplayer.core.player.lyrics.floating.island

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.core.player.lyrics.FloatingLyricsOverlayController
import moe.ouom.neriplayer.data.model.settings.lyrics.FloatingLyricsPreferences
import moe.ouom.neriplayer.data.model.settings.lyrics.FloatingLyricsSideIsland
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSettings
import org.robolectric.shadows.ShadowWindowManagerImpl
import java.time.Duration

@RunWith(AndroidJUnit4::class)
@Config(sdk = [29, 36], qualifiers = "w360dp-h800dp-xhdpi")
class SideLyricsIslandOverlayTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val controller = FloatingLyricsOverlayController()
    private val saved = mutableListOf<FloatingLyricsSideIsland>()
    private val screenWidth get() = app.resources.displayMetrics.widthPixels

    @Before
    fun setUp() {
        ShadowSettings.setCanDrawOverlays(true)
        controller.initialize(app)
        controller.setSideIslandChangeListener { saved += it }
    }

    @After
    fun tearDown() {
        controller.release()
        idle()
    }

    @Test
    fun `the island replaces the horizontal lyrics and gives way again`() {
        show(FloatingLyricsSideIsland(enabled = true))
        assertTrue(views().single() is SideLyricsIslandView)

        controller.updatePreferences(FloatingLyricsPreferences(enabled = true))
        idle()
        assertTrue(views().single() is LinearLayout)

        controller.updatePreferences(preferences(FloatingLyricsSideIsland(enabled = true)))
        idle()
        assertTrue(views().single() is SideLyricsIslandView)

        controller.updatePreferences(preferences(FloatingLyricsSideIsland(enabled = true)).copy(enabled = false))
        idle()
        assertTrue(views().isEmpty())
    }

    @Test
    fun `it hugs the saved edge and grows with the line`() {
        show(FloatingLyricsSideIsland(enabled = true, onRightEdge = false), lyric = "短句")
        val shortHeight = params().height
        assertEquals(Gravity.TOP or Gravity.LEFT, params().gravity)
        assertEquals(0, params().x)

        val top = params().y
        controller.updateContent("这一句歌词要长得多", null)
        idle()

        assertTrue(params().height > shortHeight)
        assertEquals(top, params().y)
    }

    @Test
    fun `pushing it into the edge leaves a thin line and a tap brings it back`() {
        show(FloatingLyricsSideIsland(enabled = true))
        val expandedWidth = params().width
        val expandedHeight = params().height

        drag(fromX = screenWidth - 40f, toX = screenWidth - 1f)

        assertTrue(saved.last().collapsed)
        assertTrue(saved.last().onRightEdge)
        assertEquals(0f, island().frame.expansion)
        assertEquals(0, params().x)
        assertTrue(params().width < expandedWidth)
        assertTrue(params().height < expandedHeight)

        tap(screenWidth - 10f)

        assertFalse(saved.last().collapsed)
        assertEquals(1f, island().frame.expansion)
        assertEquals(expandedWidth, params().width)
        assertEquals(expandedHeight, params().height)
    }

    @Test
    fun `dragging past the middle moves it to the other edge`() {
        show(FloatingLyricsSideIsland(enabled = true))
        val top = params().y

        drag(fromX = screenWidth - 40f, toX = 120f, deltaY = 90f)

        assertEquals(FloatingLyricsSideIsland(true, false, saved.last().positionY, false), saved.last())
        assertEquals(Gravity.TOP or Gravity.LEFT, params().gravity)
        assertEquals(0, params().x)
        assertTrue(params().y in top + 88..top + 92)
    }

    @Test
    fun `playback progress only redraws the island while it is open`() {
        show(FloatingLyricsSideIsland(enabled = true))
        val view = island()
        shadowOf(view).clearWasInvalidated()
        controller.updateLyricClock(1_000L, isPlaying = true, speed = 1f)
        assertTrue(shadowOf(view).wasInvalidated())

        drag(fromX = screenWidth - 40f, toX = screenWidth - 1f)
        shadowOf(view).clearWasInvalidated()
        controller.updateLyricClock(2_000L, isPlaying = true, speed = 1f)
        assertFalse(shadowOf(view).wasInvalidated())
    }

    @Test
    fun `a new line does not undo a collapse that is still being saved`() {
        show(FloatingLyricsSideIsland(enabled = true))
        drag(fromX = screenWidth - 40f, toX = screenWidth - 1f)

        controller.updateContent("下一句", null)
        idle()

        assertEquals(0f, island().frame.expansion)
        assertEquals("下一句", island().lyrics.text)
    }

    @Test
    fun `a line that arrives during a drag waits until the finger lifts`() {
        show(FloatingLyricsSideIsland(enabled = true), lyric = "拖动中")
        val view = island()
        view.dispatchTouchEvent(motion(MotionEvent.ACTION_DOWN, screenWidth - 40f, 400f))
        view.dispatchTouchEvent(motion(MotionEvent.ACTION_MOVE, screenWidth - 200f, 400f))
        controller.updateContent("新的一句", null)
        idle()
        assertEquals("拖动中", island().lyrics.text)
        assertEquals(160, params().x)

        view.dispatchTouchEvent(motion(MotionEvent.ACTION_UP, screenWidth - 200f, 400f))
        idle()
        assertEquals("新的一句", island().lyrics.text)
        assertEquals(0, params().x)
    }

    @Test
    fun `a gesture taken over by the system puts it back`() {
        show(FloatingLyricsSideIsland(enabled = true))
        val view = island()
        view.dispatchTouchEvent(motion(MotionEvent.ACTION_DOWN, screenWidth - 40f, 400f))
        view.dispatchTouchEvent(motion(MotionEvent.ACTION_MOVE, screenWidth - 140f, 400f))
        view.dispatchTouchEvent(motion(MotionEvent.ACTION_CANCEL, screenWidth - 140f, 400f))
        idle()

        assertEquals(0, params().x)
        assertEquals(1f, island().frame.expansion)
        assertTrue(saved.isEmpty())
    }

    @Test
    fun `an english line becomes an upright card and chinese goes back to a column`() {
        show(FloatingLyricsSideIsland(enabled = true))
        val columnWidth = params().width
        val columnHeight = params().height

        controller.updateContent("I keep on falling in love with you", null)
        idle()
        assertTrue(island().lyrics is CardLyrics)
        assertTrue(params().width > columnWidth)
        assertTrue(params().height < columnHeight)

        controller.updateContent("微微笑小时候的梦我知道", null)
        idle()
        assertTrue(island().lyrics is ColumnLyrics)
        assertEquals(columnWidth, params().width)
        assertEquals(columnHeight, params().height)
    }

    @Test
    fun `while the system has blur turned off the island stays opaque`() {
        show(FloatingLyricsSideIsland(enabled = true))
        controller.setSideIslandCoverColor(Color.rgb(224, 160, 60))
        idle()

        assertEquals(0xFF, Color.alpha(island().colors.body))
    }

    @Test
    fun `rotation keeps it on screen`() {
        show(FloatingLyricsSideIsland(enabled = true, positionY = 1f))

        app.onConfigurationChanged(Configuration(app.resources.configuration))
        idle()

        assertTrue(params().y + params().height <= app.resources.displayMetrics.heightPixels)
    }

    private fun preferences(island: FloatingLyricsSideIsland) =
        FloatingLyricsPreferences(enabled = true, sideIsland = island)

    private fun show(island: FloatingLyricsSideIsland, lyric: String = "微微笑小时候的梦我知道") {
        controller.updatePreferences(preferences(island))
        controller.updateContent(lyric, null)
        idle()
    }

    private fun drag(fromX: Float, toX: Float, deltaY: Float = 0f) {
        val view = island()
        view.dispatchTouchEvent(motion(MotionEvent.ACTION_DOWN, fromX, 400f))
        view.dispatchTouchEvent(motion(MotionEvent.ACTION_MOVE, (fromX + toX) / 2f, 400f + deltaY / 2f))
        view.dispatchTouchEvent(motion(MotionEvent.ACTION_MOVE, toX, 400f + deltaY))
        view.dispatchTouchEvent(motion(MotionEvent.ACTION_UP, toX, 400f + deltaY))
        idle()
    }

    private fun tap(x: Float) {
        val view = island()
        view.dispatchTouchEvent(motion(MotionEvent.ACTION_DOWN, x, 400f))
        view.dispatchTouchEvent(motion(MotionEvent.ACTION_UP, x, 400f))
        idle()
    }

    private fun views(): List<View> =
        Shadow.extract<ShadowWindowManagerImpl>(app.getSystemService(Context.WINDOW_SERVICE)).views

    private fun island(): SideLyricsIslandView = views().single() as SideLyricsIslandView

    private fun params(): WindowManager.LayoutParams = island().layoutParams as WindowManager.LayoutParams

    private fun motion(action: Int, x: Float, y: Float): MotionEvent {
        val now = SystemClock.uptimeMillis()
        return MotionEvent.obtain(now, now, action, x, y, 0)
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
    }
}
