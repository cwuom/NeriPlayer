package moe.ouom.neriplayer.ui.playback.gesture

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.mod.manifest.GestureArea
import moe.ouom.neriplayer.mod.manifest.GestureKind
import moe.ouom.neriplayer.mod.manifest.ModCoverMotion
import moe.ouom.neriplayer.mod.ui.CoverMotion
import moe.ouom.neriplayer.mod.ui.CoverPose
import moe.ouom.neriplayer.mod.ui.ModAppearance
import moe.ouom.neriplayer.mod.ui.OwnedEffect
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalModVisuals
import moe.ouom.neriplayer.ui.playback.visual.mod.ModEffectWatch
import moe.ouom.neriplayer.ui.playback.visual.mod.ModVisuals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CoverDeckTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val mod = GestureFixture()
    private var queue by mutableStateOf(listOf("y", "z", "a", "b", "c", "d"))

    /** 正在放队列里的第几首。不写时照歌名去找，同一首歌排了几次才要写 */
    private var place by mutableStateOf<Int?>(null)
    private var edits by mutableIntStateOf(0)
    private var songKey by mutableStateOf("a")
    private var deck: CoverDeck? = null
    private var base = 0
    private var composed = 0

    private var own by mutableStateOf<CoverDeckStyle?>(null)
    private val steps = mutableListOf<Boolean>()
    private val distances = mutableListOf<Int>()

    /** 外面的下拉关闭收到了多少 */
    private var pulledDown = 0f

    private fun show(motion: ModCoverMotion? = null, drag: Boolean = true) =
        show(motion, if (drag) mod.gestures(GestureArea.Cover to GestureKind.Drag) else null)

    private fun show(motion: ModCoverMotion?, gestures: ModGestures?) = composeRule.setContent {
        CompositionLocalProvider(
            LocalModGestures provides gestures,
            LocalModVisuals provides ModVisuals(ModAppearance(coverMotion = motion), NoWatch)
        ) {
            Box(Modifier.size(300.dp).testTag("frame").draggable(rememberDraggableState { pulledDown += it }, Orientation.Vertical)) {
                val current = rememberCoverDeck(own)
                SideEffect { deck = current }
                if (current != null) {
                    val around = (-2..2).associateWith(::spot)
                    val index = current.place(around[0]) { around[it] }
                    LaunchedEffect(current, index, current.target) { current.follow() }
                    Box(Modifier.fillMaxSize().coverDrag(current).coverPress(current).coverCard(current, index).testTag("cover"))
                    SideEffect {
                        base = index
                        composed++
                    }
                }
            }
        }
    }

    private fun spot(distance: Int): CoverSpot? {
        if (distance == 0) return CoverSpot(songKey, place?.toString(), edits)
        val at = (place ?: queue.indexOf(songKey)) + distance
        return queue.getOrNull(at)?.let { CoverSpot(it, at.toString().takeIf { place != null }, edits) }
    }

    private fun touch(action: TouchInjectionScope.() -> Unit) = composeRule.onNodeWithTag("frame").performTouchInput(action)

    private fun flick(left: Boolean) = touch { swipe(center, center + Offset(if (left) -200f else 200f, 0f), durationMillis = 120) }

    /** 正在放的那张封面离开中间多远，单位是张 */
    private fun shift(): Float = base - deck!!.scroll

    private fun settle() {
        composeRule.mainClock.advanceTimeBy(5_000L)
        composeRule.waitForIdle()
    }

    private fun assertAtRest(index: Int) {
        settle()
        assertEquals(index, base)
        assertEquals(0f, shift(), 0f)
        assertEquals(0f, composeRule.onNodeWithTag("cover").fetchSemanticsNode().positionInRoot.x, 0.5f)
        assertTrue(!deck!!.moving)
    }

    @Test
    fun `the cover follows the finger and says which way it went`() {
        show()
        touch {
            down(center)
            moveBy(Offset(-80f, 0f))
            moveBy(Offset(-60f, 0f))
        }
        composeRule.waitForIdle()
        assertTrue("moved by ${shift()}", shift() < -0.2f)
        assertTrue("nothing is said on the way", mod.told.isEmpty())
        touch {
            advanceEventTime(300L)
            up()
        }
        assertEquals(listOf("cover.drag next"), mod.told)
        // 模组没有换歌，封面自己回来
        assertAtRest(0)

        flick(left = false)
        songKey = "z"
        assertEquals(listOf("cover.drag next", "cover.drag previous"), mod.told)
        assertAtRest(-1)
    }

    @Test
    fun `changing the song in the middle of the flight moves nothing`() {
        show()
        composeRule.mainClock.autoAdvance = false
        flick(left = true)
        repeat(4) { composeRule.mainClock.advanceTimeByFrame() }
        val before = deck!!.scroll
        assertTrue("on its way: $before", before in 0.3f..0.99f)
        songKey = "b"
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        assertEquals("the new song is the card that was coming in", 1, base)
        val after = deck!!.scroll
        assertTrue("$before to $after", after > before && after - before < 0.25f)
        composeRule.mainClock.autoAdvance = true
        assertAtRest(1)
    }

    @Test
    fun `dragging again before the song changed goes one further`() {
        show()
        composeRule.mainClock.autoAdvance = false
        repeat(2) {
            flick(left = true)
            repeat(5) { composeRule.mainClock.advanceTimeByFrame() }
        }
        assertEquals(listOf("cover.drag next", "cover.drag next"), mod.told)
        assertEquals(2, deck!!.target)
        songKey = "b"
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        assertEquals(1 to 2, base to deck!!.target)
        songKey = "c"
        composeRule.mainClock.autoAdvance = true
        assertAtRest(2)
    }

    @Test
    fun `following the finger does not compose anything again`() {
        show()
        touch {
            down(center)
            moveBy(Offset(-40f, 0f))
        }
        composeRule.waitForIdle()
        val before = composed
        repeat(20) {
            touch { moveBy(Offset(-3f, 0f)) }
            composeRule.waitForIdle()
        }
        assertEquals(before, composed)
        touch { cancel() }
    }

    @Test
    fun `a short drag springs back`() {
        show()
        touch { swipe(center, center + Offset(-60f, 0f), durationMillis = 1_000) }
        assertAtRest(0)
        assertTrue(mod.told.isEmpty())
    }

    @Test
    fun `a drag that was taken away changes nothing however far it went`() {
        show()
        touch {
            down(center)
            repeat(3) { moveBy(Offset(-60f, 0f)) }
        }
        composeRule.waitForIdle()
        assertTrue("moved by ${shift()}", shift() < -0.3f)
        touch { cancel() }
        assertAtRest(0)
        assertTrue(mod.told.isEmpty())
    }

    /** 往下拉关闭播放页时手指很少走得笔直 */
    @Test
    fun `a pull down at a slant belongs to the page and never changes the song`() {
        own = ownStyle(always = false)
        show(drag = false)
        for (sideways in listOf(-90f, 90f)) {
            pulledDown = 0f
            touch { swipe(center, center + Offset(sideways, 130f), durationMillis = 100) }
            assertAtRest(0)
            assertTrue("nothing was asked for: $steps", steps.isEmpty())
            assertTrue("the page got the pull: $pulledDown", pulledDown > 90f)
        }
    }

    @Test
    fun `a swipe that is not quite level still changes the song`() {
        own = ownStyle(always = false)
        show(drag = false)
        touch { swipe(center, center + Offset(-140f, 60f), durationMillis = 120) }
        songKey = "b"
        assertEquals(listOf(true), steps)
        assertEquals("the page does not get a part of it", 0f, pulledDown, 0f)
        assertAtRest(1)
    }

    @Test
    fun `a drag that turns into a pull down springs back`() {
        own = ownStyle(always = false)
        show(drag = false)
        touch {
            down(center)
            repeat(2) { moveBy(Offset(-50f, 0f)) }
            repeat(3) { moveBy(Offset(0f, 45f)) }
            advanceEventTime(300L)
            up()
        }
        assertAtRest(0)
        assertTrue(steps.isEmpty())
    }

    private fun shortDrag(stillMillis: Long) = touch {
        down(center)
        repeat(3) { moveBy(Offset(-20f, 0f)) }
        if (stillMillis > 0L) advanceEventTime(stillMillis)
        up()
    }

    /** 拖了一小段以后停住想了想再松手，前面走得再快也不是甩 */
    @Test
    fun `a cover held still before it is let go was not thrown`() {
        own = ownStyle(always = false)
        show(drag = false)
        shortDrag(stillMillis = 400L)
        assertAtRest(0)
        assertTrue("it was put back: $steps", steps.isEmpty())
        shortDrag(stillMillis = 0L)
        assertEquals("the same way without waiting is a throw", listOf(true), steps)
        songKey = "b"
        assertAtRest(1)
    }

    @Test
    fun `changing fingers in the middle of a drag is not a throw`() {
        own = ownStyle(always = false)
        show(drag = false)
        touch {
            down(0, center)
            repeat(3) { moveBy(0, Offset(-15f, 0f)) }
            down(1, center + Offset(-120f, 0f))
            up(0)
            repeat(3) { moveBy(1, Offset(-2f, 0f)) }
            up(1)
        }
        assertAtRest(0)
        assertTrue(steps.isEmpty())
    }

    @Test
    fun `there is nothing to drag to without a song on that side`() {
        mod.canStep = false
        show()
        touch {
            down(center)
            repeat(4) { moveBy(Offset(-50f, 0f)) }
        }
        composeRule.waitForIdle()
        assertTrue("it holds back: ${shift()}", shift() in -0.2f..-0.03f)
        touch {
            advanceEventTime(300L)
            up()
        }
        assertAtRest(0)
        assertTrue(mod.told.isEmpty())
    }

    @Test
    fun `a song that was not expected still takes the place of the card coming in`() {
        show()
        flick(left = true)
        songKey = "elsewhere"
        assertAtRest(1)
    }

    @Test
    fun `another way of changing songs keeps the usual fade unless the mod wants all of them`() {
        show(ModCoverMotion("cube"))
        songKey = "b"
        assertAtRest(0)
    }

    @Test
    fun `every change of songs moves when the mod asks for it`() {
        show(ModCoverMotion("cube", always = true), drag = false)
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false
        songKey = "z"
        var frames = 0
        while (base == 0 && frames++ < 10) {
            composeRule.waitForIdle()
            composeRule.mainClock.advanceTimeByFrame()
        }
        assertEquals(-1, base)
        assertTrue("the old cover is still in the middle: ${deck!!.scroll}", deck!!.scroll > -0.1f && deck!!.moving)
        composeRule.mainClock.autoAdvance = true
        assertAtRest(-1)
        songKey = "d"
        assertAtRest(0)
        flick(left = true)
        assertAtRest(0)
        assertTrue("this mod did not ask for the drag", mod.told.isEmpty())
    }

    @Test
    fun `nothing is set up when no mod wants it`() {
        show(ModCoverMotion("cube"), drag = false)
        composeRule.waitForIdle()
        assertNull(deck)
    }

    private fun ownStyle(drag: Boolean = true, always: Boolean = true) = CoverDeckStyle(
        if (drag) CoverSteps({ true }, ::stepped) else null, if (always) CoverMotion(ModCoverMotion(always = true)) else TurntableMotion
    )

    private fun stepped(forward: Boolean, distance: Int) {
        steps += forward
        distances += distance
    }

    @Test
    fun `a style of the app itself can be dragged without any mod`() {
        own = ownStyle()
        show(drag = false)
        flick(left = true)
        assertEquals(listOf(true), steps)
        songKey = "b"
        assertAtRest(1)
        flick(left = false)
        songKey = "a"
        assertEquals(listOf(true, false), steps)
        assertAtRest(0)
    }

    /** 歌还没换过来时又拖了一次：说出来的是停在中间的那一张，不是又一次「下一首」 */
    @Test
    fun `it says how far the card that was let go is from the song still playing`() {
        own = ownStyle()
        show(drag = false)
        composeRule.mainClock.autoAdvance = false
        fun flickAndLook(left: Boolean) {
            flick(left)
            repeat(5) { composeRule.mainClock.advanceTimeByFrame() }
        }
        repeat(2) { flickAndLook(left = true) }
        assertEquals(listOf(1, 2), distances)
        songKey = "b"
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        flickAndLook(left = false)
        assertEquals("back to the one that came in meanwhile", listOf(1, 2, 0), distances)
        composeRule.mainClock.autoAdvance = true
        assertAtRest(1)
        flick(left = false)
        songKey = "a"
        assertEquals(-1, distances.last())
        assertAtRest(0)
    }

    /** 再拖一次要去的是第二首。那里没有歌时封面拖不过去，不然就停在一张空的上面 */
    @Test
    fun `the second drag needs a second song and going back never does`() {
        own = CoverDeckStyle(CoverSteps({ it == 1 }, ::stepped))
        show(drag = false)
        composeRule.mainClock.autoAdvance = false
        repeat(2) {
            flick(left = true)
            runFor(80)
        }
        assertEquals("there is only one song left", listOf(1), distances)
        assertEquals(1, deck!!.target)
        flick(left = false)
        runFor(80)
        assertEquals("the song still playing is always there", listOf(1, 0), distances)
        composeRule.mainClock.autoAdvance = true
        assertAtRest(0)
    }

    /** 再往外的封面没有备，屏幕上什么也没有 */
    @Test
    fun `the cards never run ahead of the covers that are ready`() {
        own = ownStyle(always = false)
        show(drag = false)
        composeRule.mainClock.autoAdvance = false
        repeat(4) {
            flick(left = true)
            runFor(80)
        }
        assertEquals(listOf(1, 2), distances)
        songKey = "b"
        runFor(80)
        flick(left = true)
        runFor(80)
        assertEquals("one song arrived, so one more may follow", listOf(1, 2, 2), distances)
        songKey = "d"
        composeRule.mainClock.autoAdvance = true
        assertAtRest(3)
    }

    /** 拖着的时候上一首正好放完，自动换到了旁边那张：松手时它已经在放了，不能再跳过它 */
    @Test
    fun `a song that starts by itself under the finger is not skipped`() {
        own = ownStyle(always = false)
        show(drag = false)
        touch {
            down(center)
            repeat(2) { moveBy(Offset(-60f, 0f)) }
        }
        songKey = "b"
        composeRule.waitForIdle()
        touch {
            advanceEventTime(300L)
            up()
        }
        assertAtRest(1)
        assertTrue("nobody asked for the song after it: $steps", steps.isEmpty())
    }

    @Test
    fun `a drag that began on another song does not change this one`() {
        own = ownStyle(always = false)
        show(drag = false)
        touch {
            down(center)
            repeat(2) { moveBy(Offset(-60f, 0f)) }
        }
        songKey = "elsewhere"
        composeRule.waitForIdle()
        touch { up() }
        assertAtRest(0)
        assertTrue(steps.isEmpty())
        songKey = "a"
        flick(left = true)
        assertEquals("the next drag counts again", listOf(true), steps)
    }

    /** 房间一直没有换歌，封面自己回去了。这时手里拖着的还是照原来那一排算的 */
    @Test
    fun `waiting in vain while the cover is held changes nothing more`() {
        own = ownStyle(always = false)
        show(drag = false)
        composeRule.mainClock.autoAdvance = false
        flick(left = true)
        runFor(80)
        touch {
            down(center)
            repeat(2) { moveBy(Offset(-60f, 0f)) }
        }
        runFor(2_000)
        touch { up() }
        composeRule.mainClock.autoAdvance = true
        assertEquals(listOf(1), distances)
        assertAtRest(0)
    }

    @Test
    fun `the same song queued twice in a row is two cards`() {
        own = ownStyle(always = false)
        queue = listOf("a", "a", "b")
        place = 0
        show(drag = false)
        flick(left = true)
        place = 1
        assertAtRest(1)
        flick(left = true)
        assertEquals("the song after it is one step away, not two", listOf(1, 1), distances)
        place = 2
        songKey = "b"
        assertAtRest(2)
    }

    @Test
    fun `sorting the queue does not slide the song that keeps playing`() {
        own = ownStyle()
        place = 2
        show(drag = false)
        queue = listOf("a", "y", "z", "b")
        place = 0
        edits++
        assertAtRest(0)
        place = 1
        songKey = "y"
        assertAtRest(1)
    }

    /** 随机播放到了最后一首，再往后要重新洗牌。洗出来的第一首很可能就是刚才的上一首，它还是从右边进来 */
    @Test
    fun `a queue shuffled again comes in from the side it was dragged to`() {
        own = ownStyle(always = false)
        queue = listOf("a", "b")
        songKey = "b"
        place = 1
        show(drag = false)
        composeRule.mainClock.autoAdvance = false
        flick(left = true)
        runFor(80)
        val before = deck!!.scroll
        place = 0
        songKey = "a"
        edits++
        runFor(16)
        assertEquals("the card that was coming in", 1, base)
        assertTrue("$before to ${deck!!.scroll}", deck!!.scroll >= before)
        composeRule.mainClock.autoAdvance = true
        assertAtRest(1)
    }

    @Test
    fun `losing the permission in the middle of a drag lets the cover go`() {
        own = ownStyle()
        show(drag = false)
        touch {
            down(center)
            repeat(3) { moveBy(Offset(-60f, 0f)) }
        }
        composeRule.waitForIdle()
        assertTrue(deck!!.held)
        own = ownStyle(drag = false)
        assertAtRest(0)
        assertTrue(!deck!!.held)
        touch { up() }
        assertTrue(steps.isEmpty())
    }

    @Test
    fun `without permission to change songs it still slides but cannot be dragged`() {
        own = ownStyle(drag = false)
        show(drag = false)
        flick(left = true)
        assertAtRest(0)
        assertTrue(steps.isEmpty())
        songKey = "b"
        assertAtRest(1)
    }

    @Test
    fun `a song further down the queue slides in as the next one`() {
        own = ownStyle()
        show(drag = false)
        composeRule.mainClock.autoAdvance = false
        songKey = "c"
        repeat(3) {
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.waitForIdle()
        }
        assertEquals("only one step, the old cover is right beside it", 1, base)
        assertTrue("it starts from the old cover: ${deck!!.scroll}", deck!!.scroll in 0f..0.5f)
        composeRule.mainClock.autoAdvance = true
        assertAtRest(1)
        songKey = "a"
        assertAtRest(0)
    }

    @Test
    fun `a mod that takes the drag is asked instead of the app`() {
        own = ownStyle()
        show()
        flick(left = true)
        assertEquals(listOf("cover.drag next"), mod.told)
        assertTrue(steps.isEmpty())
    }

    /** 平常的封面：拖得动，按按钮切歌还是在原地渐变 */
    @Test
    fun `without a motion of its own the app only slides what is dragged`() {
        own = ownStyle(always = false)
        show(drag = false)
        flick(left = true)
        songKey = "b"
        assertEquals(listOf(true), steps)
        assertAtRest(1)
        songKey = "c"
        composeRule.waitForIdle()
        assertAtRest(1)
    }

    @Test
    fun `a cover that may not be dragged stays as it always was`() {
        own = ownStyle(drag = false, always = false)
        show(drag = false)
        composeRule.waitForIdle()
        assertNull(deck)
    }

    /** 模组把封面上的左滑或右滑拿去做别的了，应用再拖着封面换歌，一次滑动就做了两件事 */
    @Test
    fun `the app does not drag a cover whose swipes belong to a mod`() {
        own = ownStyle(always = false)
        show(null, mod.gestures(GestureArea.Cover to GestureKind.SwipeRight))
        composeRule.waitForIdle()
        assertNull(deck)
    }

    @Test
    fun `a mod that wants something else on the cover changes nothing about the drag`() {
        own = ownStyle(always = false)
        val taken = arrayOf(GestureArea.Cover to GestureKind.DoubleTap, GestureArea.Lyrics to GestureKind.SwipeLeft)
        show(null, mod.gestures(*taken, heard = listOf(GestureArea.Cover to GestureKind.SwipeLeft)))
        flick(left = false)
        assertEquals(listOf(false), steps)
        assertTrue("the mod is not asked", mod.told.none { it.startsWith("cover.drag") })
    }

    /** 正在放的那张现在的样子 */
    private fun pose() = CoverPose().also { deck!!.poseOf(base, it) }

    private fun CoverPose.isFlat() = x == 0f && y == 0f && scale == 1f && rotateX == 0f && rotateY == 0f

    private fun runFor(millis: Int) = repeat(millis / 16) {
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
    }

    @Test
    fun `the cover sinks where the finger is and comes back`() {
        own = ownStyle(always = false)
        show(drag = false)
        composeRule.mainClock.autoAdvance = false
        assertTrue(pose().isFlat())
        touch { down(topLeft + Offset(30f, 30f)) }
        runFor(400)
        val corner = pose()
        assertTrue("the top goes back: ${corner.rotateX}", corner.rotateX > 4f)
        assertTrue("so does the left: ${corner.rotateY}", corner.rotateY < -4f)
        assertTrue("and it is pushed in: ${corner.scale}", corner.scale in 0.95f..0.99f)
        assertTrue("nothing slides, nothing is asked", shift() == 0f && steps.isEmpty())
        touch { up() }
        runFor(200)
        assertTrue("it swings past the middle: ${pose().rotateX}", pose().rotateX < 0f)
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertTrue(pose().isFlat())
    }

    @Test
    fun `the lean follows the finger up and down while the cover is dragged`() {
        own = ownStyle(always = false)
        show(drag = false)
        composeRule.mainClock.autoAdvance = false
        touch {
            down(center)
            repeat(3) { moveBy(Offset(-40f, 0f)) }
        }
        runFor(400)
        val level = pose()
        assertEquals(0f, level.rotateX, 0.5f)
        assertTrue("it turns away from the finger's way: ${level.rotateY}", level.rotateY < -10f)
        touch { moveBy(Offset(0f, 100f)) }
        runFor(100)
        assertTrue("the bottom goes back: ${pose().rotateX}", pose().rotateX < -4f)
        touch { up() }
        composeRule.mainClock.autoAdvance = true
        songKey = "b"
        assertAtRest(1)
        assertTrue(pose().isFlat())
    }

    /** 往下拉关闭播放页、上下滚动时，手指已经不归封面管了 */
    @Test
    fun `a gesture that belongs to somebody else lets the cover go`() {
        own = ownStyle(always = false)
        show(drag = false)
        composeRule.mainClock.autoAdvance = false
        touch { down(topCenter + Offset(0f, 20f)) }
        runFor(300)
        assertTrue(pose().rotateX > 4f)
        touch { repeat(4) { moveBy(Offset(0f, 30f)) } }
        runFor(1_500)
        assertEquals(0f, pose().rotateX, 0.2f)
        touch { up() }
    }

    @Test
    fun `a motion that a mod wrote is drawn exactly as the mod says`() {
        own = ownStyle(always = false)
        show(ModCoverMotion("fade"), drag = false)
        touch { down(topLeft + Offset(30f, 30f)) }
        composeRule.mainClock.advanceTimeBy(400L)
        composeRule.waitForIdle()
        assertTrue(!deck!!.deep && pose().isFlat())
        touch { up() }
    }

    private object NoWatch : ModEffectWatch {
        override suspend fun begin(effect: OwnedEffect) = false
        override fun finish(effect: OwnedEffect, passed: Boolean) = Unit
        override fun stop(effect: OwnedEffect, reason: String) = Unit
    }
}
