package moe.ouom.neriplayer.platform.comments.repository

import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseApiException
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.comments.CommentMemoryCache
import moe.ouom.neriplayer.data.model.comments.CommentError
import moe.ouom.neriplayer.data.model.comments.CommentPlatform
import moe.ouom.neriplayer.data.model.comments.CommentSource
import moe.ouom.neriplayer.data.model.comments.CommentSort
import moe.ouom.neriplayer.data.model.comments.CommentReplyTarget
import moe.ouom.neriplayer.data.model.comments.NeteaseCommentThread
import moe.ouom.neriplayer.platform.comments.CommentApiException
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import moe.ouom.neriplayer.data.model.bilibili.video.VideoBasicInfo
import moe.ouom.neriplayer.data.model.bilibili.video.VideoPage
import moe.ouom.neriplayer.data.model.bilibili.video.VideoStats

class CommentRepositoryPagingTest {
    private val cache = CommentMemoryCache()

    @Test
    fun `netease floor passes time cursor and rejects a stalled response`(): Unit = runBlocking {
        val client = mock(NeteaseClient::class.java)
        val repository = NeteaseCommentRepository(cache) { client }
        val source = CommentSource(CommentPlatform.NETEASE, AID)
        `when`(client.getSongCommentReplies(AID, "42", 20, null)).thenReturn(
            """{"code":200,"data":{"comments":[{"commentId":43}],"hasMore":true,"time":100}}"""
        )
        `when`(client.getSongCommentReplies(AID, "42", 20, "100")).thenReturn(
            """{"code":200,"data":{"comments":[{"commentId":43}],"hasMore":true,"time":100}}"""
        )
        val first = repository.loadReplies(source, "42", 1, 20)
        assertEquals("100", first.nextCursor)
        val failure = runCatching { repository.loadReplies(source, "42", 2, 20, first.nextCursor) }.exceptionOrNull()
        assertTrue(failure is CommentApiException)
        verify(client).getSongCommentReplies(AID, "42", 20, "100")
    }

    @Test
    fun `a podcast episode reads and writes the comments of its programme`(): Unit = runBlocking {
        val client = mock(NeteaseClient::class.java)
        val thread = NeteaseCommentThread.PODCAST_EPISODE
        val repository = NeteaseCommentRepository(cache, episodeProgramId = { if (it.podcastName == "Show") 501L else null }) { client }
        val source = CommentSource(CommentPlatform.NETEASE, AID, resourceTitle = "Episode", neteaseThread = thread, podcastName = "Show")
        `when`(client.getSongCommentsCancellable(501L, 1, 20, 2, null, thread)).thenReturn(neteasePage(1..1, false))
        assertEquals(1, repository.loadComments(source, 1, 20).comments.size)
        assertEquals(1, repository.cachedComments(source, 20, CommentSort.HOT)?.comments?.size)
        assertNull("the song has other comments", repository.cachedComments(CommentSource(CommentPlatform.NETEASE, AID), 20, CommentSort.HOT))

        `when`(client.getSongCommentReplies(501L, "42", 20, null, thread)).thenReturn("""{"code":200,"data":{"comments":[{"commentId":43}]}}""")
        assertEquals(1, repository.loadReplies(source, "42", 1, 20).comments.size)
        `when`(client.setSongCommentLiked(501L, "1", true, thread)).thenReturn("""{"code":200}""")
        repository.setLiked(source, "1", true)
        assertNull("the like is old", repository.cachedComments(source, 20, CommentSort.HOT))
        repository.loadComments(source, 1, 20)
        `when`(client.sendSongComment(501L, "text", null, thread)).thenReturn("""{"code":200}""")
        repository.sendComment(source, "text")
        assertNull("the new comment is missing", repository.cachedComments(source, 20, CommentSort.HOT))

        `when`(client.getSongCommentsCancellable(AID, 1, 20, 2, null)).thenReturn(neteasePage(1..2, false))
        val lookalike = source.copy(podcastName = "Album")
        assertEquals("it only looked like an episode", 2, repository.loadComments(lookalike, 1, 20).comments.size)
        `when`(client.sendSongComment(AID, "text", null)).thenReturn("""{"code":200}""")
        repository.sendComment(CommentSource(CommentPlatform.NETEASE, AID), "text")
        assertNull("the same song under the other name", repository.cachedComments(lookalike, 20, CommentSort.HOT))
    }

