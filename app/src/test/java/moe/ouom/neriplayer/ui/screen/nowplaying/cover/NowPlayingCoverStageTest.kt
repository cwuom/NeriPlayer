package moe.ouom.neriplayer.ui.screen.nowplaying.cover

import android.app.ActivityManager
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as Argb
import android.graphics.drawable.BitmapDrawable
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import coil.Coil
import coil.ImageLoader
import coil.decode.DataSource
import coil.request.SuccessResult
import coil.size.Dimension
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.player.QueuedSong
import moe.ouom.neriplayer.data.identity.playbackVisualKeyAliases
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.manifest.GestureArea
import moe.ouom.neriplayer.mod.manifest.GestureKind
import moe.ouom.neriplayer.mod.manifest.ModCoverMotion
import moe.ouom.neriplayer.mod.manifest.ModCoverPose
import moe.ouom.neriplayer.mod.ui.CoverPose
import moe.ouom.neriplayer.mod.ui.ModAppearance
import moe.ouom.neriplayer.mod.ui.OwnedEffect
import moe.ouom.neriplayer.ui.animation.LocalSharedCoverFlight
import moe.ouom.neriplayer.ui.animation.SharedCoverFlightState
import moe.ouom.neriplayer.ui.playback.gesture.GestureFixture
import moe.ouom.neriplayer.ui.playback.gesture.LocalModGestures
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalModVisuals
import moe.ouom.neriplayer.ui.playback.visual.mod.ModEffectWatch
import moe.ouom.neriplayer.ui.playback.visual.mod.ModVisuals
import moe.ouom.neriplayer.ui.screen.nowplaying.LocalNowPlayingPlaybackSource
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingPlaybackSource
import moe.ouom.neriplayer.ui.screen.nowplaying.PlayerManagerNowPlayingPlaybackSource
import moe.ouom.neriplayer.ui.screen.nowplaying.vinyl.LocalVinylPlayer
import moe.ouom.neriplayer.ui.screen.nowplaying.vinyl.VINYL_LABEL_FRACTION
import moe.ouom.neriplayer.ui.screen.nowplaying.vinyl.VinylArm
import moe.ouom.neriplayer.ui.screen.nowplaying.vinyl.VinylMotion
import moe.ouom.neriplayer.ui.screen.nowplaying.vinyl.VinylPlayer
import moe.ouom.neriplayer.ui.screen.nowplaying.vinyl.VinylSpin
import moe.ouom.neriplayer.ui.effect.LocalSystemPowerPressure
import moe.ouom.neriplayer.ui.effect.SystemPowerPressure
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 一帧一帧看真的封面面板：换歌的时候不能闪、不能空，也不能再渐变一遍 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalSharedTransitionApi::class)
class NowPlayingCoverStageTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val mod = GestureFixture()
    // 解码过的封面在整个进程里共用，每个用例换一批歌才不会互相影响
    private val batch = batches.incrementAndGet()
    private val songs = COVERS.keys.mapIndexed { index, name ->
        SongItem(batch * 10L + index, name, "artist", "album", 0L, 180_000L, "https://covers.test/$batch/$name")
    }
    private var song by mutableStateOf(songs[1])
    private val asked = mutableListOf<String>()

    /** 每次要的是哪张封面、边长多少 */
    private val sizes = mutableListOf<Pair<String, Int>>()

    /** 假的封面原图有多大 */
    private var pictureSide = 64

    @Before
    fun answerWithPlainColors() = Coil.setImageLoader(
        ImageLoader.Builder(ApplicationProvider.getApplicationContext()).components {
            add { chain ->
                val name = chain.request.data.toString().substringAfterLast('/')
                asked += name
                sizes += name to ((chain.size.width as? Dimension.Pixels)?.px ?: -1)
                val bitmap = Bitmap.createBitmap(pictureSide, pictureSide, Bitmap.Config.ARGB_8888).apply { eraseColor(COVERS.getValue(name)) }
                SuccessResult(BitmapDrawable(chain.request.context.resources, bitmap), chain.request, DataSource.MEMORY)
            }
        }.build()
    )

    @After
    fun putTheLoaderBack() = Coil.reset()

    private val stepped = mutableListOf<Boolean>()
    private val queueSongs = MutableStateFlow(songs)

    /** 队列放到第几首。用例换歌时不改它，就和真的换歌那一下一样，歌先到，序号后到 */
    private val position = MutableStateFlow(1)
    private val order = object : CoverQueue {
        override val index: StateFlow<Int> = position
        override fun beside(song: SongItem, distance: Int): QueuedSong? {
            val queue = queueSongs.value
            val exact = position.value.takeIf { queue.getOrNull(it) == song }
            val from = exact ?: queue.indexOf(song).takeIf { it >= 0 } ?: return null
            return queue.getOrNull(from + distance)?.let { QueuedSong(it, exact?.plus(distance), null) }
        }
    }
    private val requested = MutableStateFlow(false)
    private val playing = MutableStateFlow(false)
    private val spin = VinylSpin()
    private val arm = VinylArm()

    private var inRoom = false
    private val picked = mutableListOf<Pair<String, Int>>()
    private val shared = SharedCoverFlightState()
    private lateinit var lyricsFlight: NowPlayingLyricsCoverFlight
    private lateinit var covers: NowPlayingCoverOwner

    private fun pick(from: SongItem, distance: Int): Boolean {
        if (inRoom) picked += from.name to distance
        return inRoom
    }

    /**
     * [byMod] 为 false 时没有模组，由应用自己换歌；[flights] 为 true 时也接上飞去小播放条和歌词页的两段转场；
     * [panel] 是放封面的那一栏有多宽，封面自己宽 [cover]；[preview] 为 true 时也接上封面大图
     */
    private fun show(
        motion: ModCoverMotion? = null, vinyl: Boolean = false, flights: Boolean = false, byMod: Boolean = !vinyl, panel: Dp = 300.dp,
        cover: Dp = 120.dp, preview: Boolean = false
    ) {
        val queue = object : NowPlayingPlaybackSource by PlayerManagerNowPlayingPlaybackSource {
            override val currentQueueFlow: StateFlow<List<SongItem>> = queueSongs
            override val playbackControlPlayingFlow: StateFlow<Boolean> = requested
            override val isPlayingFlow: StateFlow<Boolean> = playing
            override fun hasSongBeside(song: SongItem, distance: Int) = true
            override fun next() { stepped += true }
            override fun previous() { stepped += false }
        }
        val switch = CoverSongSwitch(queue, ::pick)
        val style = VinylPlayer({ }, spin, arm).takeIf { vinyl }
        composeRule.setContent {
            val owner = rememberNowPlayingCoverOwner().also { covers = it }
            lyricsFlight = rememberNowPlayingLyricsCoverFlight(updateTransition(false, label = "lyrics"))
            MaterialTheme(lightColorScheme(primaryContainer = Color.Yellow, onPrimaryContainer = Color.Yellow)) {
                CompositionLocalProvider(
                    LocalNowPlayingPlaybackSource provides queue,
                    LocalCoverQueue provides order,
                    LocalCoverSongSwitch provides switch,
                    LocalVinylPlayer provides style,
                    LocalSharedCoverFlight provides shared.takeIf { flights },
                    LocalModGestures provides mod.gestures(GestureArea.Cover to GestureKind.Drag).takeIf { byMod },
                    LocalSystemPowerPressure provides SystemPowerPressure(powerSaveMode = false, thermalThrottling = false),
                    LocalModVisuals provides ModVisuals(ModAppearance(coverMotion = motion), NoWatch)
                ) {
                    Box(Modifier.requiredSize(300.dp, 160.dp).background(Color.Black).testTag("page"), Alignment.Center) {
                        SharedTransitionLayout {
                            AnimatedVisibility(visible = true) {
                                val key = song.playbackVisualKeyAliases().first()
                                NowPlayingCoverPanel(
                                    owner, buildNowPlayingCoverSource(song.coverUrl, key, listOf(key), 0L, 0L, song), song, null, false,
                                    this@SharedTransitionLayout, this@AnimatedVisibility, false, false, null, {},
                                    Modifier.size(panel, 160.dp), preferredSize = cover,
                                    coverFlight = lyricsFlight.takeIf { flights }
                                )
                                if (flights) NowPlayingLyricsCoverFlightLayer(lyricsFlight) { Box(it) }
                                if (preview) NowPlayingCoverPreviewHost(covers, key, song.coverUrl, song.name, false) { }
                            }
                        }
                    }
                }
            }
        }
        // 备封面要等一会儿，图又在别的线程上解码
        repeat(20) {
            composeRule.mainClock.advanceTimeBy(100L)
            Thread.sleep(10L)
            composeRule.waitForIdle()
        }
    }

    /** 画面中间那一行从左到右出现过哪些颜色 */
    private fun row(): List<Int> {
        val page = composeRule.onNodeWithTag("page").fetchSemanticsNode().boundsInRoot
        return composeRule.runOnUiThread {
            val view = composeRule.activity.window.decorView
            val shot = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
            val top = IntArray(2).also(view.findViewById<View>(android.R.id.content)::getLocationInWindow)[1]
            (page.left.toInt() until page.right.toInt()).map { shot.getPixel(it, top + page.center.y.toInt()) }
        }
    }

    private fun flickLeft() = composeRule.onNodeWithTag("page").performTouchInput {
        swipe(center, center + Offset(-90f * density, 0f), durationMillis = 100)
    }

    /** 每一帧的颜色都要能认出是哪张封面：暗下去和反光都不改变颜色，只有两张混在一起才会。封面边上抗锯齿的那一两个点不算 */
    private fun assertPlain(frame: Int, pixels: List<Int>) = pixels.windowed(MIXED_RUN).forEach { run ->
        assertTrue("frame $frame shows ${run.map(Integer::toHexString)}", run.any { pixel ->
            listOf(Argb.red(pixel), Argb.green(pixel), Argb.blue(pixel)).sorted().let { (low, middle) -> middle - low < 40 }
        })
    }

    @Test
    fun theNextCoverComesInUnderTheFingerAndStays() {
        show()
        assertEquals("the current cover and the one on each side", setOf("red", "green", "blue"), asked.toSet())
        assertEquals(COVERS["green"], row().let { it[it.size / 2] })

        composeRule.mainClock.autoAdvance = false
        flickLeft()
        repeat(60) { frame ->
            if (frame == 6) song = songs[2]
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.waitForIdle()
            assertPlain(frame, row())
        }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        val rest = row()
        assertEquals(COVERS["blue"], rest[rest.size / 2])
        assertTrue("only one cover is left", rest.none { it == COVERS["green"] || it == COVERS["red"] })
        assertEquals("the cover that was prepared is not decoded again", 1, asked.count { it == "blue" })
    }

    /** 没有装模组，也没有换样式：左右拖封面就换歌，松手以后旁边那张接着滑到中间 */
    @Test
    fun theAppItselfChangesTheSongWhenItsCoverIsDragged() {
        show(byMod = false)
        val rest = row()
        assertEquals(COVERS["green"], rest[rest.size / 2])
        assertTrue("the covers beside it are not seen at rest", rest.none { it == COVERS["red"] || it == COVERS["blue"] })

        composeRule.mainClock.autoAdvance = false
        flickLeft()
        repeat(60) { frame ->
            if (frame == 6) song = songs[2]
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.waitForIdle()
            assertPlain(frame, row())
        }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertEquals(listOf(true), stepped)
        assertEquals(COVERS["blue"], row().let { it[it.size / 2] })
        assertEquals("nothing is decoded twice", 1, asked.count { it == "blue" })
    }

    @Test
    fun anUnpreparedCoverWaitsBehindItsPlaceholder() {
        show()
        composeRule.mainClock.autoAdvance = false
        flickLeft()
        repeat(6) { composeRule.mainClock.advanceTimeByFrame() }
        song = SongItem(99L, "violet", "artist", "album", 0L, 180_000L, null)
        repeat(40) {
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.waitForIdle()
        }
        assertEquals(Argb.YELLOW, row().let { it[it.size / 2] })
    }

    @Test
    fun theOtherCoversAreOnlySeenAtRestInTheStyleThatShowsThem() {
        // 没有硬件加速的画布会把半透明的图层裁在原来的位置上，所以这里用不透明的样子
        show(ModCoverMotion(poses = listOf(ModCoverPose(at = 1f, x = 0.9f, scale = 0.8f))))
        val rest = row()
        assertEquals("one on each side", listOf(COVERS["red"], COVERS["green"], COVERS["blue"]), rest.filter { it in COVERS.values }.distinct())
        assertEquals(COVERS["green"], rest[rest.size / 2])
    }

    @Test
    fun theVinylStyleSlidesTheWholeRecordAndShowsTheCoverAsItsLabel() {
        show(vinyl = true)
        val rest = row()
        assertEquals(COVERS["green"], rest[rest.size / 2])
        assertTrue("the cover is a label, the record around it is dark", rest.count { it == COVERS["green"] } in 60..90)
        assertTrue("no other record is seen at rest", rest.none { it == COVERS["red"] || it == COVERS["blue"] })

        composeRule.mainClock.autoAdvance = false
        flickLeft()
        repeat(60) { frame ->
            if (frame == 6) song = songs[2]
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.waitForIdle()
        }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertEquals("the app changed the song itself", listOf(true), stepped)
        assertTrue(mod.told.isEmpty())
        val end = row()
        assertEquals(COVERS["blue"], end[end.size / 2])
        assertTrue("only one record is left", end.none { it == COVERS["green"] || it == COVERS["red"] })
    }

    /** 横屏时唱片只在自己那一栏里滑，边上要慢慢隐去，不能齐齐切掉 */
    @Test
    @Config(qualifiers = "w640dp-h360dp-land")
    fun aRecordFadesOutAtTheSidesInsteadOfBeingCut() {
        show(vinyl = true)
        val label = row().count { it == COVERS["green"] }
        assertTrue("nothing is faded at rest: $label", label in 60..90)
        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag("page").performTouchInput {
            down(center)
            // 拖到标签有一半进了要隐去的那一段，少了就只碰到它的边，看不出有没有淡
            repeat(3) { moveBy(Offset(-42f * density, 0f)) }
        }
        runFor(100)
        // 唱片本身是灰的，只看标签上的绿色。圆的边缘上那一两个点本来就半透明，不算
        val greens = row().withIndex().filter { (_, pixel) -> Argb.green(pixel) - Argb.red(pixel) >= 5 }.drop(2).dropLast(2)
        val faded = greens.filter { it.index < SIDE_FADE }
        assertTrue("the label is on its way out: $greens", faded.size > 20 && greens.size > faded.size + 10)
        faded.forEach { (x, pixel) -> assertEquals("$x pixels from the edge", 255f * (x + 0.5f) / SIDE_FADE, Argb.green(pixel).toFloat(), 4f) }
        assertTrue("nothing is taken from the rest of it", greens.drop(faded.size).all { it.value == COVERS["green"] })
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land")
    fun aCoverFadesOutAtTheSidesAsWell() {
        // 没有硬件加速的画布会把半透明的封面裁在原来的位置上，所以让这一栏和封面一样宽，淡出就在封面自己的范围里
        show(byMod = false, panel = 120.dp)
        assertEquals("nothing is faded at rest", 120, row().count { it == COVERS["green"] })
        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag("page").performTouchInput {
            down(center)
            repeat(3) { moveBy(Offset(-20f * density, 0f)) }
        }
        runFor(100)
        val greens = row().map(Argb::green).dropWhile { it < 5 }.takeWhile { it >= 5 }
        assertTrue("the cover is on its way out: $greens", greens.size > 20)
        assertTrue("it starts out of nothing: $greens", greens.first() < 128)
        assertTrue("and gets clearer towards the middle: $greens", greens.take(20).zipWithNext().all { (a, b) -> b >= a - 2 })
    }

    /** 封面转开以后看得到它的侧面，停着时没有 */
    @Test
    fun aCoverTurnsAwayAndShowsItsSide() {
        show(byMod = false)
        assertEquals("flat at rest", 120, row().count { it == COVERS["green"] })
        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag("page").performTouchInput {
            down(center)
            repeat(3) { moveBy(Offset(-18f * density, 0f)) }
        }
        runFor(300)
        val turned = row().map { Argb.green(it) - Argb.red(it) }.dropWhile { it < 60 }.takeWhile { it >= 60 }
        assertTrue("smaller and turned: ${turned.size}", turned.size in 60..105)
        assertTrue("the far edge is in the shade: $turned", turned.first() < 170)
        assertTrue("so is the side of the cover: $turned", turned.takeLast(2).all { it < 170 })
        assertTrue("with the bright face between them: $turned", turned.max() > 200)

        composeRule.onNodeWithTag("page").performTouchInput { cancel() }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertEquals("flat again", 120, row().count { it == COVERS["green"] })
    }

    @Test
    fun theSidesFadeOnlyWhileACoverIsOnItsWay() {
        assertEquals(0f, coverSideFade(0f), 0f)
        assertEquals(0f, coverSideFade(-3f), 0f)
        assertEquals(1f, coverSideFade(0.5f), 0f)
        assertEquals(1f, coverSideFade(1.9f), 0f)
        assertTrue(coverSideFade(2.02f) in 0.1f..0.9f)
    }

    private fun runFor(millis: Int) = repeat(millis / 16) {
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
    }

    @Test
    fun theRecordTurnsWhileThereIsSoundAndRestsWhenPausedOrStuck() {
        show(vinyl = true)
        composeRule.mainClock.autoAdvance = false
        runFor(500)
        assertEquals("nothing plays yet", 0f, spin.angle, 0f)
        assertEquals("the arm is lifted", 1f, arm.lift.value, 0f)

        requested.value = true
        runFor(1_500)
        assertEquals("play was pressed, but the song is still loading", 0f, spin.angle, 0f)
        assertEquals("no sound, no needle", 1f, arm.lift.value, 0f)

        playing.value = true
        runFor(3_000)
        val before = spin.angle
        assertTrue("it turns: $before", before > 20f)
        assertEquals("the needle is down", 0f, arm.lift.value, 0.01f)

        playing.value = false
        runFor(500)
        assertTrue("a short wait changes nothing", spin.angle > before + 5f)
        assertEquals(0f, arm.lift.value, 0.01f)
        runFor(2_000)
        val stuck = spin.angle
        runFor(300)
        assertEquals("a long one stops it", stuck, spin.angle, 0f)
        assertEquals(1f, arm.lift.value, 0.01f)

        playing.value = true
        runFor(1_000)
        assertTrue("it goes on by itself", spin.angle > stuck)
        requested.value = false
        playing.value = false
        runFor(1_500)
        val paused = spin.angle
        runFor(300)
        assertEquals(paused, spin.angle, 0f)
        assertEquals(1f, arm.lift.value, 0.01f)
    }

    /** 封面大图盖住了整页，后面的唱片一直转只会费电。关掉时从停下的地方接着转，速度也不变 */
    @Test
    fun theRecordRestsBehindTheFullScreenCoverAndGoesOnAfterwards() {
        show(vinyl = true, preview = true)
        composeRule.mainClock.autoAdvance = false
        requested.value = true
        playing.value = true
        runFor(3_000)
        val key = song.playbackVisualKeyAliases().first()
        val opened = spin.angle
        composeRule.runOnIdle { covers.openPreview(key, song.coverUrl) }
        runFor(300)
        assertEquals("still turning while the picture fades in", opened + 5.4f, spin.angle, 1.2f)
        runFor(2_000)
        val hidden = spin.angle
        runFor(2_000)
        assertEquals("nobody can see it", hidden, spin.angle, 0f)

        composeRule.runOnIdle { covers.closePreview() }
        runFor(160)
        assertEquals("at full speed from the first moment on", hidden + 2.9f, spin.angle, 1.2f)
    }

    /** 上一首已经从队列里拿掉了，再往回拖就不该又见到它 */
    @Test
    fun aRemovedSongIsNotShownAgainBesideTheRecord() {
        song = songs[0]
        show(vinyl = true)
        composeRule.mainClock.autoAdvance = false
        song = songs[1]
        runFor(2_000)
        queueSongs.value = songs.drop(1)
        runFor(500)
        composeRule.onNodeWithTag("page").performTouchInput {
            down(center)
            moveBy(Offset(60f * density, 0f))
        }
        runFor(100)
        assertTrue("${COVERS.keys.first()} is gone", row().none { it == COVERS["red"] })
    }

    /** 连着按两次下一首：第一张才滑出去一点，不能因为又换了歌就突然不见 */
    @Test
    fun skippingTwiceKeepsTheFirstRecordUntilItIsGone() {
        song = songs[0]
        show(vinyl = true)
        composeRule.mainClock.autoAdvance = false
        song = songs[1]
        runFor(48)
        assertTrue("the first record is still there", row().any { it == COVERS["red"] })
        song = songs[2]
        runFor(32)
        assertTrue("and stays while it slides out", row().any { it == COVERS["red"] })
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        val end = row()
        assertEquals(COVERS["blue"], end[end.size / 2])
        assertTrue("only one record is left", end.none { it == COVERS["red"] || it == COVERS["green"] })
    }

    /** 房间里的队列别人随时会改，只说「下一首」的话，放出来的可能不是滑到中间的那张 */
    @Test
    fun inARoomTheRecordThatWasSeenIsTheOneAskedFor() = assertAsksForWhatWasSeen(vinyl = true)

    @Test
    fun inARoomTheCoverThatWasSeenIsTheOneAskedFor() = assertAsksForWhatWasSeen(vinyl = false)

    private fun assertAsksForWhatWasSeen(vinyl: Boolean) {
        inRoom = true
        song = songs[0]
        show(vinyl = vinyl, byMod = false)
        composeRule.mainClock.autoAdvance = false
        flickLeft()
        runFor(80)
        flickLeft()
        runFor(80)
        assertEquals("the room has not answered yet", listOf("red" to 1, "red" to 2), picked)
        song = songs[2]
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        flickLeft()
        assertEquals("blue" to 1, picked.last())
        assertTrue("never just next", stepped.isEmpty())
    }

    /** 同一首歌在队列里挨着排了两次：换到第二次以后，旁边的是它后面那首，再拖一次也只走一首 */
    @Test
    fun theSameSongTwiceInARowIsTwoCards() {
        inRoom = true
        queueSongs.value = listOf(songs[0], songs[0], songs[1])
        position.value = 0
        song = songs[0]
        show(byMod = false)
        composeRule.mainClock.autoAdvance = false
        flickLeft()
        runFor(80)
        position.value = 1
        runFor(600)
        flickLeft()
        settle(480)
        assertEquals("one step from where the queue is now", listOf("red" to 1, "red" to 1), picked)
        assertEquals("and it is the next song that came in", COVERS["green"], row().let { it[it.size / 2] })
        position.value = 2
        song = songs[1]
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertEquals(COVERS["green"], row().let { it[it.size / 2] })
    }

    /** 刚换完歌马上接着拖：平时要等三分之一秒才去备旁边那张，这时现在就得有 */
    @Test
    fun aDragDoesNotWaitForTheCoverBesideIt() {
        show(byMod = false)
        composeRule.mainClock.autoAdvance = false
        position.value = 2
        song = songs[2]
        runFor(100)
        assertTrue("the page itself comes first: $asked", "violet" !in asked)
        composeRule.onNodeWithTag("page").performTouchInput {
            down(center)
            repeat(2) { moveBy(Offset(-30f * density, 0f)) }
        }
        runFor(64)
        assertTrue("it is on its way now: $asked", "violet" in asked)
        composeRule.onNodeWithTag("page").performTouchInput { cancel() }
    }

    /** 只有两首歌来回放时，左右两边是同一张封面 */
    @Test
    fun theSameCoverOnBothSidesIsDecodedOnce() {
        queueSongs.value = listOf(songs[0], songs[1], songs[0])
        show(byMod = false)
        assertEquals(1, asked.count { it == "red" })
    }

    /** 按下一首、自动放到下一首时封面不滑动，还是原地渐变，只是旁边备好的那张不用再解码一遍 */
    @Test
    fun aSongThatChangesByItselfFadesToTheCoverThatWasReady() {
        show(byMod = false)
        val greens = asked.count { it == "green" }
        composeRule.mainClock.autoAdvance = false
        position.value = 2
        song = songs[2]
        val middle = (0 until 25).map {
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.waitForIdle()
            row().let { it[it.size / 2] }
        }
        val mixed = middle.dropWhile { it == COVERS["green"] }.takeWhile { it != COVERS["blue"] }
        // 没有备好时也是这样渐变：220 毫秒，每 16 毫秒看一眼，两种颜色混着的正好有 12 帧
        assertEquals("it fades from one to the other as slowly as ever: ${middle.map(Integer::toHexString)}", 12, mixed.size)
        assertTrue("a little more of the new one in every frame", mixed.zipWithNext().all { (a, b) -> Argb.blue(b) > Argb.blue(a) && Argb.green(b) <= Argb.green(a) })
        assertEquals(COVERS["blue"], middle.last())
        repeat(10) {
            runFor(100)
            Thread.sleep(10L)
        }
        assertEquals("the cover that was ready is the one that is shown", 1, asked.count { it == "blue" })
        assertEquals("and the one that was left stays ready beside it", greens, asked.count { it == "green" })
    }

    @Test
    @Config(qualifiers = "+xxxhdpi")
    fun aCoverIsLoadedAsBigAsItIsShown() {
        show(byMod = false)
        assertEquals(setOf(480), sizes.map { it.second }.toSet())
    }

    /** 唱片中间的标签比整张唱片小得多，照整张的大小解码，三张封面白占一倍多的内存 */
    @Test
    @Config(qualifiers = "+xxxhdpi")
    fun aRecordLoadsItsCoverAsBigAsItsLabel() {
        show(vinyl = true)
        assertEquals("three covers", setOf("red", "green", "blue"), sizes.map { it.first }.toSet())
        assertEquals(setOf((480 * VINYL_LABEL_FRACTION).roundToInt()), sizes.map { it.second }.toSet())
    }

    /** 封面在别的线程上解码，走 [millis] 这么久，中间也真的等一等 */
    private fun settle(millis: Int = 1_000) = repeat(10) {
        runFor(millis / 10)
        Thread.sleep(10L)
        composeRule.waitForIdle()
    }

    /** 停着时看不到旁边两张，内存小的手机不为它们多占几兆；手指一放上来就换成清楚的 */
    @Test
    @Config(qualifiers = "+xxxhdpi")
    fun aSmallPhoneOnlyLoadsTheBigCoversWhenAFingerIsDown() {
        // 2 GB 和 4 GB 手机的默认值，系统并不把它们算作低内存设备
        phoneMemory().setMemoryClass(192)
        pictureSide = 640
        show(byMod = false, cover = 160.dp)
        composeRule.mainClock.autoAdvance = false
        assertEquals("a small copy of each side", setOf("red" to 512, "green" to 640, "blue" to 512), sizes.toSet())

        sizes.clear()
        val page = composeRule.onNodeWithTag("page")
        // 比长按短，不然会打开大图
        page.performTouchInput { down(center) }
        settle(160)
        assertEquals("sharp before anything moves", setOf("red" to 640, "blue" to 640), sizes.toSet())
        page.performTouchInput { cancel() }
        settle()
        page.performTouchInput { down(center) }
        settle(160)
        assertEquals("they were let go while nobody touched the cover", 2, sizes.count { it == "blue" to 640 })
        page.performTouchInput { cancel() }
        settle()

        sizes.clear()
        flickLeft()
        repeat(60) { frame ->
            if (frame == 6) song = songs[2]
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.waitForIdle()
            assertPlain(frame, row())
        }
        settle()
        assertEquals(COVERS["blue"], row().let { it[it.size / 2] })
        assertTrue("the cover in the middle is the sharp one: $sizes", "blue" to 640 in sizes)
    }

    @Test
    @Config(qualifiers = "+xxxhdpi")
    fun aPhoneWithRoomKeepsTheCoversBesideTheCurrentOneSharp() {
        phoneMemory().setMemoryClass(256)
        pictureSide = 640
        show(byMod = false, cover = 160.dp)
        assertEquals(setOf("red" to 640, "green" to 640, "blue" to 640), sizes.toSet())
    }

    private fun phoneMemory() = shadowOf(ApplicationProvider.getApplicationContext<Application>().getSystemService(ActivityManager::class.java))

    /** 唱片边滑边滚，滑到一半就关掉播放页或者打开歌词，封面要从看到的那个角度飞走 */
    @Test
    fun aCoverLeavesARecordOnItsWayAtTheAngleItHasThere() {
        show(vinyl = true, flights = true)
        runBlocking { shared.progress.snapTo(1f) }
        shared.reportSource(Rect(16f, 700f, 64f, 748f), 8f, null)
        val rest = requireNotNull(shared.currentFrame())
        assertEquals(0f, rest.turn, 0.01f)
        assertEquals(0f, lyricsFlight.turn, 0.01f)

        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag("page").performTouchInput {
            down(center)
            repeat(3) { moveBy(Offset(-20f * density, 0f)) }
        }
        runFor(300)
        val frame = requireNotNull(shared.currentFrame())
        // 从看到的位置倒推滑过了几张：抓着时整排退后一点，滑过一张标签滚 70 度
        val moved = (rest.bounds.center.x - frame.bounds.center.x) / (rest.bounds.width / VINYL_LABEL_FRACTION) / 0.95f
        val pose = CoverPose()
        val slid = (0..100).minBy { step -> VinylMotion.pose(step / 100f, pose); abs(pose.x - moved) } / -100f
        assertTrue("the record is on its way: $slid", slid < -0.15f)
        assertEquals(70f * slid, frame.turn, 2f)
        assertEquals(70f * slid, lyricsFlight.turn, 2f)
    }

    /** 从列表里隔着一首点过来，还没滑完就往回拖：松手会换到队列里的上一首，看到的就得是它 */
    @Test
    fun aRecordCaughtOnItsWayShowsTheSongThatWouldReallyPlay() {
        song = songs[0]
        show(vinyl = true)
        composeRule.mainClock.autoAdvance = false
        song = songs[2]
        runFor(64)
        composeRule.onNodeWithTag("page").performTouchInput {
            down(center)
            repeat(2) { moveBy(Offset(30f * density, 0f)) }
        }
        repeat(20) {
            runFor(32)
            Thread.sleep(10L)
        }
        val held = row()
        assertTrue("the song before it in the queue", held.any { it == COVERS["green"] })
        assertTrue("not the one that was left", held.none { it == COVERS["red"] })
    }

    private object NoWatch : ModEffectWatch {
        override suspend fun begin(effect: OwnedEffect) = false
        override fun finish(effect: OwnedEffect, passed: Boolean) = Unit
        override fun stop(effect: OwnedEffect, reason: String) = Unit
    }

    private companion object {
        val batches = AtomicLong()
        const val MIXED_RUN = 4

        /** 封面在两侧多宽的一段里隐去 */
        const val SIDE_FADE = 56
        val COVERS = mapOf("red" to Argb.RED, "green" to Argb.GREEN, "blue" to Argb.BLUE, "violet" to 0xFF8000FF.toInt())
    }
}
