package moe.ouom.neriplayer.platform.netease.playlist

import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.ArgumentMatchers.anyList
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify

class NeteaseLikedSongsAddTest {
    private val noPause: (Long) -> Unit = { error("unexpected backoff") }

    @Test
    fun `one rejected song is isolated from the rest of the batch`() = runTest {
        val client = client()
        `when`(client.addSongsToPlaylist(eq(91L), anyList())).thenAnswer { invocation ->
            if (2L in invocation.getArgument<List<Long>>(1)) """{"code":512,"message":"已下架"}""" else """{"code":200}"""
        }

        val result = add(client, listOf(1L, 2L, 3L))

        assertEquals(setOf(1L, 3L), result?.addedIds)
        assertEquals(mapOf(2L to NeteasePlaylistAddOutcome.Rejected(512, "已下架")), result?.rejections)
    }

    @Test
    fun `rate limiting backs off and then adds the batch`() = runTest {
        val client = client()
        val pauses = mutableListOf<Long>()
        `when`(client.addSongsToPlaylist(91L, listOf(1L)))
            .thenReturn("""{"code":405}""", """{"code":200}""")

        val result = add(client, listOf(1L), pauses::add)

        assertEquals(setOf(1L), result?.addedIds)
        assertEquals(listOf(1_000L), pauses)
    }

    @Test
    fun `a changed account stops before writing`() = runTest {
        val client = client()

        val result = add(client, listOf(1L, 2L), isSameAccount = false)

        assertEquals(setOf(1L, 2L), result?.failedIds)
        assertEquals(setOf(301), result?.rejections?.values?.map { it.code }?.toSet())
        verify(client, never()).addSongsToPlaylist(eq(91L), anyList())
    }

    @Test
    fun `a missing liked playlist returns null without writing`() = runTest {
        val client = client()
        `when`(client.getLikedPlaylistId(0L)).thenReturn("""{"code":503}""")

        assertNull(add(client, listOf(1L)))
        verify(client, never()).addSongsToPlaylist(eq(91L), anyList())
    }

    @Test
    fun `songs are submitted through the session that started the sync`() = runTest {
        val client = client()
        val submitted = mutableListOf<Pair<Long, List<Long>>>()

        val result = addNeteaseLikedSongIds(client, listOf(1L, 2L), noPause, isSameAccount = { true }) { playlist, ids ->
            submitted += playlist to ids
            """{"code":200}"""
        }

        assertEquals(setOf(1L, 2L), result?.addedIds)
        assertEquals(listOf(91L to listOf(1L, 2L)), submitted)
        verify(client, never()).addSongsToPlaylist(eq(91L), anyList())
    }

    @Test
    fun `exhausted network retries report why the batch stopped`() = runTest {
        val client = client()
        `when`(client.addSongsToPlaylist(91L, listOf(1L))).thenThrow(IllegalStateException("offline"))

        val result = add(client, listOf(1L), pause = {})

        assertEquals(setOf(1L), result?.failedIds)
        assertEquals(NeteasePlaylistAddOutcome.Transient(-1, "offline"), result?.stoppedBy)
        assertEquals(true, result?.stoppedBy?.isNetworkFailure)
    }

    @Test
    fun `an unreadable like fallback keeps its reason without blocking other songs`() = runTest {
        val client = clientNeedingFallbackFor(1L)
        `when`(client.likeSong(1L)).thenReturn("invalid")

        val result = add(client, listOf(1L, 2L), pause = {})

        val lost = NeteasePlaylistAddOutcome.Transient(-1, null)
        assertEquals(setOf(2L), result?.addedIds)
        assertEquals(mapOf(1L to NeteasePlaylistAddOutcome.Rejected(524, null, lost)), result?.rejections)
        assertEquals(mapOf(1L to lost), result?.interruptions)
        assertNull(result?.stoppedBy)
        verify(client).getLikedPlaylistId(0L)
    }

    @Test
    fun `a like fallback that stays throttled stops the remaining uploads`() = runTest {
        for (code in listOf(405, 429)) {
            val client = clientNeedingFallbackFor(1L)
            `when`(client.likeSong(1L)).thenReturn("""{"code":$code}""")
            val pauses = mutableListOf<Long>()

            val result = add(client, (1L..60L).toList(), pauses::add)

            val throttled = NeteasePlaylistAddOutcome.Transient(code, null)
            assertEquals(emptySet<Long>(), result?.addedIds)
            assertEquals(throttled, result?.stoppedBy)
            assertEquals((1L..60L).associateWith { throttled }, result?.interruptions)
            assertEquals(listOf(1_000L, 2_000L, 4_000L), pauses)
            verify(client, never()).addSongsToPlaylist(91L, listOf(2L))
            verify(client, never()).addSongsToPlaylist(91L, (51L..60L).toList())
        }
    }

    private suspend fun add(
        client: NeteaseClient,
        ids: List<Long>,
        pause: (Long) -> Unit = noPause,
        isSameAccount: Boolean = true
    ) = addNeteaseLikedSongIds(client, ids, pause, { isSameAccount }, client::addSongsToPlaylist)

    private fun clientNeedingFallbackFor(songId: Long): NeteaseClient = client().also { client ->
        `when`(client.addSongsToPlaylist(eq(91L), anyList())).thenAnswer { invocation ->
            if (songId in invocation.getArgument<List<Long>>(1)) """{"code":524}""" else """{"code":200}"""
        }
    }

    private fun client(): NeteaseClient = mock(NeteaseClient::class.java).also { client ->
        `when`(client.hasLogin()).thenReturn(true)
        `when`(client.createSongLiker()).thenReturn { id -> client.likeSong(id) }
        `when`(client.getLikedPlaylistId(0L)).thenReturn("""{"code":200,"playlistId":91}""")
    }
}
