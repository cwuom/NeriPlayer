package moe.ouom.neriplayer.ui.car.drive

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.bigscreen.collection.BigCollection
import moe.ouom.neriplayer.ui.bigscreen.collection.BigCollectionContent
import moe.ouom.neriplayer.ui.bigscreen.collection.CollectionStart as CarStart
import moe.ouom.neriplayer.ui.bigscreen.collection.collectionStartOf as carStartOf
import moe.ouom.neriplayer.ui.bigscreen.library.BigLibraryItem
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.SearchSource
import org.junit.Assert.assertEquals
import org.junit.Test

class CarDriveRulesTest {
    private val online = BigCollection.Netease(PlaylistSummary(7, "Online", "", 0, 3))

    private fun local(id: Long) = BigCollection.Local(id, "List $id", null)

    private fun songs(count: Int) = List(count) { SongItem(it.toLong(), "Song $it", "", "", 0L, 0L, null) }

    @Test
    fun `recent lists come first and nothing shows twice`() {
        val own = listOf(BigLibraryItem(local(1), "3 songs") { "cover" }, BigLibraryItem(local(2), null))
        val tiles = carDriveTiles(listOf(online, local(1)), own, localOnly = false)
        assertEquals(listOf("netease:7", "local:1", "local:2"), tiles.map { it.collection.key })
        assertEquals("the one that knows its cover stays", own[0], tiles[1])
    }

    @Test
    fun `only local music leaves the online lists out`() =
        assertEquals(listOf("local:1"), carDriveTiles(listOf(online, local(1)), emptyList(), localOnly = true).map { it.collection.key })

    @Test
    fun `there is never a long list to scroll through`() {
        val many = List(30) { BigLibraryItem(local(it.toLong()), null) }
        assertEquals(12, CarTileOrder().arrange(many, settled = true).size)
        assertEquals(12, CarTileOrder().arrange(many, settled = false).size)
    }

    private fun CarTileOrder.keys(settled: Boolean, vararg ids: Long) =
        arrange(ids.map { BigLibraryItem(local(it), null) }, settled).map { it.collection.key.removePrefix("local:").toLong() }

    @Test
    fun `a list that was just played does not move the others`() {
        val order = CarTileOrder()
        assertEquals(listOf(1L, 2L, 3L), order.keys(true, 1, 2, 3))
        assertEquals("3 is now the latest, 9 is new", listOf(1L, 2L, 3L, 9L), order.keys(true, 9, 3, 1, 2))
        assertEquals("a deleted list leaves", listOf(1L, 3L, 9L), order.keys(true, 9, 3, 1))
    }

    @Test
    fun `lists on the first screen are not pushed out by new ones`() {
        val order = CarTileOrder()
        val first = LongArray(12) { it.toLong() }
        order.keys(true, *first)
        assertEquals(first.toList(), order.keys(true, 50, 51, *first))
    }

    @Test
    fun `the order counts once the latest lists are known`() {
        val order = CarTileOrder()
        order.keys(false, 1, 2)
        assertEquals(listOf(9L, 1L, 2L), order.keys(true, 9, 1, 2))
    }

    @Test
    fun `a list starts once all of its songs are here`() {
        assertEquals(CarStart.Loading, start(BigCollectionContent(loading = true)))
        assertEquals(CarStart.Loading, start(BigCollectionContent(songs(2), loading = true, total = 5)))
        assertEquals("refreshing a saved list", CarStart.Ready, start(BigCollectionContent(songs(5), loading = true, total = 5)))
        assertEquals(CarStart.Ready, start(BigCollectionContent(songs(2), total = 5)))
        assertEquals(CarStart.Failed, start(BigCollectionContent()))
        assertEquals(CarStart.Failed, start(BigCollectionContent(error = UiText.Literal("offline"))))
    }

    @Test
    fun `a list with more pages is not complete yet`() {
        assertEquals("the total may be unknown", CarStart.Loading, start(BigCollectionContent(songs(2)), morePages = true))
        assertEquals("nothing to show on the first page", CarStart.Loading, start(BigCollectionContent(), morePages = true))
    }

    @Test
    fun `after a long wait the songs that are there start`() {
        assertEquals("the platform still says it is loading", CarStart.Ready, start(BigCollectionContent(songs(2), loading = true, total = 5), late = true))
        assertEquals(CarStart.Ready, start(BigCollectionContent(songs(2)), morePages = true, late = true))
        assertEquals("nothing to play yet", CarStart.Loading, start(BigCollectionContent(loading = true), late = true))
    }

    private fun start(content: BigCollectionContent, morePages: Boolean = false, late: Boolean = false) = carStartOf(content, morePages, late)

    @Test
    fun `speech is looked up in the first source that can search`() {
        val mod = SearchSource.Mod("a")
        val order = listOf(SearchSource.LINK_RECOGNITION, mod, SearchSource.BILIBILI)
        assertEquals(mod, carVoiceSource(order, listOf("a")))
        assertEquals(SearchSource.BILIBILI, carVoiceSource(order, emptyList()))
        assertEquals(SearchSource.NETEASE, carVoiceSource(listOf(SearchSource.LINK_RECOGNITION), emptyList()))
    }

    @Test
    fun `speech skips podcast source because it only finds shows`() {
        assertEquals(
            SearchSource.BILIBILI,
            carVoiceSource(listOf(SearchSource.NETEASE_PODCAST, SearchSource.BILIBILI), emptyList())
        )
        assertEquals(
            SearchSource.NETEASE,
            carVoiceSource(listOf(SearchSource.NETEASE_PODCAST), emptyList())
        )
    }
}
