package moe.ouom.neriplayer.ui.viewmodel.podcast

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastCategory
import moe.ouom.neriplayer.data.model.settings.home.HomePodcastSubSectionIds
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseRiskControlException
import moe.ouom.neriplayer.platform.netease.podcast.NeteasePodcastRepository
import moe.ouom.neriplayer.ui.viewmodel.podcast.HomePodcastSource.HOT
import moe.ouom.neriplayer.ui.viewmodel.podcast.HomePodcastSource.RECOMMENDED
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HomePodcastFeedTest {
    private val loads = ArrayList<HomePodcastSource>()
    private var shown = emptyList<HomePodcastSectionState>()
    private var signedIn = false
    private var answer: suspend (HomePodcastSource) -> List<Long> = { listOf(1L, 2L) }

    private var categoryLoads = 0
    private var categories: suspend () -> List<NeteasePodcastCategory> = { emptyList() }
    private val shelves get() = shown.filterIsInstance<HomePodcastShelfState>()

    private fun TestScope.feed() = HomePodcastFeed(
        backgroundScope, { signedIn }, { source -> loads += source; answer(source).map(FakePodcastRequests::radio) },
        { categoryLoads++; categories() }
    ) { shown = it }

    private fun ids() = shelves.associate { it.source to it.section.items.map { radio -> radio.id } }

    @Test
    fun `nothing is requested before the home page loads or when the card is off`() = runTest {
        val feed = feed()
        feed.show(HomePodcastSubSectionIds.DEFAULT_ORDER)
        runCurrent()
        assertEquals("home has not asked yet", emptyList<Any>(), loads)

        feed.show(emptyList())
        feed.refresh()
        runCurrent()
        assertEquals("the card is off", emptyList<Any>(), loads)
        assertEquals(emptyList<Any>(), shown)
    }

    @Test
    fun `sections keep the chosen order and only the visible ones are requested`() = runTest {
        val feed = feed()
        feed.refresh()
        feed.show(listOf(HomePodcastSubSectionIds.HOT, "unknown"))
        assertTrue(shelves.single().section.loading)
        runCurrent()
        assertEquals(listOf(HOT), loads)

        feed.show(listOf(HomePodcastSubSectionIds.HOT, HomePodcastSubSectionIds.RECOMMENDED))
        runCurrent()
        assertEquals("the loaded one is not requested again", listOf(HOT, RECOMMENDED), loads)
        assertEquals(listOf(HOT, RECOMMENDED), shelves.map { it.source })

        feed.show(listOf(HomePodcastSubSectionIds.RECOMMENDED, HomePodcastSubSectionIds.HOT))
        assertEquals(listOf(RECOMMENDED, HOT), shelves.map { it.source })
        assertEquals(2, loads.size)
    }

    @Test
    fun `a failure shows its reason and leaves the other section alone`() = runTest {
        val feed = feed()
        answer = { if (it == HOT) throw IOException("offline") else listOf(1L) }
        feed.show(HomePodcastSubSectionIds.DEFAULT_ORDER)
        feed.refresh()
        runCurrent()
        assertEquals(listOf(1L), shelves.first { it.source == RECOMMENDED }.section.items.map { it.id })
        assertNotNull(shelves.first { it.source == HOT }.section.error)
    }

    @Test
    fun `risk control while signed out hides the section instead of showing an error`() = runTest {
        val feed = feed()
        answer = { throw NeteaseRiskControlException(-462, null) }
        feed.show(listOf(HomePodcastSubSectionIds.HOT))
        feed.refresh()
        runCurrent()
        assertEquals(emptyList<Any>(), shown)

        signedIn = true
        feed.refresh()
        runCurrent()
        assertNotNull(shelves.single().section.error)
    }

    @Test
    fun `going offline stops the requests and the next refresh starts over`() = runTest {
        val feed = feed()
        val slow = CompletableDeferred<Unit>()
        answer = { if (it == HOT) slow.await(); listOf(1L) }
        feed.show(HomePodcastSubSectionIds.DEFAULT_ORDER)
        feed.refresh()
        runCurrent()
        feed.cancel()
        assertEquals("what was loaded stays", mapOf(RECOMMENDED to listOf(1L)), ids())
        assertTrue(shelves.none { it.section.loading })

        slow.complete(Unit)
        feed.refresh()
        runCurrent()
        assertEquals(mapOf(RECOMMENDED to listOf(1L), HOT to listOf(1L)), ids())
    }

    @Test
    fun `categories take their place only once they are there`() = runTest {
        val feed = feed()
        val slow = CompletableDeferred<Unit>()
        val stories = NeteasePodcastCategory(3L, "Stories")
        categories = { slow.await(); listOf(stories, stories) }
        feed.show(listOf(HomePodcastSubSectionIds.HOT, HomePodcastSubSectionIds.CATEGORIES))
        feed.refresh()
        runCurrent()
        assertEquals("no empty box while they load", listOf(HOT), shelves.map { it.source })
        assertEquals(1, shown.size)
        slow.complete(Unit)
        runCurrent()
        assertEquals(HomePodcastCategoriesState(listOf(stories)), shown.last())

        categories = { throw IOException("offline") }
        feed.refresh()
        runCurrent()
        assertEquals("a failed refresh keeps the old ones", HomePodcastCategoriesState(listOf(stories)), shown.last())

        feed.show(listOf(HomePodcastSubSectionIds.HOT))
        assertEquals(1, shown.size)
        feed.show(HomePodcastSubSectionIds.DEFAULT_ORDER)
        runCurrent()
        assertEquals("hidden ones are asked for again and a failure takes no room", 3, categoryLoads)
        assertEquals(2, shown.size)
    }

    @Test
    fun `the shelf is short without repeats and only the popular list has more pages`() = runTest {
        val feed = feed()
        answer = { listOf(1L) + (1L..30L) }
        feed.show(listOf(HomePodcastSubSectionIds.HOT))
        feed.refresh()
        runCurrent()
        assertEquals((1L..12L).toList(), ids().getValue(HOT))

        val requests = FakePodcastRequests().apply { answer = { FakePodcastRequests.radios(1L, 2L, more = true) } }
        val repository = NeteasePodcastRepository(requests, StandardTestDispatcher(testScheduler))
        assertEquals(listOf(1L, 2L), HOT.page(repository, offset = 30).items.map { it.id })
        assertTrue(HOT.page(repository).hasMore)
        assertEquals(listOf(1L, 2L), RECOMMENDED.page(repository).items.map { it.id })
        assertFalse(RECOMMENDED.page(repository).hasMore)
        assertEquals(listOf("hot:all:30", "hot:all:0", "recommended", "recommended"), requests.calls)
        requests.calls.clear()
        val stories = PodcastCategorySource(NeteasePodcastCategory(3L, "Stories"))
        assertEquals(listOf(1L, 2L), stories.page(repository, offset = 30).items.map { it.id })
        assertEquals(listOf("hot:3:30"), requests.calls)
        assertEquals("each list has its own page", 3, setOf(stories.key, HOT.key, RECOMMENDED.key).size)
    }
}
