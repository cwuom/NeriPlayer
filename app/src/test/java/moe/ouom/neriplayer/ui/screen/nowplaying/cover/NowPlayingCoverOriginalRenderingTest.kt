package moe.ouom.neriplayer.ui.screen.nowplaying.cover

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import coil.Coil
import coil.EventListener
import coil.ImageLoader
import coil.request.ErrorResult
import coil.request.ImageRequest
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.QueuedSong
import moe.ouom.neriplayer.data.identity.playbackVisualKeyAliases
import moe.ouom.neriplayer.data.local.media.cover.EmbeddedCoverOriginal
import moe.ouom.neriplayer.data.local.media.cover.EmbeddedCoverOriginalReader
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.component.playback.NowPlayingCoverPreviewDialog
import moe.ouom.neriplayer.ui.screen.nowplaying.LocalNowPlayingPlaybackSource
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingPlaybackSource
import moe.ouom.neriplayer.ui.screen.nowplaying.PlayerManagerNowPlayingPlaybackSource
import moe.ouom.neriplayer.util.media.OriginalCoverFetcher
import moe.ouom.neriplayer.util.media.readsOriginalCover
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 真的封面面板和大图预览：落盘的缩略图是红色，音频里的原图是蓝色 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-560dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalSharedTransitionApi::class)
class NowPlayingCoverOriginalRenderingTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val requests = CopyOnWriteArrayList<ImageRequest>()
    private val reads = CopyOnWriteArrayList<EmbeddedCoverOriginal>()
    private val mayRead = CountDownLatch(1)

    /** 纯色图压完很小，补上空字节，凑成当初会被缩小的大图 */
    private var picture: ByteArray? = png(1_500, Color.BLUE).copyOf(1024 * 1024 + 1)
    private lateinit var songs: List<SongItem>
    private lateinit var owner: NowPlayingCoverOwner
    private var playing by mutableIntStateOf(1)
    private lateinit var loader: ImageLoader

    @Before
    fun setUp() {
        val covers = temporaryFolder.newFolder("local_audio_covers")
        songs = List(3) { index ->
            val thumbnail = File(covers, "$index".repeat(64) + ".jpg").apply { writeBytes(png(375, Color.RED)) }
            val audio = temporaryFolder.newFile("song-$index.flac")
            SongItem(
                id = System.nanoTime() + index, name = "Song $index", artist = "Artist", album = "__local_files__", albumId = 0L,
                durationMs = 1L, coverUrl = thumbnail.toURI().toString(), mediaUri = audio.toURI().toString(),
                localFilePath = audio.absolutePath
            )
        }
        val reader = EmbeddedCoverOriginalReader { _, original ->
            reads += original
            check(mayRead.await(10, TimeUnit.SECONDS))
            picture
        }
        loader = ImageLoader.Builder(context).memoryCache(null).diskCache(null).components {
            add { chain ->
                requests += chain.request
                chain.proceed(chain.request)
            }
            add(OriginalCoverFetcher.Factory(reader))
        }.build()
        Coil.setImageLoader(loader)
    }

    @After
    fun tearDown() {
        mayRead.countDown()
        Coil.reset()
        loader.shutdown()
    }

    @Test
    fun theOriginalReplacesTheThumbnailAtItsOnScreenSize() {
        val song = songs[1]
        showPanel()

        waitFor { owner.displayedFrame?.decodedBitmap != null && reads.isNotEmpty() }
        composeRule.runOnIdle {
            val thumbnail = checkNotNull(owner.displayedFrame?.decodedBitmap)
            assertEquals("读音频要一会儿，这时先看到缩略图", 375, thumbnail.width)
            assertEquals(Color.RED, thumbnail.asAndroidBitmap().getPixel(100, 100))
        }

        mayRead.countDown()
        waitFor { owner.displayedFrame?.decodedBitmap?.width != 375 }
        waitFor { songs.all { song -> requests.any { it.data == song.coverUrl } } }
        composeRule.runOnIdle {
            val sharp = checkNotNull(owner.displayedFrame?.decodedBitmap)
            assertTrue("主封面位图 ${sharp.width}px 必须接近屏幕上的边长", sharp.width in 980..1100)
            assertEquals(Color.BLUE, sharp.asAndroidBitmap().getPixel(500, 500))
        }
        assertEquals("只读正在放的这一首，而且只读一次", listOf(EmbeddedCoverOriginal.of(song, song.coverUrl)), reads.toList())
        assertEquals("旁边几首只用缩略图", listOf(song.coverUrl), requests.filter { it.readsOriginalCover }.map { it.data })
        assertTrue(composeRule.onAllNodes(hasContentDescription(song.name), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
    }

    /** 滑走以后旁边只留小图，所以滑回来时要再读一次音频 */
    @Test
    fun aCoverSwipedAwayDoesNotKeepItsOriginal() {
        mayRead.countDown()
        showPanel()
        waitFor { isSharp(songs[1]) }

        // 换成小图是在后台做的，滑得太快时可能还没换完，那就再来一次
        for (attempt in 1..5) {
            swipeTo(songs[2], -1f)
            waitFor { isSharp(songs[2]) }
            swipeTo(songs[1], 1f)
            waitFor { isSharp(songs[1]) }
            if (reads.count { it == EmbeddedCoverOriginal.of(songs[1], songs[1].coverUrl) } > 1) return
        }
        throw AssertionError("滑走的封面还占着原图: $reads")
    }

    private fun isSharp(song: SongItem) =
        owner.displayedFrame?.let { it.coverUrl == song.coverUrl && (it.decodedBitmap?.width ?: 0) > 900 } == true

    private fun swipeTo(song: SongItem, direction: Float) {
        composeRule.onNodeWithTag("page").performTouchInput {
            swipe(center, center + Offset(direction * width * 0.4f, 0f), durationMillis = 100)
        }
        composeRule.runOnIdle { playing = songs.indexOf(song) }
        composeRule.waitForIdle()
    }

    private fun showPanel() {
        val order = object : CoverQueue {
            override val index: StateFlow<Int> = MutableStateFlow(playing)
            override fun beside(song: SongItem, distance: Int) =
                songs.getOrNull(songs.indexOf(song) + distance)?.let { QueuedSong(it, index = null, entryId = null) }
        }
        val queue = object : NowPlayingPlaybackSource by PlayerManagerNowPlayingPlaybackSource {
            override val currentQueueFlow: StateFlow<List<SongItem>> = MutableStateFlow(songs)
            override fun hasSongBeside(song: SongItem, distance: Int) = true
            override fun next() = Unit
            override fun previous() = Unit
        }
        composeRule.setContent {
            owner = rememberNowPlayingCoverOwner()
            val song = songs[playing]
            val key = song.playbackVisualKeyAliases().first()
            MaterialTheme {
                CompositionLocalProvider(
                    LocalNowPlayingPlaybackSource provides queue,
                    LocalCoverQueue provides order,
                    LocalCoverSongSwitch provides remember { CoverSongSwitch(queue) { _, _ -> false } }
                ) {
                    Box(Modifier.fillMaxSize().testTag("page")) {
                        SharedTransitionLayout {
                            AnimatedVisibility(visible = true) {
                                NowPlayingCoverPanel(
                                    owner, buildNowPlayingCoverSource(song.coverUrl, key, listOf(key), 0L, 0L, song), song, null, false,
                                    this@SharedTransitionLayout, this@AnimatedVisibility, false, false, null, {}, Modifier.fillMaxSize()
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun thePreviewShowsTheOriginalAndKeepsItsButtons() {
        val song = songs[0]
        val pressed = mutableListOf<String>()
        mayRead.countDown()
        composeRule.setContent {
            MaterialTheme {
                NowPlayingCoverPreviewDialog(
                    coverUrl = song.coverUrl!!, songName = song.name, offlineMode = true,
                    onDownload = { pressed += "download" }, onDismiss = { pressed += "close" },
                    original = EmbeddedCoverOriginal.of(song, song.coverUrl)
                )
            }
        }

        waitFor { reads.isNotEmpty() }
        composeRule.onNodeWithText(context.getString(CoreCommonR.string.cover_preview_zoom_percent, 100)).assertExists()
        composeRule.onNodeWithText(context.getString(CoreCommonR.string.action_download_cover)).performClick()
        composeRule.onNode(hasContentDescription(context.getString(CoreCommonR.string.action_close))).performClick()

        assertEquals(listOf("download", "close"), pressed)
        assertEquals("只读一次", 1, reads.size)
        assertTrue("背景和等待时用的都是缩略图", requests.any { !it.readsOriginalCover })
    }

    @Test
    fun aPreviewWhoseOriginalCannotBeReadKeepsTheThumbnail() {
        picture = null
        mayRead.countDown()
        val song = songs[0]
        val failed = CountDownLatch(1)
        Coil.setImageLoader(loader.newBuilder().eventListener(object : EventListener {
            override fun onError(request: ImageRequest, result: ErrorResult) = failed.countDown()
        }).build())
        composeRule.setContent {
            MaterialTheme {
                Box(Modifier.testTag("page")) {
                    NowPlayingCoverPreviewDialog(
                        song.coverUrl!!, song.name, offlineMode = true, onDownload = {}, onDismiss = {},
                        original = EmbeddedCoverOriginal.of(song, song.coverUrl)
                    )
                }
            }
        }

        waitFor { failed.count == 0L }
        val image = composeRule.onNode(hasContentDescription(
            context.getString(CoreCommonR.string.cover_preview_image_content_description_named, song.name)
        ))
        // 缩略图和原图是两个请求，原图先失败时缩略图还在路上
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            val shown = image.captureToImage().asAndroidBitmap()
            shown.getPixel(shown.width / 2, shown.height / 2) == Color.RED
        }
        assertEquals("不反复试", 1, reads.size)
    }

    @Test
    fun aPreviewWithoutAnOriginalNeverOpensTheAudio() {
        val song = songs[0]
        composeRule.setContent {
            MaterialTheme { NowPlayingCoverPreviewDialog(song.coverUrl!!, "", offlineMode = true, onDownload = {}, onDismiss = {}) }
        }

        waitFor { requests.size >= 2 }
        composeRule.onNodeWithText(context.getString(CoreCommonR.string.cover_preview_title)).assertExists()
        assertTrue(reads.isEmpty())
        assertTrue(requests.none { it.readsOriginalCover })
    }

    private fun waitFor(ready: () -> Boolean) = composeRule.waitUntil(timeoutMillis = 10_000L) { composeRule.runOnIdle(ready) }

    private fun png(side: Int, color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        return ByteArrayOutputStream().use { output ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
            bitmap.recycle()
            output.toByteArray()
        }
    }
}
