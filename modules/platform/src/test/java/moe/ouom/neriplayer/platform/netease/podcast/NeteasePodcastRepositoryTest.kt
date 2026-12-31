package moe.ouom.neriplayer.platform.netease.podcast

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseApiException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NeteasePodcastRepositoryTest {
    private val dispatcher = StandardTestDispatcher()
    private val requests = Requests()
    private val repository = NeteasePodcastRepository(requests, dispatcher)

    @Test
    fun `subscriptions are read page by page without repeats`() = runTest(dispatcher) {
        requests.account = "a"
        requests.subscriptions = { offset ->
            when (offset) {
                0 -> page(1L..3L, more = true)
                100 -> page(3L..4L, more = false)
                else -> error("asked for a page after the last one")
            }
        }
        repository.refreshSubscriptions()
        assertEquals(listOf(1L, 2L, 3L, 4L), ids())
    }

    @Test
    fun `an endless list stops`() = runTest(dispatcher) {
        requests.account = "a"
        var calls = 0
        requests.subscriptions = { calls++; page(1L..2L, more = true) }
        repository.refreshSubscriptions()
        assertEquals(listOf(1L, 2L), ids())
        assertEquals(20, calls)
    }

    @Test
    fun `cancelling stops before the next page and lets the next refresh in`() = runTest(dispatcher) {
        requests.account = "a"
        var calls = 0
        var refresh: Job? = null
        // 真实的请求是阻塞的，取消时那一页还是会回来
        requests.subscriptions = { calls++; refresh?.cancel(); page(1L..2L, more = true) }
        refresh = launch { repository.refreshSubscriptions() }
        refresh.join()
        assertEquals(1, calls)
        assertNull(ids())

        requests.subscriptions = { page(3L..3L) }
        repository.refreshSubscriptions()
        assertEquals(listOf(3L), ids())
    }

    @Test
    fun `signing out clears the list without a request`() = runTest(dispatcher) {
        requests.account = "a"
        requests.subscriptions = { page(1L..1L) }
        repository.refreshSubscriptions()
        assertTrue(repository.signedIn)

        requests.account = null
        requests.subscriptions = { error("signed out") }
        repository.refreshSubscriptions()
        assertNull(ids())
        assertFalse(repository.signedIn)
    }

    @Test
    fun `an answer for the previous account is thrown away`() = runTest(dispatcher) {
        requests.account = "a"
        requests.subscriptions = { requests.account = "b"; page(1L..1L) }
        repository.refreshSubscriptions()
        assertNull(ids())
    }

    @Test
    fun `another account does not see the previous one's list`() = runTest(dispatcher) {
        requests.account = "a"
        requests.subscriptions = { page(1L..1L) }
        repository.refreshSubscriptions()
        repository.forgetOtherAccount()
        assertEquals("still the same account", listOf(1L), ids())

        requests.account = "b"
        repository.forgetOtherAccount()
        assertNull(ids())
    }

    @Test
    fun `subscribing changes the list only after the server agreed`() = runTest(dispatcher) {
        requests.account = "a"
        requests.subscriptions = { page(1L..2L) }
        repository.refreshSubscriptions()

        repository.setSubscribed(NeteasePodcastRadio(3L, "New"), subscribed = true)
        assertEquals("a new one comes first", listOf(3L, 1L, 2L), ids())
        repository.setSubscribed(NeteasePodcastRadio(1L, "Old"), subscribed = false)
        assertEquals(listOf(3L, 2L), ids())
        assertEquals(listOf(3L to true, 1L to false), requests.changes)

        requests.changeResult = """{"code":301}"""
        val refused = runCatching { repository.setSubscribed(NeteasePodcastRadio(2L, "Kept"), subscribed = false) }
        assertEquals(301, (refused.exceptionOrNull() as NeteaseApiException).code)
        assertEquals(listOf(3L, 2L), ids())
    }

    @Test
    fun `a change waits for a refresh that is already running`() = runTest(dispatcher) {
        requests.account = "a"
        val answer = CompletableDeferred<Unit>()
        requests.subscriptions = { answer.await(); page(1L..1L) }
        val refresh = launch { repository.refreshSubscriptions() }
        runCurrent()
        val change = launch { repository.setSubscribed(NeteasePodcastRadio(9L, "New"), subscribed = true) }
        runCurrent()
        assertEquals(emptyList<Any>(), requests.changes)

        answer.complete(Unit)
        refresh.join()
        change.join()
        assertEquals("the refresh did not wipe the new one", listOf(9L, 1L), ids())
    }

    @Test
    fun `a waiting change is not sent for another account`() = runTest(dispatcher) {
        requests.account = "a"
        val answer = CompletableDeferred<Unit>()
        requests.subscriptions = { answer.await(); page(1L..1L) }
        launch { repository.refreshSubscriptions() }
        runCurrent()
        var result: Result<Unit>? = null
        launch { result = runCatching { repository.setSubscribed(NeteasePodcastRadio(1L, "Kept"), subscribed = false) } }
        runCurrent()
        requests.account = "b"
        answer.complete(Unit)
        runCurrent()
        assertTrue(result?.isFailure == true)
        assertEquals(emptyList<Any>(), requests.changes)
    }

    @Test
    fun `a category with hardly anything popular is filled with its recommendations`() = runTest(dispatcher) {
        requests.hot = { category, offset -> if (offset == 0) page(1L..2L, more = category == 3L) else page(5L..5L) }
        requests.recommendedIn = { page(2L..4L, more = true) }
        val filled = repository.hot(categoryId = 4L)
        assertEquals(listOf(1L, 2L, 3L, 4L), filled.items.map { it.id })
        assertFalse("there is nothing after it", filled.hasMore)

        requests.recommendedIn = { error("not needed") }
        assertTrue(repository.hot(categoryId = 3L).hasMore)
        assertEquals("the end of a full category", listOf(5L), repository.hot(categoryId = 3L, offset = 30).items.map { it.id })
        assertEquals("no category", 2, repository.hot().items.size)
    }

    @Test
    fun `a category shows whichever list answered`() = runTest(dispatcher) {
        requests.hot = { _, _ -> """{"code":406}""" }
        requests.recommendedIn = { page(2L..3L) }
        assertEquals(listOf(2L, 3L), repository.hot(categoryId = 4L).items.map { it.id })

        requests.recommendedIn = { """{"code":400}""" }
        val refused = runCatching { repository.hot(categoryId = 4L) }.exceptionOrNull()
        assertEquals("the popular list says why", 406, (refused as NeteaseApiException).code)

        requests.hot = { _, _ -> page(1L..1L) }
        assertEquals(listOf(1L), repository.hot(categoryId = 4L).items.map { it.id })
        requests.hot = { _, _ -> page(LongRange.EMPTY) }
        val unknown = runCatching { repository.hot(categoryId = 4L) }.exceptionOrNull()
        assertEquals("the page keeps what it shows", 400, (unknown as NeteaseApiException).code)
        requests.recommendedIn = { page(LongRange.EMPTY) }
        assertEquals("nothing at all is not an error", emptyList<Any>(), repository.hot(categoryId = 4L).items)
    }

    @Test
    fun `episodes that were listed or found keep their own number`() = runTest(dispatcher) {
        val listed = """{"code":200,"programs":[{"id":501,"name":"A","mainTrackId":9001}]}"""
        requests.programs = listed
        requests.foundPrograms = """{"code":200,"data":{"resources":[{"baseInfo":{"id":502,"name":"B","mainTrackId":9002}}]}}"""
        repository.programs(11L)
        repository.searchPrograms("B")
        assertEquals(501L, repository.programIdOf(9001L, "A", "Podcast"))
        assertEquals(502L, repository.programIdOf(9002L, "B", "Podcast"))
    }

    private fun ids() = repository.subscriptions.value?.map { it.id }

    private fun page(ids: LongRange, more: Boolean = false) =
        """{"code":200,"hasMore":$more,"djRadios":[${ids.joinToString { """{"id":$it,"name":"Podcast $it"}""" }}]}"""

    /** 没有设置的都不该被用到 */
    private class Requests : NeteasePodcastRequests {
        override var account: String? = null
        var subscriptions: suspend (offset: Int) -> String = { error("not expected") }
        var hot: (category: Long?, offset: Int) -> String = { _, _ -> error("not expected") }
        var recommendedIn: (category: Long) -> String = { error("not expected") }
        var programs: String? = null
        var foundPrograms: String? = null
        var changeResult = """{"code":200}"""
        val changes = ArrayList<Pair<Long, Boolean>>()

        override suspend fun subscriptions(limit: Int, offset: Int): String = subscriptions.invoke(offset)
        override fun setSubscribed(radioId: Long, subscribed: Boolean): String = changeResult.also { changes += radioId to subscribed }

        override fun categories(): String = error("not expected")
        override fun recommended(): String = error("not expected")
        override fun hot(categoryId: Long?, limit: Int, offset: Int): String = hot.invoke(categoryId, offset)
        override fun recommendedIn(categoryId: Long, limit: Int): String = recommendedIn.invoke(categoryId)
        override fun radio(radioId: Long): String = error("not expected")
        override fun hostRadios(userId: Long): String = error("not expected")
        override fun programs(radioId: Long, limit: Int, offset: Int, oldestFirst: Boolean): String = programs ?: error("not expected")
        override suspend fun songDetail(songId: Long): String = error("not expected")
        override suspend fun searchRadios(keyword: String, limit: Int): String = error("not expected")
        override fun searchPrograms(keyword: String, limit: Int, offset: Int): String = foundPrograms ?: error("not expected")
    }
}
