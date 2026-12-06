package moe.ouom.neriplayer.core.player.url.resolve

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import moe.ouom.neriplayer.data.model.bilibili.playback.ResolvedBiliSong
import moe.ouom.neriplayer.data.model.bilibili.video.VideoBasicInfo
import moe.ouom.neriplayer.data.model.bilibili.video.VideoPage
import moe.ouom.neriplayer.data.model.bilibili.video.VideoStats
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.BiliStoredPlaybackIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BiliSpeculativePlayUrlTest {
    private val requests = mutableListOf<Pair<String, Long>>()
    private val skipTargets = mutableListOf<Pair<String, Long>>()

    @Test
    fun `stored ids request playurl before the view returns and reuse it when the view agrees`() = runTest {
        val view = CompletableDeferred<ResolvedBiliSong?>()

        val streams = async { resolve(STORED) { view.await() } }
        runCurrent()

        assertEquals(listOf(BVID to 22L), requests)
        assertTrue(skipTargets.isEmpty())
        view.complete(resolved(BVID, 22L))
        assertEquals("streams:$BVID:22", streams.await())
        assertEquals(listOf(BVID to 22L), requests)
        assertEquals(listOf(BVID to 22L), skipTargets)
    }

    @Test
    fun `a stale stored cid or bvid is discarded and refetched with the view result`() = runTest {
        val staleCid = resolve(STORED, failStored = true) { resolved(BVID, 33L) }
        assertEquals("streams:$BVID:33", staleCid)
        assertEquals(listOf(BVID to 22L, BVID to 33L), requests)

        requests.clear()
        val staleBvid = resolve(STORED) { resolved(OTHER_BVID, 22L) }
        assertEquals("streams:$OTHER_BVID:22", staleBvid)
        assertEquals(listOf(BVID to 22L, OTHER_BVID to 22L), requests)
        assertEquals(listOf(BVID to 33L, OTHER_BVID to 22L), skipTargets)
    }

    @Test
    fun `an unresolved view cancels the speculative playurl`() = runTest {
        var cancelledFetches = 0
        val fetch: suspend (String, Long) -> String = { _, _ ->
            try {
                awaitCancellation()
            } catch (cancelled: CancellationException) {
                cancelledFetches++
                throw cancelled
            }
        }

        val failedView: suspend () -> ResolvedBiliSong? = { yield(); null }
        val pagelessView: suspend () -> ResolvedBiliSong? = { yield(); resolved(BVID, 0L) }

        assertNull(resolveBiliStreamsWithSpeculativePlayUrl(STORED, backgroundScope, failedView, { skipTargets += it.ids() }, fetch))
        assertNull(resolveBiliStreamsWithSpeculativePlayUrl(STORED, backgroundScope, pagelessView, { skipTargets += it.ids() }, fetch))
        runCurrent()

        assertEquals(2, cancelledFetches)
        assertTrue(skipTargets.isEmpty())
    }

    @Test
    fun `a discarded playurl that cannot be cancelled does not hold the result`() = runTest {
        val stalled = CompletableDeferred<Unit>()
        val fetch: suspend (String, Long) -> String = { bvid, cid ->
            requests += bvid to cid
            // B 站请求是阻塞调用，取消后也要等它自己返回
            if (cid == STORED.cid) withContext(NonCancellable) { stalled.await() }
            "streams:$bvid:$cid"
        }
        try {
            val refetched = async {
                resolveBiliStreamsWithSpeculativePlayUrl(STORED, backgroundScope, { yield(); resolved(BVID, 33L) }, {}, fetch)
            }
            val failed = async {
                resolveBiliStreamsWithSpeculativePlayUrl(STORED, backgroundScope, { yield(); null }, {}, fetch)
            }
            runCurrent()

            assertTrue("a stale cid is refetched without waiting for the stalled request", refetched.isCompleted)
            assertEquals("streams:$BVID:33", refetched.await())
            assertTrue("a failed view is reported without waiting for the stalled request", failed.isCompleted)
            assertNull(failed.await())
        } finally {
            stalled.complete(Unit)
        }
    }

    @Test
    fun `without stored ids playurl waits for the view`() = runTest {
        val view = CompletableDeferred<ResolvedBiliSong?>()

        val streams = async { resolve(storedIds = null) { view.await() } }
        runCurrent()

        assertTrue(requests.isEmpty())
        view.complete(resolved(BVID, 22L))
        assertEquals("streams:$BVID:22", streams.await())
        assertEquals(listOf(BVID to 22L), requests)
    }

    @Test
    fun `a confirmed speculative playurl failure is reported without a second request`() = runTest {
        val failure = runCatching { resolve(STORED, failStored = true) { resolved(BVID, 22L) } }.exceptionOrNull()

        assertTrue("failure=$failure", failure is IOException)
        assertEquals(listOf(BVID to 22L), requests)
    }

    private suspend fun TestScope.resolve(
        storedIds: BiliStoredPlaybackIds?,
        failStored: Boolean = false,
        resolveSong: suspend () -> ResolvedBiliSong?
    ): String? = resolveBiliStreamsWithSpeculativePlayUrl(
        storedIds = storedIds,
        speculationScope = backgroundScope,
        // view 至少挂起一次，让并行的 playurl 先发出，和真实网络请求的时序一致
        resolveSong = { yield(); resolveSong() },
        onResolved = { skipTargets += it.ids() },
        fetchStreams = { bvid, cid ->
            requests += bvid to cid
            if (failStored && storedIds == BiliStoredPlaybackIds(bvid, cid)) throw IOException("playurl -412")
            "streams:$bvid:$cid"
        }
    )

    private fun ResolvedBiliSong.ids() = videoInfo.bvid to cid

    private fun resolved(bvid: String, cid: Long) = ResolvedBiliSong(
        avid = 123L,
        cid = cid,
        videoInfo = VideoBasicInfo(
            aid = 123L, bvid = bvid, title = "song", coverUrl = "", desc = "", durationSec = 200,
            ownerMid = 0L, ownerName = "artist", ownerFace = "",
            stats = VideoStats(0L, 0L, 0L, 0L, 0L, 0L, 0L),
            pages = listOf(VideoPage(cid, 1, "song", 200, 0, 0))
        ),
        pageInfo = VideoPage(cid, 1, "song", 200, 0, 0)
    )

    private companion object {
        const val BVID = "BV1uVRiBXETe"
        const val OTHER_BVID = "BV1xx411c7mD"
        val STORED = BiliStoredPlaybackIds(bvid = BVID, cid = 22L)
    }
}