    @Test
    fun `an episode that cannot be found says so`(): Unit = runBlocking {
        val source = CommentSource(CommentPlatform.NETEASE, AID, neteaseThread = NeteaseCommentThread.PODCAST_EPISODE)
        var code = 404
        val repository = NeteaseCommentRepository(cache, episodeProgramId = { throw NeteaseApiException(code, null) }) { mock(NeteaseClient::class.java) }
        val failure = runCatching { repository.loadComments(source, 1, 20) }.exceptionOrNull()
        assertEquals("nobody deleted the comments", CommentError.UNKNOWN, (failure as CommentApiException).reason)
        code = 406
        val refused = runCatching { repository.loadComments(source, 1, 20) }.exceptionOrNull()
        assertEquals(CommentError.THROTTLED, (refused as CommentApiException).reason)
    }

    @Test
    fun `a podcast and a song with the same number are cached apart`(): Unit = runBlocking {
        val client = mock(NeteaseClient::class.java)
        val repository = NeteaseCommentRepository(cache) { client }
        val podcast = CommentSource(CommentPlatform.NETEASE, AID, neteaseThread = NeteaseCommentThread.PODCAST)
        `when`(client.getSongCommentsCancellable(AID, 1, 20, 2, null, NeteaseCommentThread.PODCAST)).thenReturn(neteasePage(1..3, false))
        assertEquals(3, repository.loadComments(podcast, 1, 20).comments.size)
        assertNull(repository.cachedComments(CommentSource(CommentPlatform.NETEASE, AID), 20, CommentSort.HOT))
    }

    @Test
    fun `netease send invalidates anonymous cache and preserves platform rejection`(): Unit = runBlocking {
        val client = mock(NeteaseClient::class.java)
        val repository = NeteaseCommentRepository(cache) { client }
        val source = CommentSource(CommentPlatform.NETEASE, AID)
        `when`(client.getSongCommentsCancellable(AID, 1, 20, 2, null)).thenReturn(neteasePage(1..1, false))
        repository.loadComments(source, 1, 20)
        `when`(client.sendSongComment(AID, "text", "42")).thenReturn("""{"code":200}""")
        repository.sendComment(source, "text", CommentReplyTarget("42", "40", "user"))
        assertNull(cache.get("NETEASE", AID, 1))
        `when`(client.sendSongComment(AID, "text", null)).thenReturn("""{"code":250}""")
        val failure = runCatching { repository.sendComment(source, "text") }.exceptionOrNull()
        assertTrue(failure is CommentApiException)
        assertEquals(250, (failure as CommentApiException).code)
    }

    @Test
    fun `bilibili replies and writes use verified video identity and propagate closed comments`(): Unit = runBlocking {
        val client = biliClient()
        val repository = BiliCommentRepository(cache) { client }
        `when`(client.getVideoCommentReplies(AID, "42", 1, 20)).thenReturn(biliPage(43..44, 1, 2))
        assertEquals(listOf("43", "44"), repository.loadReplies(biliSource(), "42", 1, 20).comments.map { it.id })
        `when`(client.sendVideoComment(AID, "text", "42", "43")).thenReturn(JSONObject("""{"code":0}"""))
        repository.sendComment(biliSource(), "text", CommentReplyTarget("43", "42", "user"))
        verify(client).sendVideoComment(AID, "text", "42", "43")
        `when`(client.sendVideoComment(AID, "text", null, null)).thenReturn(JSONObject("""{"code":12002}"""))
        val failure = runCatching { repository.sendComment(biliSource(), "text") }.exceptionOrNull()
        assertTrue(failure is CommentApiException)
        assertEquals(CommentError.CLOSED, (failure as CommentApiException).reason)
    }

