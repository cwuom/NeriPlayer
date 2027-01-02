package moe.ouom.neriplayer.ui.bigscreen.library

import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicProfile
import moe.ouom.neriplayer.platform.subsonic.repository.ServerBrowsePage
import moe.ouom.neriplayer.ui.bigscreen.component.BigMore
import moe.ouom.neriplayer.ui.viewmodel.server.ServerExploreSection
import moe.ouom.neriplayer.ui.viewmodel.server.ServerPlaylistSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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

    private fun playlists(loading: Boolean = false, failed: Boolean = false) = listOf(
        ServerPlaylistSection(
            SubsonicProfile("a", "a", "https://a.example.com", "neri"), loading = loading,
            error = if (failed) CoreCommonR.string.server_error_load_accounts else null
        )
    )

    private var playlistRetries = 0

    private fun BigMore.with(playlists: List<ServerPlaylistSection>, offline: Boolean = false) = withPlaylists(playlists, offline) { playlistRetries++ }

    @Test
    fun `missing playlists wait until the albums are all there`() {
        val more = listOf(server("a", hasMore = true)).next()
        assertSame(more, more.with(playlists(failed = true)))

        val end = listOf(server("a", hasMore = false)).next().with(playlists(failed = true))
        assertTrue(end.available)
        assertNotNull(end.error)
        end.load()
        assertEquals(1, playlistRetries)
        assertTrue("no album is asked again", asked.isEmpty() && retried.isEmpty())
    }

    @Test
    fun `one press gets missing playlists and albums together`() {
        val more = listOf(server("a", hasMore = false, failed = true)).next().with(playlists(failed = true))
        more.load()
        assertEquals(listOf("a"), retried)
        assertEquals(1, playlistRetries)
    }

    @Test
    fun `the last row stays while the playlists are asked again`() {
        val more = listOf(server("a", hasMore = false)).next().with(playlists(loading = true))
        assertTrue(more.available)
        assertTrue(more.loading)
        assertNull(more.error)
    }

    @Test
    fun `playlists that arrived or cannot be asked leave the albums alone`() {
        val more = listOf(server("a", hasMore = false)).next()
        assertSame(more, more.with(playlists()))
        assertSame(more, more.with(playlists(failed = true), offline = true))
    }
}
