package moe.ouom.neriplayer.ui.bigscreen.library

import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicProfile
import moe.ouom.neriplayer.platform.subsonic.repository.ServerBrowsePage
import moe.ouom.neriplayer.ui.viewmodel.server.ServerExploreSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BigServerPagingTest {
    private val asked = mutableListOf<String>()
    private val retried = mutableListOf<String>()

    private fun server(id: String, hasMore: Boolean, failed: Boolean = false) = ServerExploreSection(
        SubsonicProfile(id, id, "https://$id.example.com", "neri"), ServerBrowsePage(hasMore = hasMore),
        error = if (failed) CoreCommonR.string.server_error_load_accounts else null
    )

    private fun List<ServerExploreSection>.next(offline: Boolean = false) = more(offline, { asked += it }, { retried += it })

    @Test
    fun `only servers with another page are asked`() {
        listOf(server("a", hasMore = true), server("b", hasMore = false), server("c", hasMore = true)).next().load()
        assertEquals(listOf("a", "c"), asked)
    }

    @Test
    fun `one broken server does not stop the others`() {
        assertNull(listOf(server("a", hasMore = true, failed = true), server("b", hasMore = true)).next().error)
        listOf(server("a", hasMore = true, failed = true), server("b", hasMore = true)).next().load()
        assertEquals("the broken one does not hold up the next page", listOf("b"), asked)
        assertTrue(retried.isEmpty())
        assertNotNull(listOf(server("a", hasMore = true, failed = true), server("b", hasMore = false)).next().error)
    }

    @Test
    fun `a server that never answered can be retried below the albums of the others`() {
        val more = listOf(server("a", hasMore = false, failed = true), server("b", hasMore = false)).next()
        assertTrue(more.available)
        assertNotNull(more.error)
        more.load()
        assertEquals(listOf("a"), retried)
        assertTrue(asked.isEmpty())
        assertFalse(listOf(server("a", hasMore = false, failed = true)).next(offline = true).available)
    }

    @Test
    fun `nothing is asked without a connection`() {
        val servers = listOf(server("a", hasMore = true))
        assertTrue(servers.next().available)
        assertFalse(servers.next(offline = true).available)
        assertFalse(listOf(server("a", hasMore = false)).next().available)
    }
}
