package moe.ouom.neriplayer.ui.screen.nowplaying.cover

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as Argb
import android.graphics.drawable.BitmapDrawable
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import coil.Coil
import coil.ImageLoader
import coil.decode.DataSource
import coil.request.SuccessResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import moe.ouom.neriplayer.data.identity.playbackVisualKeyAliases
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.manifest.GestureArea
import moe.ouom.neriplayer.mod.manifest.GestureKind
import moe.ouom.neriplayer.mod.manifest.ModCoverMotion
import moe.ouom.neriplayer.mod.manifest.ModCoverPose
import moe.ouom.neriplayer.mod.ui.ModAppearance
import moe.ouom.neriplayer.mod.ui.OwnedEffect
import moe.ouom.neriplayer.ui.playback.gesture.GestureFixture
import moe.ouom.neriplayer.ui.playback.gesture.LocalModGestures
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalModVisuals
import moe.ouom.neriplayer.ui.playback.visual.mod.ModEffectWatch
import moe.ouom.neriplayer.ui.playback.visual.mod.ModVisuals
import moe.ouom.neriplayer.ui.screen.nowplaying.LocalNowPlayingPlaybackSource
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingPlaybackSource
import moe.ouom.neriplayer.ui.screen.nowplaying.PlayerManagerNowPlayingPlaybackSource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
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
    private val songs = COVERS.keys.mapIndexed { index, name ->
        SongItem(index + 1L, name, "artist", "album", 0L, 180_000L, "https://covers.test/$name")
    }
    private var song by mutableStateOf(songs[1])
    private val asked = mutableListOf<String>()

    @Before
    fun answerWithPlainColors() = Coil.setImageLoader(
        ImageLoader.Builder(ApplicationProvider.getApplicationContext()).components {
            add { chain ->
                val name = chain.request.data.toString().substringAfterLast('/')
                asked += name
                val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(COVERS.getValue(name)) }
                SuccessResult(BitmapDrawable(chain.request.context.resources, bitmap), chain.request, DataSource.MEMORY)
            }
        }.build()
    )

    @After
    fun putTheLoaderBack() = Coil.reset()

    private fun show(motion: ModCoverMotion? = null) {
        val queue = object : NowPlayingPlaybackSource by PlayerManagerNowPlayingPlaybackSource {
            override val currentQueueFlow: StateFlow<List<SongItem>> = MutableStateFlow(songs)
        }
        composeRule.setContent {
            val owner = rememberNowPlayingCoverOwner()
            MaterialTheme(lightColorScheme(primaryContainer = Color.Yellow, onPrimaryContainer = Color.Yellow)) {
                CompositionLocalProvider(
                    LocalNowPlayingPlaybackSource provides queue,
                    LocalSongBeside provides { from, distance -> songs.getOrNull(songs.indexOf(from) + distance) },
                    LocalModGestures provides mod.gestures(GestureArea.Cover to GestureKind.Drag),
                    LocalModVisuals provides ModVisuals(ModAppearance(coverMotion = motion), NoWatch)
                ) {
                    Box(Modifier.requiredSize(300.dp, 160.dp).background(Color.Black).testTag("page"), Alignment.Center) {
                        SharedTransitionLayout {
                            AnimatedVisibility(visible = true) {
                                val key = song.playbackVisualKeyAliases().first()
                                NowPlayingCoverPanel(
                                    owner, buildNowPlayingCoverSource(song.coverUrl, key, listOf(key), 0, 0L, 0L, song), song, null, false,
                                    this@SharedTransitionLayout, this@AnimatedVisibility, false, false, null, {},
                                    Modifier.size(300.dp, 160.dp), preferredSize = 120.dp
                                )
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

    /** 每一帧的颜色都要能认出是哪张封面，淡出时只会变暗，不会混进第二种。封面边上抗锯齿的那一两个点不算 */
    private fun assertPlain(frame: Int, pixels: List<Int>) = pixels.windowed(MIXED_RUN).forEach { run ->
        assertTrue("frame $frame shows ${run.map(Integer::toHexString)}", run.any { pixel ->
            listOf(Argb.red(pixel), Argb.green(pixel), Argb.blue(pixel)).sortedDescending()[1] < 40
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

    private object NoWatch : ModEffectWatch {
        override suspend fun begin(effect: OwnedEffect) = false
        override fun finish(effect: OwnedEffect, passed: Boolean) = Unit
        override fun stop(effect: OwnedEffect, reason: String) = Unit
    }

    private companion object {
        const val MIXED_RUN = 4
        val COVERS = mapOf("red" to Argb.RED, "green" to Argb.GREEN, "blue" to Argb.BLUE, "violet" to 0xFF8000FF.toInt())
    }
}
