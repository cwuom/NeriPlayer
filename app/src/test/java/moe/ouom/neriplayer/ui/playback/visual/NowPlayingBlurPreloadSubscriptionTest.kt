package moe.ouom.neriplayer.ui.playback.visual

import android.app.Application
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [28], application = Application::class)
class NowPlayingBlurPreloadSubscriptionTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun remoteCoverPreloadFindsBothNeighborsWithoutReadingTheQueueOnMain() {
        val tracks = List(2_000) { song(it) }
        val mainReads = AtomicInteger()
        val lastNeighbor = CountDownLatch(1)
        val queue = object : AbstractList<SongItem>() {
            override val size = tracks.size
            override fun get(index: Int): SongItem {
                if (Looper.myLooper() == Looper.getMainLooper()) mainReads.incrementAndGet()
                if (index == lastIndex) lastNeighbor.countDown()
                return tracks[index]
            }
        }
        val request = NowPlayingBackdropRequest(
            cover = NowPlayingOverlayCover(RemoteCover, "fixture", tracks[1_998], 0),
            queueFlow = MutableStateFlow(queue),
            background = NowPlayingOverlayBackground(
                blurEnabled = true, blurAmount = 10f, blurDarken = 0f,
                dynamicEnabled = false, offlineMode = true
            )
        )
        composeRule.setContent {
            Box(Modifier.size(96.dp)) { NowPlayingBackdrop(request) }
        }
        composeRule.waitForIdle()
        assertTrue("the next cover must still be found", lastNeighbor.await(5, TimeUnit.SECONDS))
        composeRule.waitForIdle()
        assertEquals(0, mainReads.get())
    }

    @Test
    fun missingSongOrNonRemoteCoverSkipsLookupEvenWithAPopulatedQueue() {
        val songs = object : AbstractList<SongItem>() {
            override val size = 2_000
            override fun get(index: Int): SongItem = error("Unexpected queue read at $index")
        }
        composeRule.setContent {
            val missing = rememberBlurNeighbors(songs, null, RemoteCover)
            val local = rememberBlurNeighbors(songs, song(123), "content://covers/123")
            val empty = rememberBlurNeighbors(emptyList(), song(123), RemoteCover)
            Text("neighbors=${missing?.size},${local?.size},${empty?.size}")
        }
        composeRule.onNodeWithText("neighbors=0,0,0").assertExists()
    }

    @Test
    fun replacingAQueueCancelsItsScanAndNeverPublishesAnOldNeighbor() {
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val returned = CountDownLatch(1)
        val reads = AtomicInteger()
        val source = object : AbstractList<SongItem>() {
            override val size = 10_000
            override fun get(index: Int): SongItem {
                reads.incrementAndGet()
                if (index == 0) {
                    entered.countDown()
                    check(resume.await(10, TimeUnit.SECONDS))
                    returned.countDown()
                }
                return song(index)
            }
        }
        val current = song(9_999)
        val queue = mutableStateOf<List<SongItem>>(source)
        composeRule.setContent {
            val neighbors = rememberBlurNeighbors(queue.value, current, RemoteCover)
            Text(neighbors?.joinToString { it.name } ?: "pending")
        }
        try {
            composeRule.onNodeWithText("pending").assertExists()
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            composeRule.runOnIdle { queue.value = listOf(song(7), current, song(9)) }
            composeRule.waitUntil(timeoutMillis = 5_000) {
                composeRule.onAllNodes(hasText("Song 7, Song 9")).fetchSemanticsNodes().isNotEmpty()
            }
        } finally {
            resume.countDown()
        }
        assertTrue(returned.await(5, TimeUnit.SECONDS))
        composeRule.onNodeWithText("Song 7, Song 9").assertExists()
        assertEquals(1, reads.get())
    }

    @Test
    fun queuePreloadingSubscribesOnlyWhileRemoteCoverBlurIsEnabled() {
        val queue = MutableStateFlow(emptyList<SongItem>())
        val remoteCover = NowPlayingOverlayCover(
            url = RemoteCover,
            songKey = "current-song",
            song = null,
            assetRefreshKey = 0
        )
        val localCover = remoteCover.copy(
            url = "android.resource://android/drawable/ic_media_play"
        )
        val background = NowPlayingOverlayBackground(
            blurEnabled = false,
            blurAmount = 0f,
            blurDarken = 0f,
            dynamicEnabled = false,
            offlineMode = true
        )
        val request = mutableStateOf(NowPlayingBackdropRequest(remoteCover, queue, background))
        composeRule.setContent {
            Box(Modifier.size(96.dp)) {
                NowPlayingBackdrop(request.value)
            }
        }
        assertQueueSubscriptions(queue, expected = 0)

        composeRule.runOnIdle {
            request.value = request.value.copy(
                cover = localCover,
                background = background.copy(blurEnabled = true)
            )
        }
        assertQueueSubscriptions(queue, expected = 0)

        composeRule.runOnIdle { request.value = request.value.copy(cover = remoteCover) }
        assertQueueSubscriptions(queue, expected = 1)

        composeRule.runOnIdle { request.value = request.value.copy(cover = localCover) }
        assertQueueSubscriptions(queue, expected = 0)

        composeRule.runOnIdle { request.value = request.value.copy(cover = remoteCover) }
        assertQueueSubscriptions(queue, expected = 1)

        composeRule.runOnIdle { request.value = request.value.copy(background = background) }
        assertQueueSubscriptions(queue, expected = 0)
    }

    private fun song(index: Int) = SongItem(
        id = index.toLong(), name = "Song $index", artist = "Artist", album = "Album",
        albumId = 0L, durationMs = 60_000L, coverUrl = null, customCoverUrl = RemoteCover
    )

    private companion object {
        const val RemoteCover = "https://example.invalid/current.jpg"
    }

    private fun assertQueueSubscriptions(queue: MutableStateFlow<List<SongItem>>, expected: Int) {
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertEquals("邻曲预加载的实际队列订阅数", expected, queue.subscriptionCount.value)
        }
    }
}
