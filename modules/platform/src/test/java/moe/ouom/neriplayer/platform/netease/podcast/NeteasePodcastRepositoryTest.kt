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

    private fun ids() = repository.subscriptions.value?.map { it.id }

    private fun page(ids: LongRange, more: Boolean = false) =
        """{"code":200,"hasMore":$more,"djRadios":[${ids.joinToString { """{"id":$it,"name":"Podcast $it"}""" }}]}"""

    /** 只有订阅相关的会被用到 */
    private class Requests : NeteasePodcastRequests {
        override var account: String? = null
        var subscriptions: suspend (offset: Int) -> String = { error("not expected") }
        var changeResult = """{"code":200}"""
        val changes = ArrayList<Pair<Long, Boolean>>()

        override suspend fun subscriptions(limit: Int, offset: Int): String = subscriptions.invoke(offset)
        override fun setSubscribed(radioId: Long, subscribed: Boolean): String = changeResult.also { changes += radioId to subscribed }

        override fun categories(): String = error("not expected")
        override fun recommended(): String = error("not expected")
        override fun hot(categoryId: Long?, limit: Int, offset: Int): String = error("not expected")
        override fun radio(radioId: Long): String = error("not expected")
        override fun programs(radioId: Long, limit: Int, offset: Int, oldestFirst: Boolean): String = error("not expected")
        override suspend fun searchRadios(keyword: String, limit: Int): String = error("not expected")
        override fun searchPrograms(keyword: String, limit: Int): String = error("not expected")
    }
}
