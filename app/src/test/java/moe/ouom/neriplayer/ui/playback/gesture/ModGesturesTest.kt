package moe.ouom.neriplayer.ui.playback.gesture

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.mod.manifest.GestureArea.Cover
import moe.ouom.neriplayer.mod.manifest.GestureArea.Lyrics
import moe.ouom.neriplayer.mod.manifest.GestureArea.Player
import moe.ouom.neriplayer.mod.manifest.GestureKind.DoubleTap
import moe.ouom.neriplayer.mod.manifest.GestureKind.Drag
import moe.ouom.neriplayer.mod.manifest.GestureKind.LongPress
import moe.ouom.neriplayer.mod.manifest.GestureKind.SwipeLeft
import moe.ouom.neriplayer.mod.manifest.GestureKind.SwipeRight
import moe.ouom.neriplayer.mod.manifest.GestureKind.Tap
import moe.ouom.neriplayer.mod.manifest.GestureKind.TwoFingerSwipeUp
import moe.ouom.neriplayer.mod.manifest.GestureKind.TwoFingerTap
import moe.ouom.neriplayer.ui.screen.nowplaying.cover.NowPlayingCoverFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ModGesturesTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val mod = GestureFixture()

    /** 应用自己做了什么 */
    private val own = mutableListOf<String>()
    private val list = LazyListState()

    private fun show(gestures: ModGestures?, content: @Composable () -> Unit) =
        composeRule.setContent { CompositionLocalProvider(LocalModGestures provides gestures, content = content) }

    private fun touch(tag: String, waitMillis: Long = 1_000L, action: TouchInjectionScope.() -> Unit) {
        composeRule.onNodeWithTag(tag).performTouchInput(action)
        composeRule.mainClock.advanceTimeBy(waitMillis)
        composeRule.waitForIdle()
    }

    private fun taken(): Pair<List<String>, List<String>> = (mod.told.toList() to own.toList()).also {
        mod.told.clear()
        own.clear()
    }

    private fun showCover(gestures: ModGestures?) = show(gestures) {
        Box(Modifier.size(300.dp).testTag("cover")) {
            NowPlayingCoverFrame(Color.Black, onTap = { own += "tap" }, onLongPress = { own += "hold" }, modifier = Modifier.fillMaxSize()) {}
        }
    }

    private fun showLyrics(gestures: ModGestures?) = show(gestures) {
        LazyColumn(Modifier.size(300.dp, 400.dp).modGestures(Lyrics).testTag("lyrics"), state = list) {
            items(50) { index ->
                val seek = modLyricTap<Int> { own += "seek" }
                Box(Modifier.fillMaxWidth().height(40.dp).clickable { seek(index) })
            }
        }
    }

    private fun showPage(gestures: ModGestures?) = show(gestures) {
        Column(
            Modifier.size(300.dp, 500.dp).pointerInput(Unit) {
                detectHorizontalDragGestures(onDragEnd = { own += "page" }) { _, _ -> }
            }.modGestures(Player)
        ) {
            Box(Modifier.size(300.dp, 200.dp).testTag("cover")) {
                NowPlayingCoverFrame(Color.Black, onTap = { own += "tap" }, onLongPress = { own += "hold" }, modifier = Modifier.fillMaxSize()) {}
            }
            Box(Modifier.size(300.dp, 200.dp).testTag("blank"))
            Box(Modifier.size(300.dp, 100.dp).testTag("button").clickable { own += "button" })
        }
    }

    private fun TouchInjectionScope.swipeBy(x: Float, y: Float) = swipe(center, center + Offset(x, y), durationMillis = 300)

    private fun TouchInjectionScope.twoFingers(moved: Offset) {
        val fingers = listOf(center - Offset(60f, 0f), center + Offset(60f, 0f))
        fingers.forEachIndexed { index, at -> down(index, at) }
        if (moved != Offset.Zero) {
            repeat(10) { step ->
                fingers.forEachIndexed { index, at -> updatePointerTo(index, at + moved * ((step + 1) / 10f)) }
                move()
            }
        }
        fingers.indices.forEach { up(it) }
    }

    @Test
    fun `nothing is attached when no mod wants a gesture there`() {
        val plain = Modifier.size(1.dp)
        val seen = mutableMapOf<String, Modifier>()
        val callback: (Int) -> Unit = {}
        val callbacks = mutableListOf<(Int) -> Unit>()
        val decks = mutableListOf<CoverDeck?>()
        @Composable
        fun look(name: String) {
            seen["$name cover"] = plain.modGestures(Cover)
            seen["$name lyrics"] = plain.modGestures(Lyrics)
            seen["$name player"] = plain.modGestures(Player)
            decks += rememberCoverDeck()
            callbacks += modLyricTap(callback)
            callbacks += modLyricHold(callback)
        }
        composeRule.setContent {
            CompositionLocalProvider(LocalModGestures provides null) { look("none") }
            // 点按和拖动在封面自己的点击处认，不用另外挂监听
            CompositionLocalProvider(LocalModGestures provides mod.gestures(Cover to Tap, Cover to LongPress)) { look("tap") }
            CompositionLocalProvider(LocalModGestures provides mod.gestures(Lyrics to SwipeLeft)) { look("swipe") }
        }
        composeRule.runOnIdle {
            for (name in listOf("none", "tap")) for (place in listOf("cover", "lyrics", "player")) assertSame("$name $place", plain, seen["$name $place"])
            assertNotSame(plain, seen["swipe lyrics"])
            assertSame(plain, seen["swipe cover"])
            assertTrue(callbacks.all { it === callback })
            assertTrue(decks.all { it == null })
        }
    }

    @Test
    fun `without a mod the cover does what it always did`() {
        showCover(null)
        touch("cover") { click() }
        touch("cover") { longClick() }
        touch("cover") { swipeBy(-250f, 0f) }
        assertEquals(emptyList<String>() to listOf("tap", "hold"), taken())
    }

    @Test
    fun `a replaced cover gesture goes to the mod and the others stay`() {
        showCover(mod.gestures(Cover to LongPress, Cover to SwipeLeft))
        touch("cover") { longClick() }
        assertEquals(listOf("cover.longPress") to emptyList<String>(), taken())
        touch("cover") { click() }
        assertEquals(emptyList<String>() to listOf("tap"), taken())
        touch("cover") { swipeBy(-280f, 10f) }
        assertEquals(listOf("cover.swipeLeft") to emptyList<String>(), taken())
        touch("cover") { swipeBy(280f, 10f) }
        assertEquals("nobody declared the other direction", emptyList<String>() to emptyList<String>(), taken())
    }

    @Test
    fun `a mod that only listens changes nothing`() {
        showCover(mod.gestures(heard = listOf(Cover to Tap, Cover to LongPress)))
        touch("cover") { click() }
        touch("cover") { longClick() }
        assertEquals(listOf("heard cover.tap", "heard cover.longPress") to listOf("tap", "hold"), taken())
    }

    @Test
    fun `a double tap on the cover is not two taps`() {
        showCover(mod.gestures(Cover to DoubleTap))
        touch("cover") { doubleClick() }
        assertEquals(listOf("cover.doubleTap") to emptyList<String>(), taken())
        touch("cover") { click() }
        assertEquals(emptyList<String>() to listOf("tap"), taken())
    }

    /** 等是不是双击的时候换了歌，点的那一行就不是这首的了 */
    @Test
    fun `a line of the last song does not move the next one`() {
        showLyrics(mod.gestures(Lyrics to DoubleTap))
        touch("lyrics", waitMillis = 0L) { click() }
        mod.song = "second"
        composeRule.mainClock.advanceTimeBy(1_000L)
        composeRule.waitForIdle()
        assertEquals(emptyList<String>() to emptyList<String>(), taken())
        touch("lyrics") { click() }
        assertEquals(emptyList<String>() to listOf("seek"), taken())
    }

    @Test
    fun `lyrics still scroll and seek next to replaced gestures`() {
        showLyrics(mod.gestures(Lyrics to DoubleTap, Lyrics to SwipeLeft, Lyrics to TwoFingerSwipeUp))
        touch("lyrics") { swipeBy(0f, -300f) }
        composeRule.runOnIdle { assertTrue("the list scrolled", list.firstVisibleItemIndex > 0) }
        assertEquals(emptyList<String>() to emptyList<String>(), taken())
        touch("lyrics") { click() }
        assertEquals(emptyList<String>() to listOf("seek"), taken())
        touch("lyrics") { doubleClick() }
        assertEquals(listOf("lyrics.doubleTap") to emptyList<String>(), taken())
        touch("lyrics") { swipeBy(-280f, 10f) }
        assertEquals(listOf("lyrics.swipeLeft") to emptyList<String>(), taken())
    }

    @Test
    fun `two fingers belong to the mod only when it asked for them`() {
        showLyrics(mod.gestures(Lyrics to TwoFingerSwipeUp, Lyrics to TwoFingerTap))
        val before = composeRule.runOnIdle { list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset }
        touch("lyrics") { twoFingers(Offset(0f, -250f)) }
        assertEquals(listOf("lyrics.twoFingerSwipeUp") to emptyList<String>(), taken())
        composeRule.runOnIdle { assertEquals("the list stayed", before, list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset) }
        touch("lyrics") { twoFingers(Offset.Zero) }
        assertEquals(listOf("lyrics.twoFingerTap") to emptyList<String>(), taken())
    }

    @Test
    fun `listening to two fingers leaves the list to the app`() {
        showLyrics(mod.gestures(heard = listOf(Lyrics to TwoFingerSwipeUp)))
        touch("lyrics") { twoFingers(Offset(0f, -250f)) }
        assertEquals(listOf("heard lyrics.twoFingerSwipeUp") to emptyList<String>(), taken())
        composeRule.runOnIdle { assertTrue(list.firstVisibleItemIndex > 0) }
    }

    @Test
    fun `the page only answers for places that belong to nobody else`() {
        showPage(mod.gestures(Player to DoubleTap, Player to LongPress, Player to SwipeRight))
        touch("blank") { doubleClick() }
        touch("blank") { longClick() }
        assertEquals(listOf("player.doubleTap", "player.longPress") to emptyList<String>(), taken())
        touch("button") { click() }
        touch("cover") { longClick() }
        assertEquals(emptyList<String>() to listOf("button", "hold"), taken())
        touch("blank") { swipeBy(280f, 0f) }
        assertEquals("the page keeps still", listOf("player.swipeRight") to emptyList<String>(), taken())
        touch("blank") { swipeBy(-280f, 0f) }
        assertEquals("the page still swipes the other way", emptyList<String>() to listOf("page"), taken())
    }

    @Test
    fun `dragging the cover away from the finger is left to the drag`() {
        showCover(mod.gestures(Cover to Drag))
        touch("cover") { click() }
        assertEquals(emptyList<String>() to listOf("tap"), taken())
    }
}
