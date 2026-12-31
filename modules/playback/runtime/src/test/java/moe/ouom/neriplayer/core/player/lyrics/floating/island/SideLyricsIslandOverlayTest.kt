package moe.ouom.neriplayer.core.player.lyrics.floating.island

import android.app.Activity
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
import moe.ouom.neriplayer.core.player.lyrics.floating.FloatingLyricsContent
import moe.ouom.neriplayer.core.player.lyrics.floating.FloatingLyricsContentSource
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.settings.lyrics.FloatingLyricsPreferences
import moe.ouom.neriplayer.data.model.settings.lyrics.FloatingLyricsSideIsland
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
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
    fun `a break folds the island into a line and the next lyric opens it again`() {
        show(FloatingLyricsSideIsland(enabled = true))

        controller.updateContent(FloatingLyricsContent(songKey = "song", silenceMs = 12_000L))
        idle()
        assertEquals(0f, island().frame.expansion)
        assertTrue("folding on its own is not the user's choice", saved.isEmpty())

        controller.updateContent(FloatingLyricsContent(songKey = "song", lyric = "下一句"))
        idle()
        assertEquals(1f, island().frame.expansion)
        assertEquals("下一句", island().lyrics.text)
    }

    @Test
    fun `only a natural short pause keeps the last lyric open`() {
        val source = FloatingLyricsContentSource()
        val lines = listOf(LyricEntry("上一句", 0, 1_000), LyricEntry("下一句", 5_000, 7_000))
        fun playAt(time: Long, fromSeek: Boolean = false) {
            source.update("song", lines, emptyMap(), time, 0, fromSeek)
            controller.updateContent(source.content.value)
            idle()
        }
        controller.updatePreferences(preferences(FloatingLyricsSideIsland(enabled = true)))
        controller.updatePlaybackState(true)
        playAt(500)
        playAt(3_800)
        assertEquals(1f, island().frame.expansion)
        assertEquals("上一句", island().lyrics.text)

        playAt(6_000)
        controller.updatePlaybackState(false)
        playAt(3_800, fromSeek = true)
        assertEquals(0f, island().frame.expansion)
        playAt(5_000)
        assertEquals("下一句", island().lyrics.text)
        assertEquals(1f, island().frame.expansion)
    }

    @Test
    fun `seeking just past a line folds the island at once and seeking back opens it`() {
        val source = FloatingLyricsContentSource()
        val lines = listOf(LyricEntry("上一句", 0, 1_000), LyricEntry("下一句", 5_000, 7_000))
        fun expansionAt(time: Long, fromSeek: Boolean = false): Float {
            source.update("song", lines, emptyMap(), time, 0, fromSeek)
            controller.updateContent(source.content.value)
            idle()
            return island().frame.expansion
        }
        controller.updatePreferences(preferences(FloatingLyricsSideIsland(enabled = true)))
        controller.updatePlaybackState(true)

        assertEquals(1f, expansionAt(500))
        assertEquals(0f, expansionAt(2_000, fromSeek = true))
        assertEquals(0f, expansionAt(2_300))
        assertEquals(0f, expansionAt(4_000))
        assertEquals(1f, expansionAt(800, fromSeek = true))
        assertEquals("上一句", island().lyrics.text)
    }

    @Test
    fun `an island folded by the user stays folded when lyrics come back`() {
        show(FloatingLyricsSideIsland(enabled = true, collapsed = true))
        controller.updateContent(FloatingLyricsContent(songKey = "song"))
        idle()
        controller.updateContent(FloatingLyricsContent(songKey = "song", lyric = "下一句"))
        idle()

        assertEquals(0f, island().frame.expansion)
    }

    @Test
    fun `a folded island takes the next line without playing a transition nobody sees`() {
        show(FloatingLyricsSideIsland(enabled = true, collapsed = true))

        controller.updateContent(FloatingLyricsContent(songKey = "song", lyric = "下一句"))
        // 新的一句要等一小会才交给悬浮窗；这点时间远不够把过渡放完
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))

        assertEquals("下一句", island().lyrics.text)
        assertEquals("the transition is already over", 1f, island().textProgress)

        tap(screenWidth - 10f)
        assertEquals(1f, island().frame.expansion)
        assertEquals("下一句", island().lyrics.text)
    }

    @Test
    fun `a song without lyrics shows the line once it plays and keeps it when paused`() {
        controller.updatePreferences(preferences(FloatingLyricsSideIsland(enabled = true)))
        controller.updateContent(FloatingLyricsContent(songKey = "song"))
        idle()
        assertTrue(views().isEmpty())

        controller.updatePlaybackState(true)
        idle()
        assertEquals(0f, island().frame.expansion)

        controller.updatePlaybackState(false)
        idle()
        assertEquals(1, views().size)

        controller.updateContent(FloatingLyricsContent())
        idle()
        assertTrue(views().isEmpty())
    }

    @Test
    fun `a paused handle returns after leaving the app but does not follow an unplayed song`() {
        controller.updatePreferences(preferences(FloatingLyricsSideIsland(enabled = true)).copy(hideInApp = true))
        controller.updateContent(FloatingLyricsContent(songKey = "one"))
        controller.updatePlaybackState(true)
        idle()
        controller.updatePlaybackState(false)
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        assertTrue(views().none { it is SideLyricsIslandView })
        activity.pause().stop().destroy()
        idle()
        assertEquals(0f, island().frame.expansion)

        controller.updateContent(FloatingLyricsContent(songKey = "two"))
        idle()
        assertTrue(views().isEmpty())
    }

    @Test
    fun `pause hiding keeps the island window until playback resumes`() {
        controller.updatePreferences(preferences(FloatingLyricsSideIsland(enabled = true)).copy(hideOnPause = true))
        controller.updateContent(FloatingLyricsContent(songKey = "song", lyric = "微微笑小时候的梦我知道"))
        idle()
        assertTrue(views().isEmpty())

        controller.updatePlaybackState(true)
        idle()
        val view = island()
        assertEquals(View.VISIBLE, view.visibility)

        controller.updatePlaybackState(isPlaying = false, paused = false)
        idle()
        assertSame(view, island())
        assertEquals(View.VISIBLE, view.visibility)

        controller.updatePlaybackState(false)
        idle()
        assertSame(view, island())
        assertEquals(View.INVISIBLE, view.visibility)
        assertTrue(params().flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)

        controller.updatePlaybackState(true)
        idle()
        assertSame(view, island())
        assertEquals(View.VISIBLE, view.visibility)
        assertEquals(0, params().flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
    }

    @Test
    fun `hide on pause keeps the hidden island across app foreground changes until playback resumes`() {
        val preferences = preferences(FloatingLyricsSideIsland(enabled = true)).copy(
            hideOnPause = true,
            hideInApp = true
        )
        controller.updatePreferences(preferences)
        controller.updateContent(FloatingLyricsContent(songKey = "song", lyric = "微微笑小时候的梦我知道"))
        idle()
        controller.updatePlaybackState(true)
        idle()
        val view = island()

        controller.updatePlaybackState(false)
        idle()
        assertSame(view, island())
        assertEquals(View.INVISIBLE, view.visibility)

        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        idle()
        assertSame(view, island())
        assertEquals(View.INVISIBLE, view.visibility)
        assertTrue(params().flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)

        activity.pause().stop()
        idle()
        assertSame(view, island())
        assertEquals(View.INVISIBLE, view.visibility)

        controller.updatePlaybackState(true)
        idle()
        assertSame(view, island())
        assertEquals(View.VISIBLE, view.visibility)
        assertEquals(0, params().flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)

        controller.updatePlaybackState(false)
        idle()
        ShadowSettings.setCanDrawOverlays(false)
        controller.updatePreferences(preferences)
        idle()
        assertTrue(views().isEmpty())
        ShadowSettings.setCanDrawOverlays(true)
        activity.destroy()
    }

    @Test
    fun `dragging the line during a break moves it without marking it folded`() {
        show(FloatingLyricsSideIsland(enabled = true))
        controller.updateContent(FloatingLyricsContent(songKey = "song"))
        idle()

        drag(fromX = screenWidth - 10f, toX = screenWidth - 10f, deltaY = 120f)

        assertFalse(saved.last().collapsed)
        assertEquals(0f, island().frame.expansion)
    }

    @Test
    fun `horizontal lyrics still disappear when there is nothing to sing`() {
        controller.updatePreferences(FloatingLyricsPreferences(enabled = true))
        controller.updatePlaybackState(true)
        controller.updateContent(FloatingLyricsContent(songKey = "song", lyric = "一句"))
        idle()
        assertEquals(1, views().size)

        controller.updateContent(FloatingLyricsContent(songKey = "song", silenceMs = 12_000L))
        idle()
        assertTrue(views().isEmpty())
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
    fun `restarting the player at the beginning does not carry over the old progress`() {
        controller.updateLyricClock(0L, isPlaying = true, speed = 1f)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4))
        controller.release()
        controller.initialize(app)
        controller.updateLyricClock(0L, isPlaying = false, speed = 1f)
        show(FloatingLyricsSideIsland(enabled = true))

        assertEquals(0L, island().clock.positionAt(SystemClock.elapsedRealtime()))
    }

    @Test
    fun `a wide card dragged to the other side stays open`() {
        show(FloatingLyricsSideIsland(enabled = true), lyric = "I keep on falling in love with you")

        drag(fromX = screenWidth - 30f, toX = 60f)

        assertFalse(saved.last().onRightEdge)
        assertFalse(saved.last().collapsed)
        assertEquals(1f, island().frame.expansion)
        assertEquals(0, params().x)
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
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `font scale changes remeasure both layouts without waiting for another line`() {
        val scale = RuntimeEnvironment.getFontScale()
        fun changeScale(value: Float) {
            RuntimeEnvironment.setFontScale(value)
            app.onConfigurationChanged(Configuration(app.resources.configuration))
            idle()
        }
        try {
            for (text in listOf("短句", "Hi 世界")) {
                changeScale(1f)
                show(FloatingLyricsSideIsland(enabled = true), lyric = text)
                val height = params().height
                changeScale(1.5f)
                assertEquals(text, island().lyrics.text)
                assertTrue(text, params().height > height)
            }
        } finally {
            changeScale(scale)
        }
    }

    @Test
    fun `rotation keeps it on screen`() {
        show(FloatingLyricsSideIsland(enabled = true, positionY = 1f))
        val portraitTop = params().y

        changeScreen("+land")

        val screenHeight = app.resources.displayMetrics.heightPixels
        assertTrue("the old position must be off the rotated screen", portraitTop > screenHeight)
        assertTrue(params().y + params().height <= screenHeight)
    }

    @Test
    fun `a density change while hidden applies once the island returns`() {
        show(FloatingLyricsSideIsland(enabled = true, positionY = 0f))
        val top = params().y
        val density = app.resources.displayMetrics.density
        controller.setTemporarilyHidden(true)

        changeScreen("+xxhdpi")
        controller.setTemporarilyHidden(false)
        idle()

        val scale = app.resources.displayMetrics.density / density
        assertTrue(scale > 1f)
        assertEquals(top * scale, params().y.toFloat(), 1f)
    }

    private fun changeScreen(qualifiers: String) {
        RuntimeEnvironment.setQualifiers(qualifiers)
        app.onConfigurationChanged(Configuration(app.resources.configuration))
        idle()
    }

    private fun preferences(island: FloatingLyricsSideIsland) =
        FloatingLyricsPreferences(enabled = true, sideIsland = island)

    private fun show(island: FloatingLyricsSideIsland, lyric: String = "微微笑小时候的梦我知道") {
        controller.updatePreferences(preferences(island))
        controller.updatePlaybackState(true)
        controller.updateContent(FloatingLyricsContent(songKey = "song", lyric = lyric))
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
