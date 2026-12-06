package moe.ouom.neriplayer.ui.screen.nowplaying.cover

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import coil.Coil
import coil.ImageLoader
import java.io.File
import moe.ouom.neriplayer.util.media.RetainedPlaybackCoverBitmapCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-560dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalSharedTransitionApi::class)
class NowPlayingCoverHighDensityRenderingTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun portraitCoverOnQhdPhoneIsDrawnFromABitmapAtItsOnScreenSize() {
        assertCoverDrawnAtOnScreenSize(sourceWidth = 1200, sourceHeight = 1200)
    }

    @Test
    fun landscapeVideoCoverOnQhdPhoneFillsTheSquareCoverAtItsOnScreenSize() {
        // 视频封面经 Coil 按 FILL 解码为约 1842×1036，按长边限制会只剩 1036×583 再被裁剪放大
        assertCoverDrawnAtOnScreenSize(sourceWidth = 1920, sourceHeight = 1080)
    }

    private fun assertCoverDrawnAtOnScreenSize(sourceWidth: Int, sourceHeight: Int) {
        val directory = File(context.cacheDir, "now-playing-high-density-${System.nanoTime()}")
        check(directory.mkdir())
        val savedLoader = Coil.imageLoader(context)
        val loader = ImageLoader.Builder(context).memoryCache(null).diskCache(null).build()
        val songKey = directory.name
        try {
            val coverUrl = writeCover(File(directory, "cover.png"), sourceWidth, sourceHeight)
            Coil.setImageLoader(loader)
            lateinit var owner: NowPlayingCoverOwner
            val source = NowPlayingCoverSource(coverUrl, songKey, emptyList(), "high-density", "cover")
            composeRule.setContent {
                owner = rememberNowPlayingCoverOwner()
                MaterialTheme {
                    Box(Modifier.fillMaxSize()) {
                        SharedTransitionLayout {
                            AnimatedVisibility(visible = true) {
                                NowPlayingCoverPanel(
                                    owner, source, null, null, false,
                                    this@SharedTransitionLayout, this@AnimatedVisibility,
                                    false, false, null, {}, Modifier.fillMaxSize()
                                )
                            }
                        }
                    }
                }
            }

            composeRule.waitUntil(timeoutMillis = 10_000L) {
                composeRule.runOnIdle { owner.displayedFrame?.decodedBitmap != null }
            }
            composeRule.runOnIdle {
                // 411dp 竖屏封面约 296dp，3.5x 下约 1036px；旧实现固定缩到 512
                val displayed = checkNotNull(owner.displayedFrame?.decodedBitmap)
                assertTrue("主封面位图 ${displayed.width}px 必须接近屏幕上的边长", displayed.width in 980..1100)
                assertEquals("封面区域是正方形，短边也要达到屏上边长", displayed.width, displayed.height)
                assertEquals(displayed.width, owner.displayedFrame?.decodedTargetPx)
                val handoff = checkNotNull(RetainedPlaybackCoverBitmapCache.getExact(songKey, coverUrl))
                assertEquals("交接给迷你播放器的副本保持 512", 512, handoff.bitmap.width)
                assertEquals(512, handoff.bitmap.height)
            }
            assertTrue(
                "解码后的封面必须实际挂载在面板上",
                composeRule.onAllNodes(hasContentDescription("cover"), useUnmergedTree = true)
                    .fetchSemanticsNodes().isNotEmpty()
            )
        } finally {
            try {
                Coil.setImageLoader(savedLoader)
                loader.shutdown()
            } finally {
                check(directory.deleteRecursively())
            }
        }
    }

    private fun writeCover(file: File, width: Int, height: Int): String {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.MAGENTA)
            file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
        return Uri.fromFile(file).toString()
    }
}
