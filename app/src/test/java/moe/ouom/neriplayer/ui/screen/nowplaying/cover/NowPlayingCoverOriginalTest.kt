package moe.ouom.neriplayer.ui.screen.nowplaying.cover

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import coil.compose.AsyncImagePainter
import coil.decode.DataSource
import coil.request.SuccessResult
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.local.media.cover.EmbeddedCoverOriginal
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.util.media.OriginalCoverDrawable
import moe.ouom.neriplayer.util.media.RetainedPlaybackCoverBitmapCache
import moe.ouom.neriplayer.util.media.readsOriginalCover
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 本地歌的内嵌封面：先放缩略图，再换成从音频里取的原图 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NowPlayingCoverOriginalTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val key = "cover-original-${System.nanoTime()}"
    private val coverUrl = "file:/files/local_audio_covers/${"b".repeat(64)}.jpg"
    private val song = SongItem(
        id = 7L, name = "Song", artist = "Artist", album = "__local_files__", albumId = 0L, durationMs = 1L,
        coverUrl = coverUrl, mediaUri = "file:///music/song.flac", localFilePath = "/music/song.flac"
    )
    private val original = EmbeddedCoverOriginal.of(song, coverUrl)!!

    @Test
    fun `the source of a local song knows where its original is`() {
        assertEquals(original, source(song).original)
        assertNull(source(song.copy(coverUrl = "https://cover.test/a.jpg"), "https://cover.test/a.jpg").original)
        assertNull(source(null).original)
    }

    @Test
    fun `the thumbnail comes up first and is replaced by the original once`() = runTest {
        val owner = owner()
        val request = owner.requestFor(input())!!
        owner.presentation(request, key, emptyList())

        owner.complete(request, bitmap(375, Color.RED))
        advanceUntilIdle()

        val thumbnail = owner.presentation(request, key, emptyList())
        assertEquals("不等原图，缩略图先上", 375, thumbnail.visibleFrame?.decodedBitmap?.width)
        assertTrue(shouldPreloadNowPlayingCover(request, thumbnail.failedRequest, thumbnail.visibleFrame, 1_036))
        assertEquals(original, originalBehindNowPlayingCover(request.frame, thumbnail.visibleFrame, 1_036))
        assertFalse("歌词页的小封面用缩略图就够",
            shouldPreloadNowPlayingCover(request, thumbnail.failedRequest, thumbnail.visibleFrame, 512))

        owner.complete(request, bitmap(1_036, Color.BLUE), found = true)
        advanceUntilIdle()

        val sharp = owner.presentation(request, key, emptyList())
        assertEquals(1_036, sharp.visibleFrame?.decodedBitmap?.width)
        assertEquals(Color.BLUE, sharp.visibleFrame?.decodedBitmap?.asAndroidBitmap()?.getPixel(500, 500))
        assertFalse("同一张封面变清楚，不做淡入淡出", sharp.animateVisibleFrame)
        assertFalse("读过一次就不再读", shouldPreloadNowPlayingCover(request, sharp.failedRequest, sharp.visibleFrame, 1_036))
        assertEquals("大图预览也从音频里取", original, owner.originalOf(coverUrl))
        assertNull(owner.originalOf("https://cover.test/other.jpg"))
        owner.close()
    }

    @Test
    fun `an original no better than its thumbnail is not read again`() = runTest {
        val owner = owner()
        val request = owner.requestFor(input())!!
        owner.presentation(request, key, emptyList())
        owner.complete(request, bitmap(300, Color.RED))
        advanceUntilIdle()
        // 音频里本来就只有 300 px，拿回来的还是这张
        owner.complete(request, bitmap(300, Color.RED), found = false)
        advanceUntilIdle()

        val shown = owner.presentation(request, key, emptyList())
        assertEquals(300, shown.visibleFrame?.decodedBitmap?.width)
        assertFalse(shouldPreloadNowPlayingCover(request, shown.failedRequest, shown.visibleFrame, 1_036))
        assertNull("大图预览也不用再去音频里找", owner.originalOf(coverUrl))
        owner.close()

        val reopened = owner()
        val again = reopened.requestFor(input())!!
        val opening = reopened.presentation(again, key, emptyList())
        assertFalse("重新打开时也不再读", shouldPreloadNowPlayingCover(again, opening.failedRequest, opening.visibleFrame, 1_036))
        reopened.close()
    }

    @Test
    fun `a failed read keeps the thumbnail and is tried again after reopening`() = runTest {
        val first = owner()
        val request = first.requestFor(input())!!
        first.presentation(request, key, emptyList())
        first.complete(request, bitmap(375, Color.RED))
        advanceUntilIdle()
        first.rejectDecodedFrame(request.frame, request, readsOriginal = true)
        val left = first.presentation(request, key, emptyList())
        assertEquals("没读成，缩略图还在", 375, left.visibleFrame?.decodedBitmap?.width)
        assertFalse("改了窗口大小也不再去读", shouldPreloadNowPlayingCover(request, left.failedRequest, left.visibleFrame, 1_440))
        first.close()

        val reopened = owner()
        val again = reopened.requestFor(input())!!
        val opening = reopened.presentation(again, key, emptyList())
        assertTrue(shouldPreloadNowPlayingCover(again, opening.failedRequest, opening.visibleFrame, 1_036))
        assertEquals(original, originalBehindNowPlayingCover(again.frame, opening.visibleFrame, 1_036))

        reopened.rejectDecodedFrame(again.frame, again, readsOriginal = true)
        val failed = reopened.presentation(again, key, emptyList())
        assertEquals("又没读成，缩略图还在", 375, failed.visibleFrame?.decodedBitmap?.width)
        assertFalse("这次打开不再反复试", shouldPreloadNowPlayingCover(again, failed.failedRequest, failed.visibleFrame, 1_036))
        reopened.close()
    }

    @Test
    fun `the preview finds the original after switching back to a kept song`() = runTest {
        val owner = owner()
        val request = owner.requestFor(input())!!
        owner.presentation(request, key, emptyList())
        owner.complete(request, bitmap(375, Color.RED))
        advanceUntilIdle()
        owner.complete(request, bitmap(1_036, Color.BLUE), found = true)
        advanceUntilIdle()

        val next = owner.requestFor(NowPlayingCoverRequestInput("https://cover.test/next.jpg", "$key-next", "g1"))!!
        owner.presentation(next, "$key-next", emptyList())
        owner.complete(next, bitmap(1_036, Color.GREEN))
        advanceUntilIdle()
        assertNull(owner.originalOf("https://cover.test/next.jpg"))

        val back = owner.requestFor(input())!!
        val kept = owner.presentation(back, key, emptyList())
        owner.onPresented(key, kept)
        assertEquals("直接用留着的清晰帧", 1_036, kept.visibleFrame?.decodedBitmap?.width)
        assertEquals(original, owner.originalOf(coverUrl))
        owner.close()
    }

    @Test
    fun `the preview finds the original behind a cover handed over at a small size`() = runTest {
        RetainedPlaybackCoverBitmapCache.put(
            key, coverUrl, buildNowPlayingCoverRequest(coverUrl, key, source(song).cacheKey)!!.frame.cacheKey,
            bitmap(512, Color.BLUE).asImageBitmap(), 512, original
        )
        val owner = owner()
        val request = owner.requestFor(input())!!
        val small = owner.presentation(request, key, emptyList())
        owner.onPresented(key, small)

        assertFalse("横屏的小封面不用再读", shouldPreloadNowPlayingCover(request, small.failedRequest, small.visibleFrame, 512))
        assertEquals(original, owner.originalOf(coverUrl))
        owner.close()
    }

    @Test
    fun `reopening the player goes straight to the original`() = runTest {
        val first = owner()
        val request = first.requestFor(input())!!
        first.presentation(request, key, emptyList())
        first.complete(request, bitmap(375, Color.RED))
        advanceUntilIdle()
        first.complete(request, bitmap(1_036, Color.BLUE), found = true)
        advanceUntilIdle()
        first.close()

        val retained = RetainedPlaybackCoverBitmapCache.getExact(key, coverUrl)!!
        assertEquals("交给迷你播放器的副本还是 512", 512, retained.bitmap.width)
        assertEquals(original, retained.original)

        val reopened = owner()
        val again = reopened.requestFor(input())!!
        val opening = reopened.presentation(again, key, emptyList())
        assertEquals(512, opening.visibleFrame?.decodedBitmap?.width)
        assertTrue(shouldPreloadNowPlayingCover(again, opening.failedRequest, opening.visibleFrame, 1_036))
        assertEquals("不用再过一遍缩略图", original, originalBehindNowPlayingCover(again.frame, opening.visibleFrame, 1_036))
        reopened.close()
    }

    @Test
    fun `only shrunk thumbnails keep their original`() {
        val frame = buildNowPlayingCoverRequest(coverUrl, key, "g1", original = original)!!.frame

        val thumbnail = decodeNowPlayingCover(frame, bitmap(375, Color.RED), 1_036)!!
        assertEquals(original, thumbnail.original)
        assertEquals(512, thumbnail.targetPx)
        assertEquals("显示得更小时按显示尺寸算", 200,
            decodeNowPlayingCover(frame, bitmap(375, Color.RED), 200)?.targetPx)

        val large = decodeNowPlayingCover(frame, bitmap(1_036, Color.RED), 1_036)!!
        assertNull("落盘的就是原图", large.original)
        assertEquals(1_036, large.targetPx)

        val ordinary = decodeNowPlayingCover(frame.copy(original = null), bitmap(375, Color.RED), 1_036)!!
        assertNull(ordinary.original)
        assertEquals("别的封面和以前一样", 1_036, ordinary.targetPx)

        val sharp = decodeNowPlayingCover(frame, bitmap(1_036, Color.BLUE), 1_036, foundOriginal = true)!!
        assertEquals("换个更大的尺寸时还要再读", original, sharp.original)
        val nothingSharper = decodeNowPlayingCover(frame, bitmap(375, Color.RED), 1_036, foundOriginal = false)!!
        assertNull(nothingSharper.original)
        assertEquals(1_036, nothingSharper.targetPx)

        val recycled = bitmap(375, Color.RED).apply { recycle() }
        assertNull(decodeNowPlayingCover(frame, recycled, 1_036))
        assertNull(decodeNowPlayingCover(frame, recycled, 1_036, foundOriginal = true))
    }

    @Test
    fun `an original decoded for a small cover is still an original`() {
        val frame = buildNowPlayingCoverRequest(coverUrl, key, "g1", original = original)!!.frame

        val small = decodeNowPlayingCover(frame, bitmap(512, Color.BLUE), 512, foundOriginal = true)!!
        assertEquals("歌词页的小封面放大以后还能再取", original, small.original)

        val stored = decodeNowPlayingCover(frame, bitmap(1_000, Color.RED), 1_036, foundOriginal = false)!!
        assertNull("找过了，落盘的就是原图", stored.original)
    }

    @Test
    fun `a cover beside the current one gives back the pixels of its original`() {
        val frame = buildNowPlayingCoverRequest(coverUrl, key, "g1", original = original)!!.frame
            .copy(decodedBitmap = bitmap(1_036, Color.BLUE).asImageBitmap(), decodedTargetPx = 1_036)

        val small = frame.withoutOriginalPixels()!!
        assertEquals(512, small.decodedBitmap?.width)
        assertEquals(512, small.decodedTargetPx)
        assertEquals("换回来时再取", original, small.original)
        assertNull("已经是小的了", small.withoutOriginalPixels())
        assertNull("在线封面照旧", frame.copy(original = null).withoutOriginalPixels())
        assertNull(frame.copy(decodedBitmap = null).withoutOriginalPixels())
    }

    @Test
    fun `a small picture of an original is all that a cover beside the current one needs`() = runTest {
        val owner = owner()
        val shelf = NowPlayingCoverShelf(owner)
        val frame = buildNowPlayingCoverRequest(coverUrl, key, "g1", original = original)!!.frame
        suspend fun put(frame: NowPlayingCoverFrame, px: Int) = shelf.prepare(key, coverUrl, px) {
            PreparedCover(frame.copy(decodedBitmap = bitmap(px, Color.BLUE).asImageBitmap(), decodedTargetPx = px), null)
        }

        put(frame, 1_036)
        shelf.dropOriginal(key)
        assertEquals("看不见时不占着原图", 512, shelf[key]?.frame?.decodedBitmap?.width)
        assertTrue("也不用再备一遍", shelf.isReady(key, coverUrl, 1_036))

        shelf.keepOnly(emptySet())
        put(frame.copy(original = null), 512)
        assertFalse("别的封面还能更清楚", shelf.isReady(key, coverUrl, 1_036))
        shelf.dropOriginal(key)
        assertEquals("没有原图可放", 512, shelf[key]?.frame?.decodedTargetPx)
        owner.close()
    }

    @Test
    fun `turning to a song whose cover is not ready lets go of the previous one`() = runTest {
        val owner = owner()
        val request = owner.requestFor(input())!!
        owner.presentation(request, key, emptyList())
        owner.complete(request, bitmap(1_036, Color.BLUE), found = true)
        advanceUntilIdle()
        assertEquals(1_036, owner.displayedFrame?.decodedBitmap?.width)

        owner.turnTo("$key-next", null)

        assertNull(owner.displayedFrame)
        assertTrue(owner.cachedSongKeys.isEmpty())
        owner.close()
    }

    @Test
    fun `the song just loaded is never the one dropped from the kept frames`() = runTest {
        repeat(24) { index ->
            val owner = owner()
            repeat(5) { step ->
                val songKey = "local-audio:$index-$step"
                val request = owner.requestFor(NowPlayingCoverRequestInput("https://cover.test/$index-$step.jpg", songKey, "g1"))!!
                owner.presentation(request, songKey, emptyList())
                owner.complete(request, bitmap(1_036, Color.BLUE))
                advanceUntilIdle()

                val shown = owner.presentation(request, songKey, emptyList(), fallbackFrame = null)
                assertEquals("$songKey 退回了交接副本", 1_036, shown.visibleFrame?.decodedBitmap?.width)
                assertTrue(owner.cachedSongKeys.size <= 3)
            }
            owner.close()
        }
    }

    @Test
    fun `the original belongs to the cover on screen only`() {
        val frame = buildNowPlayingCoverRequest(coverUrl, key, "g1", original = original)!!.frame

        assertEquals(original, originalBehindNowPlayingCover(frame, frame, 1_036))
        assertEquals(original, originalBehindNowPlayingCover(frame, frame, 513))
        assertNull("歌词页的小封面用缩略图就够了", originalBehindNowPlayingCover(frame, frame, 512))
        assertNull(originalBehindNowPlayingCover(frame, null, 1_036))
        assertNull(originalBehindNowPlayingCover(frame, frame.copy(original = null), 1_036))
        assertNull("还停在上一首的封面上", originalBehindNowPlayingCover(frame, frame.copy(ownerSongKey = "previous"), 1_036))
        assertNull("封面换过版本要从缩略图重新来", originalBehindNowPlayingCover(frame, frame.copy(cacheKey = "g2"), 1_036))
    }

    @Test
    fun `an image request asks for the original only when told where it is`() {
        val frame = buildNowPlayingCoverRequest(coverUrl, key, "g1", original = original)!!.frame

        assertFalse(nowPlayingCoverImageRequest(context, frame, 1_036, offlineMode = true).readsOriginalCover)
        assertTrue(nowPlayingCoverImageRequest(context, frame, 1_036, offlineMode = true, original = original).readsOriginalCover)
    }

    @Test
    fun `a stale original of the previous song is dropped`() = runTest {
        val owner = owner()
        val request = owner.requestFor(input())!!
        owner.presentation(request, key, emptyList())
        owner.complete(request, bitmap(1_036, Color.BLUE), found = true)
        owner.requestFor(NowPlayingCoverRequestInput("https://cover.test/next.jpg", "$key-next", "g1"))
        advanceUntilIdle()

        assertNull(owner.displayedFrame)
        owner.close()
    }

    @Test
    fun `a retained frame without an original stays plain`() {
        val frame = bitmap(64, Color.RED).asImageBitmap()
        RetainedPlaybackCoverBitmapCache.put("$key-plain", coverUrl, "g1", frame)

        assertNull(RetainedPlaybackCoverBitmapCache.getExact("$key-plain", coverUrl)?.original)
    }

    private fun TestScope.owner() = NowPlayingCoverOwner(this, decodeContext = StandardTestDispatcher(testScheduler))

    /** [found] 是去音频里找过的结果，没去找时是 null */
    private fun NowPlayingCoverOwner.complete(request: NowPlayingCoverRequest, bitmap: Bitmap, found: Boolean? = null) {
        val image = nowPlayingCoverImageRequest(context, request.frame, 1_036, true, original.takeIf { found != null })
        val drawable = if (found == true) OriginalCoverDrawable(context.resources, bitmap) else BitmapDrawable(context.resources, bitmap)
        completeDecodedFrame(
            request, request.frame,
            AsyncImagePainter.State.Success(
                ColorPainter(androidx.compose.ui.graphics.Color.Black),
                SuccessResult(drawable, image, DataSource.DISK)
            ),
            1_036
        )
    }

    private fun input() = source(song).run { NowPlayingCoverRequestInput(coverUrl, songKey, cacheKey, clearCover, original) }

    private fun source(song: SongItem?, url: String = coverUrl) = buildNowPlayingCoverSource(url, key, emptyList(), 0L, 0L, song)

    private fun bitmap(side: Int, color: Int): Bitmap =
        Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
}
