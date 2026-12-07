package moe.ouom.neriplayer.ui.screen.nowplaying.cover

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import coil.compose.AsyncImagePainter
import coil.decode.DataSource
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.util.media.RetainedPlaybackCoverBitmapCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalCoroutinesApi::class)
class NowPlayingCoverDisplayResolutionTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `display target follows the on-screen size up to the high density cap`() {
        assertEquals(980, nowPlayingCoverDisplayTargetPx(980))
        assertEquals(1036, nowPlayingCoverDisplayTargetPx(1036))
        assertEquals(1440, nowPlayingCoverDisplayTargetPx(4000))
        assertEquals(1, nowPlayingCoverDisplayTargetPx(0))
        assertEquals(512, NowPlayingCoverHandoffMaxDimensionPx)
    }

    @Test
    fun `display frame keeps the on-screen size while the handoff copy stays at 512`() = runTest {
        val decoder = OffMainDecoder()
        val owner = NowPlayingCoverOwner(this, decodeContext = decoder.dispatcher)
        val key = uniqueKey("display")
        val request = requireNotNull(owner.newRequest(coverUrl(key), key, "nowplaying-cover"))
        owner.presentation(request, key, emptyList())

        owner.completeDecodedFrame(request, request.frame, success(bitmap(1200, 1200)), 980)
        runCurrent()
        assertNull("缩放必须交给解码上下文，不能在回调里同步发布", owner.displayedFrame)
        decoder.drain(this)

        val displayed = requireNotNull(owner.displayedFrame)
        assertEquals(980, displayed.decodedBitmap?.width)
        assertEquals(980, displayed.decodedBitmap?.height)
        assertEquals(980, displayed.decodedTargetPx)
        val handoff = requireNotNull(RetainedPlaybackCoverBitmapCache.getExact(key, request.frame.coverUrl))
        assertEquals(512, handoff.bitmap.width)
        assertEquals(512, handoff.decodedTargetPx)
        assertEquals(request.frame.cacheKey, handoff.cacheKey)
        owner.close()
    }

    @Test
    fun `landscape video cover fills the square cover at the on-screen size`() = runTest {
        val decoder = OffMainDecoder()
        val owner = NowPlayingCoverOwner(this, decodeContext = decoder.dispatcher)
        val key = uniqueKey("landscape")
        val request = requireNotNull(owner.newRequest(coverUrl(key), key, "nowplaying-cover"))
        owner.presentation(request, key, emptyList())

        // 哔哩哔哩视频封面 1920×1080，3.5x 竖屏封面约 1036px；按长边限制只剩 1036×583，裁成正方形后被放大约 1.78 倍
        owner.completeDecodedFrame(request, request.frame, success(bandedBitmap(1920, 1080)), 1036)
        decoder.drain(this)

        val displayed = requireNotNull(owner.displayedFrame?.decodedBitmap).asAndroidBitmap()
        assertEquals(1036, displayed.width)
        assertEquals(1036, displayed.height)
        assertCenterCropped(displayed)
        val handoff = requireNotNull(RetainedPlaybackCoverBitmapCache.getExact(key, request.frame.coverUrl))
        assertEquals(512, handoff.bitmap.width)
        assertEquals(512, handoff.bitmap.height)
        assertCenterCropped(handoff.bitmap.asAndroidBitmap())
        owner.close()
    }

    @Test
    fun `coil fill output and portrait covers are center cropped without shrinking the short side`() {
        // AsyncImage 的 Crop 让 Coil 按 FILL 解码，1920×1080 在 1036 目标下先得到 1842×1036
        val coilFill = requireNotNull(decodeNowPlayingCover(bandedBitmap(1842, 1036), 1036))
        assertEquals(1036, coilFill.display.width)
        assertEquals(1036, coilFill.display.height)
        assertCenterCropped(coilFill.display.asAndroidBitmap())

        val portrait = requireNotNull(decodeNowPlayingCover(bandedBitmap(1080, 1920), 1036))
        assertEquals(1036, portrait.display.width)
        assertEquals(1036, portrait.display.height)
        assertCenterCropped(portrait.display.asAndroidBitmap())
        assertEquals(512, portrait.handoff.bitmap.width)
        assertEquals(512, portrait.handoff.bitmap.height)
    }

    @Test
    fun `display frame is capped and small sources are copied without upscaling`() = runTest {
        val decoder = OffMainDecoder()
        val owner = NowPlayingCoverOwner(this, decodeContext = decoder.dispatcher)
        val largeKey = uniqueKey("cap")
        val large = requireNotNull(owner.newRequest(coverUrl(largeKey), largeKey, "g1"))
        owner.presentation(large, largeKey, emptyList())
        owner.completeDecodedFrame(large, large.frame, success(bitmap(1600, 1600)), 2000)
        decoder.drain(this)
        assertEquals(1440, owner.displayedFrame?.decodedBitmap?.width)

        val smallKey = uniqueKey("small")
        val source = bitmap(300, 200)
        val small = requireNotNull(owner.newRequest(coverUrl(smallKey), smallKey, "g2"))
        owner.presentation(small, smallKey, emptyList())
        owner.completeDecodedFrame(small, small.frame, success(source), 980)
        decoder.drain(this)

        val displayed = requireNotNull(owner.displayedFrame?.decodedBitmap)
        assertEquals("小图只居中裁成正方形，不放大", 200, displayed.width)
        assertEquals(200, displayed.height)
        assertNotSame("显示帧必须独立于 Coil 的位图", source, displayed.asAndroidBitmap())
        val handoff = requireNotNull(RetainedPlaybackCoverBitmapCache.getExact(smallKey, small.frame.coverUrl))
        assertSame("不超过 512 的显示帧直接作为交接副本", displayed, handoff.bitmap)
        assertEquals(980, handoff.decodedTargetPx)

        val squareSource = bitmap(200, 200)
        val square = requireNotNull(decodeNowPlayingCover(squareSource, 980))
        assertEquals(200, square.display.width)
        assertNotSame("正方形小图同样要复制，不能直接持有 Coil 的位图", squareSource, square.display.asAndroidBitmap())
        owner.close()
    }

    @Test
    fun `a stale decode finishing after a newer request is never published`() = runTest {
        val decoder = OffMainDecoder()
        val owner = NowPlayingCoverOwner(this, decodeContext = decoder.dispatcher)
        val staleKey = uniqueKey("stale")
        val stale = requireNotNull(owner.newRequest(coverUrl(staleKey), staleKey, "g1"))
        owner.presentation(stale, staleKey, emptyList())
        owner.completeDecodedFrame(stale, stale.frame, success(bitmap(1200, 1200)), 980)
        runCurrent()

        val currentKey = uniqueKey("current")
        owner.newRequest(coverUrl(currentKey), currentKey, "g2")
        decoder.drain(this)

        assertNull(owner.displayedFrame)
        assertNull(owner.currentFailedRequest)
        assertNull(RetainedPlaybackCoverBitmapCache.getExact(staleKey, stale.frame.coverUrl))
        owner.close()
    }

    @Test
    fun `a smaller decode of the same request cannot replace a sharper frame`() = runTest {
        val decoder = OffMainDecoder()
        val owner = NowPlayingCoverOwner(this, decodeContext = decoder.dispatcher)
        val key = uniqueKey("sharper")
        val request = requireNotNull(owner.newRequest(coverUrl(key), key, "g1"))
        owner.presentation(request, key, emptyList())

        owner.completeDecodedFrame(request, request.frame, success(bitmap(1200, 1200)), 512)
        decoder.drain(this)
        assertEquals(512, owner.displayedFrame?.decodedBitmap?.width)
        owner.completeDecodedFrame(request, request.frame, success(bitmap(1200, 1200)), 1036)
        decoder.drain(this)
        val sharp = requireNotNull(owner.displayedFrame)
        assertEquals("较大的目标可以原地升级", 1036, sharp.decodedBitmap?.width)

        owner.completeDecodedFrame(request, request.frame, success(bitmap(1200, 1200)), 512)
        decoder.drain(this)
        assertSame("歌词页小封面的结果不能把主封面降回 512", sharp, owner.displayedFrame)
        owner.close()
    }

    @Test
    fun `mini player handoff stays visible until the sharp frame replaces it without a crossfade`() = runTest {
        val decoder = OffMainDecoder()
        val owner = NowPlayingCoverOwner(this, decodeContext = decoder.dispatcher)
        val key = uniqueKey("handoff")
        val miniArtwork = bitmap(512, 512).asImageBitmap()
        RetainedPlaybackCoverBitmapCache.put(key, coverUrl(key), cacheKey = null, bitmap = miniArtwork)
        val request = requireNotNull(owner.newRequest(coverUrl(key), key, "nowplaying-cover"))

        val opening = owner.presentation(request, key, emptyList())
        owner.onPresented(key, opening)
        assertSame("展开首帧直接复用迷你播放器的位图", miniArtwork, opening.visibleFrame?.decodedBitmap)
        assertTrue(shouldPreloadNowPlayingCover(request, opening.failedRequest, opening.visibleFrame, 1036))

        owner.completeDecodedFrame(request, request.frame, success(bitmap(1200, 1200)), 1036)
        runCurrent()
        assertSame("后台解码期间继续显示交接帧", miniArtwork,
            owner.presentation(request, key, emptyList()).visibleFrame?.decodedBitmap)
        decoder.drain(this)

        val upgraded = owner.presentation(request, key, emptyList())
        assertEquals(1036, upgraded.visibleFrame?.decodedBitmap?.width)
        assertFalse("同一封面换成清晰帧时直接替换，不做淡入淡出", upgraded.animateVisibleFrame)
        assertFalse(shouldPreloadNowPlayingCover(request, upgraded.failedRequest, upgraded.visibleFrame, 1036))
        owner.close()
    }

    @Test
    fun `reopening now playing upgrades the retained 512 copy but the small lyrics cover does not`() = runTest {
        val decoder = OffMainDecoder()
        val key = uniqueKey("reopen")
        val first = NowPlayingCoverOwner(this, decodeContext = decoder.dispatcher)
        val firstRequest = requireNotNull(first.newRequest(coverUrl(key), key, "nowplaying-cover"))
        first.presentation(firstRequest, key, emptyList())
        first.completeDecodedFrame(firstRequest, firstRequest.frame, success(bitmap(1200, 1200)), 1036)
        decoder.drain(this)
        first.close()

        val reopened = NowPlayingCoverOwner(this, decodeContext = decoder.dispatcher)
        val request = requireNotNull(reopened.newRequest(coverUrl(key), key, "nowplaying-cover"))
        val presentation = reopened.presentation(request, key, emptyList())
        val retained = requireNotNull(presentation.visibleFrame)
        assertEquals(512, retained.decodedBitmap?.width)
        assertEquals(512, retained.decodedTargetPx)
        assertTrue(shouldPreloadNowPlayingCover(request, null, retained, 1036))
        assertFalse(shouldPreloadNowPlayingCover(request, null, retained, 512))
        reopened.close()
    }

    @Test
    fun `a cache version bump keeps the sharp frame instead of falling back to the 512 copy`() = runTest {
        val decoder = OffMainDecoder()
        val owner = NowPlayingCoverOwner(this, decodeContext = decoder.dispatcher)
        val key = uniqueKey("version")
        val first = requireNotNull(owner.newRequest(coverUrl(key), key, "nowplaying-cover|1"))
        owner.presentation(first, key, emptyList())
        owner.completeDecodedFrame(first, first.frame, success(bitmap(1200, 1200)), 1036)
        decoder.drain(this)
        val sharp = requireNotNull(owner.displayedFrame)
        owner.onPresented(key, owner.presentation(first, key, emptyList()))

        val bumped = requireNotNull(owner.newRequest(coverUrl(key), key, "nowplaying-cover|2"))
        val pending = owner.presentation(bumped, key, emptyList())
        assertSame("下载状态版本变化时不能先退回 512 交接副本", sharp, pending.visibleFrame)
        assertTrue(shouldPreloadNowPlayingCover(bumped, pending.failedRequest, pending.visibleFrame, 1036))
        owner.onPresented(key, pending)

        owner.completeDecodedFrame(bumped, bumped.frame, success(bitmap(1200, 1200)), 1036)
        decoder.drain(this)
        val refreshed = owner.presentation(bumped, key, emptyList())
        assertEquals(bumped.frame.cacheKey, refreshed.visibleFrame?.cacheKey)
        assertEquals(1036, refreshed.visibleFrame?.decodedBitmap?.width)
        assertFalse(refreshed.animateVisibleFrame)
        owner.close()
    }

    @Test
    fun `a small decode of the new version does not replace the sharp frame of the old one`() = runTest {
        val decoder = OffMainDecoder()
        val owner = NowPlayingCoverOwner(this, decodeContext = decoder.dispatcher)
        val key = uniqueKey("version-small")
        val first = requireNotNull(owner.newRequest(coverUrl(key), key, "nowplaying-cover|1"))
        owner.presentation(first, key, emptyList())
        owner.completeDecodedFrame(first, first.frame, success(bitmap(1200, 1200)), 1036)
        decoder.drain(this)
        val sharp = requireNotNull(owner.displayedFrame)
        owner.onPresented(key, owner.presentation(first, key, emptyList()))

        val bumped = requireNotNull(owner.newRequest(coverUrl(key), key, "nowplaying-cover|2"))
        owner.onPresented(key, owner.presentation(bumped, key, emptyList()))
        // 共用 owner 的歌词页先完成新版本的 512 解码
        owner.completeDecodedFrame(bumped, bumped.frame, success(bitmap(1200, 1200)), 512)
        decoder.drain(this)
        assertSame(sharp, owner.displayedFrame)
        assertSame(sharp, owner.presentation(bumped, key, emptyList()).visibleFrame)

        owner.completeDecodedFrame(bumped, bumped.frame, success(bitmap(1200, 1200)), 1036)
        decoder.drain(this)
        val refreshed = owner.presentation(bumped, key, emptyList()).visibleFrame
        assertEquals(bumped.frame.cacheKey, refreshed?.cacheKey)
        assertEquals(1036, refreshed?.decodedBitmap?.width)
        owner.close()
    }

    @Test
    fun `failed or recycled sources reject the request instead of publishing`() = runTest {
        val decoder = OffMainDecoder()
        val owner = NowPlayingCoverOwner(this, decodeContext = decoder.dispatcher)
        val key = uniqueKey("recycled")
        val request = requireNotNull(owner.newRequest(coverUrl(key), key, "g1"))
        owner.presentation(request, key, emptyList())
        val recycled = bitmap(300, 300).apply { recycle() }

        owner.completeDecodedFrame(request, request.frame, success(recycled), 980)
        decoder.drain(this)

        assertNull(owner.displayedFrame)
        assertEquals(request, owner.currentFailedRequest)
        owner.close()
    }

    @Test
    fun `non bitmap drawables are rasterized at the handoff size`() {
        val source = requireNotNull(nowPlayingCoverSourceBitmap(ColorDrawable(Color.RED), 1036))
        assertEquals(512, source.width)
        assertEquals(Color.RED, source.getPixel(10, 10))
        assertEquals(300, nowPlayingCoverSourceBitmap(ColorDrawable(Color.RED), 300)?.width)
        val decoded = requireNotNull(decodeNowPlayingCover(source, 1036))
        assertEquals(512, decoded.display.width)
        assertSame(decoded.display, decoded.handoff.bitmap)
    }

    @Test
    fun `upgrade policy only applies to decoded frames below the display size`() {
        val request = requireNotNull(buildNowPlayingCoverRequest(coverUrl("policy"), "policy", "g1"))
        val marker = bitmap(4, 4).asImageBitmap()
        val unknown = request.frame.copy(decodedBitmap = marker)
        assertFalse("没有解码尺寸信息的帧不触发额外请求", shouldPreloadNowPlayingCover(request, null, unknown, 1036))
        assertTrue(shouldPreloadNowPlayingCover(request, null, unknown.copy(decodedTargetPx = 512), 1036))
        assertFalse(shouldPreloadNowPlayingCover(request, null, unknown.copy(decodedTargetPx = 1036), 1036))
        assertFalse(shouldPreloadNowPlayingCover(request, null, unknown.copy(decodedTargetPx = 1440), 4000))
        assertFalse("未解码的帧由可见请求自己加载", shouldPreloadNowPlayingCover(
            request, null, request.frame.copy(decodedTargetPx = 512), 1036
        ))
        assertFalse(shouldPreloadNowPlayingCover(request, request, unknown.copy(decodedTargetPx = 512), 1036))
    }

    @Test
    fun `sharper frame lookup is limited to decoded frames of the same cover`() {
        val request = requireNotNull(buildNowPlayingCoverRequest(coverUrl("lookup"), "lookup", "g1", "token"))
        val marker = bitmap(4, 4).asImageBitmap()
        val sharp = request.frame.copy(decodedBitmap = marker, decodedTargetPx = 1036)
        assertTrue(hasSharperNowPlayingCoverFrame(listOf(sharp), request.frame, 512))
        assertFalse(hasSharperNowPlayingCoverFrame(listOf(sharp), request.frame, 1036))
        assertFalse(hasSharperNowPlayingCoverFrame(listOf(sharp.copy(decodedTargetPx = null)), request.frame, 512))
        assertFalse(hasSharperNowPlayingCoverFrame(listOf(sharp.copy(decodedBitmap = null)), request.frame, 512))
        assertTrue("远程原图不随版本变化", hasSharperNowPlayingCoverFrame(
            listOf(sharp.copy(cacheKey = "g2", requestToken = "other")), request.frame, 512
        ))
        assertFalse(hasSharperNowPlayingCoverFrame(listOf(sharp.copy(ownerSongKey = "other")), request.frame, 512))
        assertFalse(hasSharperNowPlayingCoverFrame(listOf(sharp.copy(coverUrl = coverUrl("other"))), request.frame, 512))

        val local = requireNotNull(buildNowPlayingCoverRequest("/storage/emulated/0/a.jpg", "lookup", "g1", "token"))
        val localSharp = local.frame.copy(decodedBitmap = marker, decodedTargetPx = 1036)
        assertTrue(hasSharperNowPlayingCoverFrame(listOf(localSharp), local.frame, 512))
        assertFalse("本地封面换版本可能换了内容", hasSharperNowPlayingCoverFrame(
            listOf(localSharp.copy(cacheKey = "g2")), local.frame, 512
        ))
        assertFalse(hasSharperNowPlayingCoverFrame(listOf(localSharp.copy(requestToken = "other")), local.frame, 512))
    }

    /** 独立调度器模拟后台解码线程，只有显式排空时解码才会执行 */
    private class OffMainDecoder {
        private val queued = ArrayDeque<Runnable>()
        val dispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                queued.addLast(block)
            }
        }

        fun drain(scope: TestScope) {
            scope.runCurrent()
            while (queued.isNotEmpty()) queued.removeFirst().run()
            scope.runCurrent()
        }
    }

    private fun success(bitmap: Bitmap): AsyncImagePainter.State.Success =
        success(BitmapDrawable(context.resources, bitmap))

    private fun success(drawable: Drawable): AsyncImagePainter.State.Success = AsyncImagePainter.State.Success(
        ColorPainter(androidx.compose.ui.graphics.Color.Black),
        SuccessResult(drawable, ImageRequest.Builder(context).data("test").build(), DataSource.MEMORY)
    )

    private fun bitmap(width: Int, height: Int): Bitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }

    /** 居中的正方形为蓝色，长边两侧多出的部分为红色，裁剪位置不对时边缘会露出红色 */
    private fun bandedBitmap(width: Int, height: Int): Bitmap {
        val side = minOf(width, height)
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.RED)
            val pixels = IntArray(side * side) { Color.BLUE }
            setPixels(pixels, 0, side, (width - side) / 2, (height - side) / 2, side, side)
        }
    }

    private fun assertCenterCropped(bitmap: Bitmap) {
        val inset = 4
        listOf(
            inset to bitmap.height / 2,
            bitmap.width - 1 - inset to bitmap.height / 2,
            bitmap.width / 2 to inset,
            bitmap.width / 2 to bitmap.height - 1 - inset
        ).forEach { (x, y) -> assertEquals("($x, $y) 应落在源图居中的正方形内", Color.BLUE, bitmap.getPixel(x, y)) }
    }

    private fun coverUrl(key: String): String = "https://cover.test/$key.jpg"

    private fun uniqueKey(label: String): String = "display-resolution-$label-${System.nanoTime()}"
}
