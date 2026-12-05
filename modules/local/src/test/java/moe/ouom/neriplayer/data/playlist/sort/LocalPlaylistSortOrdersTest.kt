package moe.ouom.neriplayer.data.playlist.sort

import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSortField
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSortOrder
import org.junit.Assert.assertEquals
import org.junit.Test

class LocalPlaylistSortOrdersTest {
    @Test
    fun `orders round trip and default order is not stored`() {
        val byCount = LocalPlaylistSortOrder(LocalPlaylistSortField.PLAY_COUNT, descending = false)
        val reversed = LocalPlaylistSortOrder(LocalPlaylistSortField.CUSTOM, descending = true)
        var orders = updateLocalPlaylistSortOrders(emptyMap(), 7L, byCount)
        orders = updateLocalPlaylistSortOrders(orders, -2L, reversed)
        assertEquals(mapOf(7L to byCount, -2L to reversed), decodeLocalPlaylistSortOrders(encodeLocalPlaylistSortOrders(orders)))
        assertEquals(mapOf(-2L to reversed), updateLocalPlaylistSortOrders(orders, 7L, LocalPlaylistSortOrder.Default))
    }

    @Test
    fun `unknown or corrupted values fall back to the default order`() {
        assertEquals(emptyMap<Long, LocalPlaylistSortOrder>(), decodeLocalPlaylistSortOrders("not json"))
        assertEquals(
            mapOf(3L to LocalPlaylistSortOrder(LocalPlaylistSortField.TITLE, true)),
            decodeLocalPlaylistSortOrders("""{"1":"RATING:asc","2":"TITLE:sideways","x":"TITLE:asc","3":"TITLE:desc","4":"CUSTOM:asc"}""")
        )
        assertEquals(LocalPlaylistSortOrder.Default, LocalPlaylistSortOrder.decode(null))
        assertEquals(LocalPlaylistSortOrder.Default, LocalPlaylistSortOrder.decode("TITLE"))
    }
}
