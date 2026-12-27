package moe.ouom.neriplayer.ui.viewmodel.podcast

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PodcastPagesTest {
    private val asked = ArrayList<Int>()

    private fun TestScope.pages() = PodcastPages<Int>(backgroundScope, pageSize = 30) { it }

    private fun page(vararg items: Int, more: Boolean = true) = NeteasePodcastPage(items.toList(), more)

    @Test
    fun `short pages move on by what was asked for and repeats are dropped`() = runTest {
        val pages = pages()
        pages.open { offset -> asked += offset; if (offset == 0) page(1, 2) else page(2, 3, more = false) }
        runCurrent()
        assertTrue(pages.state.value.hasMore)
        pages.loadMore()
        runCurrent()
        assertEquals(listOf(0, 30), asked)
        assertEquals(PodcastListState(listOf(1, 2, 3)), pages.state.value)

        pages.loadMore()
        runCurrent()
        assertEquals("there is nothing after the last page", listOf(0, 30), asked)
    }

    @Test
    fun `a page with nothing new is skipped and a run of them is the end`() = runTest {
        val pages = pages()
        pages.open { offset -> asked += offset; if (offset == 60) page(2) else page(1) }
        runCurrent()
        pages.loadMore()
        runCurrent()
        assertEquals("the second page only repeated the first", listOf(0, 30, 60), asked)
        assertEquals(listOf(1, 2), pages.state.value.items)

        pages.loadMore()
        runCurrent()
        assertEquals(listOf(0, 30, 60, 90, 120, 150), asked)
        assertFalse(pages.state.value.hasMore)
    }

    @Test
    fun `a failed page keeps the list and is tried again where it stopped`() = runTest {
        val pages = pages()
        var broken = false
        pages.open { offset -> asked += offset; if (broken) throw IOException("offline") else page(offset + 1) }
        runCurrent()
        broken = true
        pages.loadMore()
        runCurrent()
        assertNotNull(pages.state.value.error)
        assertFalse("scrolling does not hammer a broken connection", pages.state.value.hasMore)
        assertEquals(listOf(1), pages.state.value.items)

        broken = false
        pages.retry()
        runCurrent()
        assertEquals(listOf(0, 30, 30), asked)
        assertEquals(listOf(1, 31), pages.state.value.items)
        assertNull(pages.state.value.error)
    }

    @Test
    fun `a late answer does not cover the newer list`() = runTest {
        val pages = pages()
        val late = CompletableDeferred<Unit>()
        pages.open { late.await(); page(1) }
        runCurrent()
        assertTrue(pages.state.value.refreshing)
        pages.open { page(2, more = false) }
        late.complete(Unit)
        runCurrent()
        assertEquals(PodcastListState(listOf(2)), pages.state.value)
    }

    @Test
    fun `refreshing can leave the old list on screen`() = runTest {
        val pages = pages()
        pages.open { page(1) }
        runCurrent()
        val answer = CompletableDeferred<Unit>()
        pages.open(keepItems = true) { answer.await(); page(2) }
        assertEquals(PodcastListState(listOf(1), loading = true, refreshing = true), pages.state.value)

        pages.open { answer.await(); page(3) }
        assertEquals("another source starts empty", emptyList<Int>(), pages.state.value.items)
    }

    @Test
    fun `a refresh that fails halfway still replaces the old list when it is tried again`() = runTest {
        val pages = pages()
        pages.open { page(1, 2, more = false) }
        runCurrent()
        var broken = true
        pages.open(keepItems = true) { offset ->
            asked += offset
            if (offset == 0) page() else if (broken) throw IOException("offline") else page(2, 3, more = false)
        }
        runCurrent()
        assertEquals("the old list stays while there is nothing new", listOf(1, 2), pages.state.value.items)
        assertNotNull(pages.state.value.error)

        broken = false
        pages.retry()
        assertTrue(pages.state.value.refreshing)
        runCurrent()
        assertEquals("the empty first page is not asked for again", listOf(0, 30, 30), asked)
        assertEquals(PodcastListState(listOf(2, 3)), pages.state.value)
    }

    @Test
    fun `offline neither asks for the next page nor tries again`() = runTest {
        val pages = pages()
        var broken = false
        pages.open { offset -> asked += offset; if (broken) throw IOException("offline") else page(offset + 1) }
        runCurrent()
        pages.offline = true
        pages.loadMore()
        runCurrent()
        assertEquals(listOf(0), asked)
        assertTrue("the rest is still there for later", pages.state.value.hasMore)

        pages.offline = false
        broken = true
        pages.loadMore()
        runCurrent()
        pages.offline = true
        pages.retry()
        runCurrent()
        assertEquals(listOf(0, 30), asked)
    }

    @Test
    fun `going offline while skipping repeats leaves the rest for later`() = runTest {
        val pages = pages()
        pages.open { offset -> asked += offset; if (offset == 30) pages.offline = true; page(if (offset == 60) 2 else 1) }
        runCurrent()
        pages.loadMore()
        runCurrent()
        assertEquals("the page after the repeat is not asked for", listOf(0, 30), asked)
        assertEquals(PodcastListState(listOf(1), hasMore = true), pages.state.value)

        pages.offline = false
        pages.loadMore()
        runCurrent()
        assertEquals(listOf(0, 30, 60), asked)
        assertEquals(listOf(1, 2), pages.state.value.items)
    }

    @Test
    fun `nothing happens before a source is opened`() = runTest {
        val pages = pages()
        pages.loadMore()
        pages.retry()
        runCurrent()
        assertEquals(PodcastListState<Int>(), pages.state.value)
    }
}
