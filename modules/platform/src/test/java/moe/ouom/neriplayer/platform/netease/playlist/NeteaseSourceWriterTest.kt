package moe.ouom.neriplayer.platform.netease.playlist

import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.netease.auth.NeteaseCookieRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyList
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

private typealias OpenSession = (Map<String, String>) -> NeteaseClient.FavoriteSession?

class NeteaseSourceWriterTest {
    private val client = mock(NeteaseClient::class.java)
    private val session = mock(NeteaseClient.FavoriteSession::class.java)
    private val repository = mock(NeteaseCookieRepository::class.java)
    private var cookies = mapOf("MUSIC_U" to "test")
    private val writer = checkNotNull(NeteasePlaylistSourceFetcher(client, repository).sourceWriter())
    private val firstBatch = (1L..NETEASE_PLAYLIST_ADD_BATCH_SIZE.toLong()).toList()
    private val allIds = firstBatch + 99L
    private val success = """{"code":200}"""
    private val owned = """{"code":200,"playlist":{"id":91,"creator":{"userId":42}}}"""

    init {
        doAnswer { it.getArgument<OpenSession>(0)(cookies) }.`when`(repository)
            .withCurrentCookies(any<OpenSession>() ?: { null })
        `when`(repository.getCookiesOnce()).thenAnswer { cookies }
        `when`(client.openFavoriteSession(once = true)).thenReturn(session)
        `when`(session.isCurrent).thenReturn(true)
        `when`(session.accountId()).thenReturn(42L)
    }

    @Test
    fun `only the logged in owner of this exact playlist can enable writing`() = runTest {
        `when`(client.getPlaylistDetailCancellable(91L, 1, 0)).thenReturn(
            owned,
            """{"code":200,"playlist":{"id":91,"creator":{"userId":43}}}""",
            """{"code":200,"playlist":{"id":92,"creator":{"userId":42}}}""",
            """{"code":200,"playlist":{"id":91}}""",
            """{"code":301}""",
            "invalid"
        )
        assertEquals(42L, writer.ownerId(91L))
        repeat(5) { assertNull(writer.ownerId(91L)) }
        cookies = emptyMap()
        assertNull(writer.ownerId(91L))
    }

    @Test
    fun `changing accounts or losing ownership between binding and adding blocks writes`() = runTest {
        `when`(client.getPlaylistDetailCancellable(91L, 1, 0)).thenReturn(
            owned, owned, """{"code":200,"playlist":{"id":91,"creator":{"userId":43}}}"""
        )
        assertEquals(42L, writer.ownerId(91L))
        assertTrue(writer.add(91L, 41L, allIds) { true }.isEmpty())
        assertTrue(writer.add(91L, 42L, allIds) { true }.isEmpty())
        verify(session, never()).addToPlaylist(eq(91L), anyList())
    }

    @Test
    fun `invalid or cancelled additions stop before opening an account session`() = runTest {
        assertTrue(writer.add(91L, 0L, allIds) { true }.isEmpty())
        assertTrue(writer.add(91L, 42L, emptyList()) { true }.isEmpty())
        assertTrue(writer.add(91L, 42L, listOf(-1L, 0L)) { true }.isEmpty())
        assertTrue(writer.add(91L, 42L, allIds) { false }.isEmpty())
        assertTrue(writer.add(0L, 42L, allIds) { true }.isEmpty())
        verify(client, never()).openFavoriteSession(once = true)
    }

    @Test
    fun `partial results contain only accepted ids and uncertain batches are never resent`() = runTest {
        `when`(client.getPlaylistDetailCancellable(91L, 1, 0)).thenReturn(owned)
        `when`(session.addToPlaylist(91L, firstBatch)).thenReturn(success)
        `when`(session.addToPlaylist(91L, listOf(99L))).thenReturn("""{"code":429}""")

        assertEquals(firstBatch.toSet(), writer.add(91L, 42L, allIds + listOf(-1L, 1L)) { true })
        verify(session).addToPlaylist(91L, listOf(99L))
    }

    @Test
    fun `disabling the source after a batch stops later writes`() = runTest {
        `when`(client.getPlaylistDetailCancellable(91L, 1, 0)).thenReturn(owned)
        var enabled = true
        `when`(session.addToPlaylist(91L, firstBatch)).thenAnswer {
            enabled = false
            success
        }
        assertEquals(firstBatch.toSet(), writer.add(91L, 42L, allIds) { enabled })
        verify(session, never()).addToPlaylist(91L, listOf(99L))
    }

    @Test
    fun `changed login stops later batches even before the client reloads its cookies`() = runTest {
        `when`(client.getPlaylistDetailCancellable(91L, 1, 0)).thenReturn(owned)
        `when`(session.addToPlaylist(91L, firstBatch)).thenAnswer {
            cookies = mapOf("MUSIC_U" to "another-test")
            success
        }
        assertEquals(firstBatch.toSet(), writer.add(91L, 42L, allIds) { true })
        verify(session, never()).addToPlaylist(91L, listOf(99L))
    }
}