    @Test
    fun `netease passes newest cursor and isolates cached sorts`(): Unit = runBlocking {
        val client = mock(NeteaseClient::class.java)
        val source = CommentSource(CommentPlatform.NETEASE, AID)
        val repository = NeteaseCommentRepository(cache) { client }
        `when`(client.getSongCommentsCancellable(AID, 1, 20, 2, null)).thenReturn(neteasePage(1..2, false))
        `when`(client.getSongCommentsCancellable(AID, 1, 20, 3, null)).thenReturn(
            """{"code":200,"data":{"comments":[{"commentId":9}],"hasMore":true,"cursor":"12345"}}"""
        )
        `when`(client.getSongCommentsCancellable(AID, 2, 20, 3, "12345")).thenReturn(neteasePage(10..11, false))
        assertEquals(listOf("1", "2"), repository.loadComments(source, 1, 20).comments.map { it.id })
        val newest = repository.loadComments(source, 1, 20, sort = CommentSort.NEWEST)
        assertEquals(listOf("9"), newest.comments.map { it.id })
        assertEquals("12345", newest.nextCursor)
        repository.loadComments(source, 2, 20, sort = CommentSort.NEWEST, cursor = newest.nextCursor)
        repository.loadComments(source, 1, 20)
        verify(client, times(1)).getSongCommentsCancellable(AID, 1, 20, 2, null)
        verify(client).getSongCommentsCancellable(AID, 2, 20, 3, "12345")
    }

    @Test
    fun `bilibili newest uses time order instead of cached hot comments`(): Unit = runBlocking {
        val client = biliClient()
        `when`(client.getVideoComments(AID, 1, 20, 1)).thenReturn(biliPage(1..2, 1, 2))
        `when`(client.getVideoComments(AID, 1, 20, 0)).thenReturn(biliPage(9..10, 1, 2))
        val repository = BiliCommentRepository(cache) { client }
        repository.loadComments(biliSource(), 1, 20)
        assertEquals(listOf("9", "10"), repository.loadComments(biliSource(), 1, 20, sort = CommentSort.NEWEST).comments.map { it.id })
    }

    @Test
    fun `netease cached comments are isolated by login session and refreshed without losing fallback`(): Unit = runBlocking {
        val client = mock(NeteaseClient::class.java)
        val source = CommentSource(CommentPlatform.NETEASE, AID)
        val repository = NeteaseCommentRepository(cache) { client }
        `when`(client.getSongCommentsCancellable(AID, 1, 20, 2, null)).thenReturn(neteasePage(1..1, false))
        repository.loadComments(source, 1, 20)
        `when`(client.commentCacheSessionKey()).thenReturn("session-a")
        assertNull(repository.cachedComments(source, 20, CommentSort.HOT))
        `when`(client.getSongCommentsCancellable(AID, 1, 20, 2, null)).thenReturn(neteasePage(2..2, false), neteasePage(3..3, false))
        assertEquals("2", repository.loadComments(source, 1, 20).comments.single().id)
        assertEquals("2", repository.cachedComments(source, 20, CommentSort.HOT)?.comments?.single()?.id)
        assertEquals("2", repository.loadComments(source, 1, 20).comments.single().id)
        `when`(client.commentCacheSessionKey()).thenReturn("session-b")
        assertNull(repository.cachedComments(source, 20, CommentSort.HOT))
        assertEquals("3", repository.loadComments(source, 1, 20).comments.single().id)
        `when`(client.getSongCommentsCancellable(AID, 1, 20, 2, null)).thenThrow(IllegalStateException("offline"))
        assertTrue(runCatching { repository.loadComments(source, 1, 20, forceRefresh = true) }.isFailure)
        assertEquals("3", repository.cachedComments(source, 20, CommentSort.HOT)?.comments?.single()?.id)
        `when`(client.commentCacheSessionKey()).thenReturn(null)
        assertEquals("1", repository.cachedComments(source, 20, CommentSort.HOT)?.comments?.single()?.id)
    }

    @Test
    fun `bilibili caches verified identity separately for each session`(): Unit = runBlocking {
        val client = biliClient()
        val repository = BiliCommentRepository(cache) { client }
        `when`(client.commentCacheSessionKey()).thenReturn("session-a")
        `when`(client.getVideoComments(AID, 1, 20, 1)).thenReturn(biliPage(1..1, 1, 1), biliPage(2..2, 1, 1))
        assertNull(repository.cachedComments(biliSource(), 20, CommentSort.HOT))
        repository.loadComments(biliSource(), 1, 20)
        assertEquals("1", repository.cachedComments(biliSource(), 20, CommentSort.HOT)?.comments?.single()?.id)
        `when`(client.commentCacheSessionKey()).thenReturn("session-b")
        assertNull(repository.cachedComments(biliSource(), 20, CommentSort.HOT))
        repository.loadComments(biliSource(), 1, 20)
        assertEquals("2", repository.cachedComments(biliSource(), 20, CommentSort.HOT)?.comments?.single()?.id)
        assertNull(repository.cachedComments(biliSource().copy(secondaryId = "different"), 20, CommentSort.HOT))
        `when`(client.getVideoComments(AID, 1, 20, 1)).thenThrow(IllegalStateException("offline"))
        assertTrue(runCatching { repository.loadComments(biliSource(), 1, 20, forceRefresh = true) }.isFailure)
        assertEquals("2", repository.cachedComments(biliSource(), 20, CommentSort.HOT)?.comments?.single()?.id)
        `when`(client.commentCacheSessionKey()).thenReturn(null)
        assertNull(repository.cachedComments(biliSource(), 20, CommentSort.HOT))
    }

    @Test
    fun `netease like checks business response and invalidates cached pages`(): Unit = runBlocking {
        val client = mock(NeteaseClient::class.java)
        val source = CommentSource(CommentPlatform.NETEASE, AID)
        val repository = NeteaseCommentRepository(cache) { client }
        `when`(client.getSongCommentsCancellable(AID, 1, 20, 2, null)).thenReturn(neteasePage(1..1, false))
        `when`(client.setSongCommentLiked(AID, "1", true)).thenReturn("""{"code":200}""")
        repository.loadComments(source, 1, 20)
        repository.setLiked(source, "1", true)
        assertNull(cache.get("NETEASE", AID, 1))
        `when`(client.setSongCommentLiked(AID, "1", false)).thenReturn("""{"code":301}""")
        val failure = runCatching { repository.setLiked(source, "1", false) }.exceptionOrNull()
        assertTrue(failure is CommentApiException)
        assertEquals(CommentError.PERMISSION, (failure as CommentApiException).reason)
    }

    @Test
    fun `newest rejects stalled cursor instead of repeating a page`(): Unit = runBlocking {
        val client = mock(NeteaseClient::class.java)
        `when`(client.getSongCommentsCancellable(AID, 2, 20, 3, "12345")).thenReturn(
            """{"code":200,"data":{"comments":[{"commentId":1}],"hasMore":true,"cursor":"12345"}}"""
        )
        val failure = runCatching {
            NeteaseCommentRepository(cache) { client }.loadComments(
                CommentSource(CommentPlatform.NETEASE, AID), 2, 20, sort = CommentSort.NEWEST, cursor = "12345"
            )
        }.exceptionOrNull()
        assertTrue(failure is CommentApiException)
    }

    @Before
    fun setUp() {
        cache.clear()
    }

    @After
    fun tearDown() {
        cache.clear()
    }

    private suspend fun biliClient(): BiliClient = mock(BiliClient::class.java).also { client ->
        `when`(client.hasCommentLogin()).thenReturn(false)
        `when`(client.getVideoBasicInfoByAvid(AID)).thenReturn(
            VideoBasicInfo(
                aid = AID, bvid = "BV1test", title = "song", coverUrl = "", desc = "", durationSec = 1,
                ownerMid = 0L, ownerName = "", ownerFace = "",
                stats = VideoStats(0L, 0L, 0L, 0L, 0L, 0L, 0L),
                pages = listOf(VideoPage(456L, 1, "song", 1, 0, 0))
            )
        )
    }

    private fun biliSource() = CommentSource(CommentPlatform.BILIBILI, AID, hasExplicitResourceId = true)

    private fun biliPage(ids: IntRange, page: Int, total: Int) = JSONObject(
        """{"code":0,"data":{"page":{"num":$page,"size":20,"count":$total},"replies":[""" +
            ids.joinToString(",") { """{"rpid":$it}""" } + "]}}"
    )

    private fun neteasePage(ids: IntRange, more: Boolean) =
        """{"code":200,"total":40,"more":$more,"comments":[""" +
            ids.joinToString(",") { """{"commentId":$it}""" } + "]}"

    private companion object {
        const val AID = 9912345L
    }
}
