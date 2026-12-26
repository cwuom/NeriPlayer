package moe.ouom.neriplayer.data.playlist.favorite

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.data.local.database.store.FavoritePlaylistRoomStore
import moe.ouom.neriplayer.data.model.playlist.FavoritePlaylist
import moe.ouom.neriplayer.data.sync.store.github.SecureTokenStorage
import moe.ouom.neriplayer.data.sync.store.secure.SyncStorageUnavailableException
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyList
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`

class FavoritePlaylistRepositoryEditingTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val syncStorage: SecureTokenStorage = mock(SecureTokenStorage::class.java)
    private val primary: File
        get() = File(temporaryFolder.root, "favorite_playlists.json")

    @Test
    fun `adding a favorite keeps the saved value when secure sync storage is unavailable`() = runTest {
        val repository = repository(backgroundScope)
        doAnswer { throw SyncStorageUnavailableException() }.`when`(syncStorage).markSyncMutation()

        val failure = runCatching {
            repository.addFavorite(1L, "Saved favorite", null, 3, "netease", songs = emptyList())
        }.exceptionOrNull()

        assertEquals("Saved favorite", repository.getFavorite(1L, "netease")?.name)
        assertEquals("Saved favorite", stored().single().name)
        assertFalse(stored().single().isDeleted)
        assertEquals(stored(), repository.getSyncSnapshots())
        assertNull(failure)
    }

    @Test
    fun `removing a favorite keeps its saved tombstone when secure sync storage is unavailable`() = runTest {
        val repository = repository(backgroundScope, favorite(1L, "Saved favorite", sortOrder = 30L))
        doAnswer { throw SyncStorageUnavailableException() }.`when`(syncStorage).markSyncMutation()

        val failure = runCatching { repository.removeFavorite(1L, "netease") }.exceptionOrNull()

        assertFalse(repository.isFavorite(1L, "netease"))
        assertTrue(stored().single().isDeleted)
        assertEquals(0, stored().single().trackCount)
        assertEquals(stored(), repository.getSyncSnapshots())
        assertNull(failure)
    }

    @Test
    fun `follow import returns the saved batch when secure sync storage is unavailable`() = runTest {
        val repository = repository(backgroundScope)
        doAnswer { throw SyncStorageUnavailableException() }.`when`(syncStorage).markSyncMutation()

        val result = runCatching {
            repository.mergeFollowedArtists(
                FAVORITE_SOURCE_NETEASE_ARTIST,
                listOf(FavoriteArtist(2L, "Saved artist")),
                importStartedAt = 100L
            )
        }

        assertEquals("Saved artist", repository.favorites.value.single().name)
        assertEquals("Saved artist", stored().single().name)
        assertEquals(stored(), repository.getSyncSnapshots())
        assertEquals(1, result.getOrThrow())
    }

    @Test
    fun `unexpected sync metadata failures still propagate after a favorite is saved`() = runTest {
        val repository = repository(backgroundScope)
        val expected = IOException("Unexpected metadata failure")
        doAnswer { throw expected }.`when`(syncStorage).markSyncMutation()

        val failure = runCatching {
            repository.addFavorite(1L, "Saved favorite", null, 3, "netease", songs = emptyList())
        }.exceptionOrNull()

        assertEquals("Saved favorite", stored().single().name)
        assertTrue(failure is IOException)
        assertEquals("Unexpected metadata failure", failure?.message)
    }

    @Test
    fun `removing a favorite stores a tombstone and repeated removals change nothing`() = runTest {
        val gym = favorite(2L, "Gym", sortOrder = 20L)
        val repository = repository(
            backgroundScope,
            favorite(1L, "Road trip", sortOrder = 30L),
            gym,
            favorite(1L, "QQ road trip", sortOrder = 10L, source = "qq")
        )

        repository.removeFavorite(1L, "netease")
        val afterRemoval = primary.readText()
        repository.removeFavorite(1L, "netease")
        repository.removeFavorite(9L, "netease")

        assertFalse(repository.isFavorite(1L, "netease"))
        assertNull(repository.getFavorite(1L, "netease"))
        assertTrue(repository.isFavorite(1L, "qq"))
        assertEquals(gym, repository.getFavorite(2L, "netease"))
        assertEquals(afterRemoval, primary.readText())
        val tombstone = stored().single { it.id == 1L && it.source == "netease" }
        assertEquals(Triple(true, 0, 30L), Triple(tombstone.isDeleted, tombstone.trackCount, tombstone.sortOrder))
        verify(syncStorage, times(1)).markSyncMutation()
    }

    @Test
    fun `only changed hearts are sent and successful subscriptions refresh the library`() = runTest {
        val repository = repository(backgroundScope)
        val session = acceptingSession()
        val sync = NeteasePlaylistFavoriteSync(backgroundScope, repository, flowOf(true)) { session }
        var refreshes = 0
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            sync.subscriptionChanges.collect { refreshes++ }
        }
        val playlist = favorite(42, "Gym", 20)

        repeat(2) {
            assertEquals(NeteasePlaylistFavoriteSync.Result.Saved, sync.setFavorite(playlist, true, false))
        }
        assertTrue(repository.isFavorite(42, "netease"))
        repeat(2) {
            assertEquals(NeteasePlaylistFavoriteSync.Result.Saved, sync.setFavorite(playlist, false, false))
        }
        assertTrue(stored().single().isDeleted)
        verify(session).change(42, true)
        verify(session).change(42, false)
        assertEquals(2, refreshes)
    }

    @Test
    fun `a stalled subscription preserves remote order without delaying local edits`() = runBlocking {
        val scope = CoroutineScope(coroutineContext + Dispatchers.IO)
        val repository = repository(scope)
        val session = acceptingSession()
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        doAnswer {
            started.complete(Unit)
            release.await(15, TimeUnit.SECONDS)
        }.`when`(session).change(42, true)
        val sync = NeteasePlaylistFavoriteSync(scope, repository, flowOf(true)) { session }
        val playlist = favorite(42, "Gym", 20)

        val savedHere = CompletableDeferred<Unit>()
        val add = async { sync.setFavorite(playlist, true, false) { savedHere.complete(Unit) } }
        try {
            withTimeout(5_000) {
                started.await()
                savedHere.await()
            }
            val remove = async { sync.setFavorite(playlist, false, false) }
            withTimeout(5_000) {
                repository.favorites.first { it.none { item -> item.id == 42L } }
                val offline = sync.setFavorite(playlist.copy(id = 43), true, true)
                assertEquals(NeteasePlaylistFavoriteSync.Result.RemoteFailed, offline)
            }
            assertTrue(repository.isFavorite(43, "netease"))
            verify(session, never()).change(42, false)
            release.countDown()
            assertEquals(NeteasePlaylistFavoriteSync.Result.Saved, add.await())
            assertEquals(NeteasePlaylistFavoriteSync.Result.Saved, remove.await())
            verify(session).change(42, false)
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `disabled sync offline edits and other collections stay local`() = runTest {
        val repository = repository(backgroundScope)
        val session = mock(NeteaseClient.FavoriteSession::class.java)
        val enabled = MutableStateFlow(false)
        val sync = NeteasePlaylistFavoriteSync(backgroundScope, repository, enabled) { session }
        val playlist = favorite(42, "Gym", 20)

        assertEquals(NeteasePlaylistFavoriteSync.Result.Saved, sync.setFavorite(playlist, true, false))
        enabled.value = true
        for (item in listOf(playlist.copy(id = -1), playlist.copy(source = "neteaseAlbum"), playlist.copy(source = "qq"))) {
            assertEquals(NeteasePlaylistFavoriteSync.Result.Saved, sync.setFavorite(item, true, false))
        }
        assertEquals(4, repository.favorites.value.size)
        assertEquals(NeteasePlaylistFavoriteSync.Result.RemoteFailed, sync.setFavorite(playlist, false, true))
        assertFalse(repository.isFavorite(42, "netease"))
        verifyNoInteractions(session)
    }

    @Test
    fun `changing the switch while saving never authorizes a delayed write`() = runTest {
        val repository = repository(backgroundScope)
        val session = mock(NeteaseClient.FavoriteSession::class.java)
        val enabled = MutableStateFlow(false)
        val sync = NeteasePlaylistFavoriteSync(backgroundScope, repository, enabled) { session }
        val playlist = favorite(42, "Gym", 20)
        doAnswer {
            enabled.value = !enabled.value
            1L
        }.`when`(syncStorage).markSyncMutation()

        assertEquals(NeteasePlaylistFavoriteSync.Result.Saved, sync.setFavorite(playlist, true, false))
        assertTrue(enabled.value)
        assertEquals(NeteasePlaylistFavoriteSync.Result.Saved, sync.setFavorite(playlist, false, false))
        assertFalse(enabled.value)
        verifyNoInteractions(session)
    }

    @Test
    fun `turning sync off while the token is fetched drops the save and the removal behind it`() = runTest {
        val repository = repository(backgroundScope)
        val session = acceptingSession()
        val enabled = MutableStateFlow(true)
        val sync = NeteasePlaylistFavoriteSync(backgroundScope, repository, enabled) { session }
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            sync.subscriptionChanges.collect { error("Nothing was sent, so nothing may refresh") }
        }
        val playlist = favorite(42, "Gym", 20)
        var sent: Boolean? = null
        doAnswer { invocation ->
            enabled.value = false
            runBlocking { invocation.getArgument<suspend () -> Boolean>(2)() }.also { sent = it }
        }.`when`(session).change(42, true)

        assertEquals(NeteasePlaylistFavoriteSync.Result.Saved, sync.setFavorite(playlist, true, false))
        assertEquals(false, sent)
        assertEquals(NeteasePlaylistFavoriteSync.Result.Saved, sync.setFavorite(playlist, false, false))
        verify(session, never()).change(42, false)

        // 等令牌的时候关掉同步、取消、再打开：取消没有排队，所以这次收藏也不能发
        enabled.value = true
        doAnswer { invocation ->
            runBlocking {
                repository.removeFavoriteWithResult(42, "netease")
                invocation.getArgument<suspend () -> Boolean>(2)()
            }.also { sent = it }
        }.`when`(session).change(42, true)
        sent = null
        assertEquals(NeteasePlaylistFavoriteSync.Result.Saved, sync.setFavorite(playlist, true, false))
        assertEquals(false, sent)
    }

    @Test
    fun `missing or switched accounts and rejected subscriptions keep the local edit`() = runTest {
        val repository = repository(backgroundScope)
        val session = mock(NeteaseClient.FavoriteSession::class.java)
        `when`(session.isCurrent).thenReturn(false, true)
        doAnswer { throw IOException("rejected") }.`when`(session).change(42, true)
        var loggedIn = false
        val sync = NeteasePlaylistFavoriteSync(backgroundScope, repository, flowOf(true)) {
            session.takeIf { loggedIn }
        }
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            sync.subscriptionChanges.collect { error("Failed writes must not refresh the library") }
        }
        val playlist = favorite(42, "Gym", 20)
        val failed = NeteasePlaylistFavoriteSync.Result.RemoteFailed
        assertEquals(failed, sync.setFavorite(playlist, true, false))
        loggedIn = true
        assertEquals(failed, sync.setFavorite(playlist, false, false))
        assertEquals(failed, sync.setFavorite(playlist, true, false))
        assertFalse(stored().single().isDeleted)
        verify(session, never()).change(42, false)
        verify(session).change(42, true)
    }

    @Test
    fun `failed local edits do not reach NetEase`() = runTest {
        primary.writeText("{broken")
        val repository = repository(backgroundScope, loaded = false)
        val session = mock(NeteaseClient.FavoriteSession::class.java)
        val sync = NeteasePlaylistFavoriteSync(backgroundScope, repository, flowOf(true)) { session }
        val playlist = favorite(42, "Gym", 20)

        assertEquals(NeteasePlaylistFavoriteSync.Result.LocalFailed, sync.setFavorite(playlist, true, false))
        assertEquals(NeteasePlaylistFavoriteSync.Result.LocalFailed, sync.setFavorite(playlist, false, false))
        verifyNoInteractions(session)
        assertEquals("{broken", primary.readText())
    }

    @Test
    fun `reordering moves listed favorites first and leaves tombstones alone`() = runTest {
        val removed = favorite(4L, "Removed", sortOrder = 5L).copy(isDeleted = true, trackCount = 0)
        val repository = repository(
            backgroundScope,
            favorite(1L, "Road trip", sortOrder = 30L),
            favorite(2L, "Gym", sortOrder = 20L),
            favorite(3L, "Chill", sortOrder = 10L),
            removed
        )

        repository.reorderFavorites(listOf("netease:3", "netease:1", "netease:3", "netease:9"))

        assertEquals(listOf(3L, 1L, 2L), repository.favorites.value.map(FavoritePlaylist::id))
        assertEquals(
            listOf(3L, 1L, 2L),
            stored().filterNot(FavoritePlaylist::isDeleted).sortedByDescending(FavoritePlaylist::sortOrder).map(FavoritePlaylist::id)
        )
        assertEquals(removed, stored().single(FavoritePlaylist::isDeleted))
    }

    @Test
    fun `reordering changes nothing without visible favorites or before a successful load`() = runTest {
        val empty = repository(backgroundScope)
        empty.reorderFavorites(listOf("netease:1"))
        assertTrue(empty.favorites.value.isEmpty())
        assertFalse(primary.exists())

        primary.writeText("{broken")
        val broken = repository(backgroundScope, loaded = false)
        broken.reorderFavorites(listOf("netease:1"))

        assertEquals("{broken", primary.readText())
        verify(syncStorage, never()).markSyncMutation()
    }

    @Test
    fun `sync replacements are stored without marking a local mutation`() = runTest {
        val repository = repository(backgroundScope, favorite(1L, "Road trip", sortOrder = 30L))

        repository.replaceFavoritesFromSync(
            listOf(favorite(2L, "Gym", sortOrder = 20L), favorite(3L, "Chill", sortOrder = 40L))
        )

        assertEquals(listOf(3L, 2L), repository.favorites.value.map(FavoritePlaylist::id))
        assertEquals(setOf(2L, 3L), stored().map(FavoritePlaylist::id).toSet())
        verify(syncStorage, never()).markSyncMutation()
    }

    @Test
    fun `sync replacements fail while the favorites cannot be loaded`() = runTest {
        primary.writeText("{broken")
        val repository = repository(backgroundScope, loaded = false)

        val failure = runCatching {
            repository.replaceFavoritesFromSync(listOf(favorite(2L, "Gym", sortOrder = 20L)))
        }.exceptionOrNull()

        assertTrue(failure is IOException)
        assertEquals("收藏歌单同步数据未能保存", failure?.message)
        assertEquals("{broken", primary.readText())
    }

    @Test
    fun `loaded favorites without a sort order fall back to added then modified then current time`() = runTest {
        val before = System.currentTimeMillis()
        val repository = repository(
            backgroundScope,
            favorite(1L, "Added", sortOrder = 0L).copy(addedTime = 5L, modifiedAt = 9L),
            favorite(2L, "Modified", sortOrder = -1L).copy(addedTime = 0L, modifiedAt = 7L),
            favorite(3L, "Unknown", sortOrder = 0L).copy(addedTime = 0L, modifiedAt = 0L),
            favorite(4L, "Kept", sortOrder = 30L)
        )

        val sortOrders = repository.favorites.value.associate { it.id to it.sortOrder }

        assertEquals(5L, sortOrders.getValue(1L))
        assertEquals(7L, sortOrders.getValue(2L))
        assertTrue(sortOrders.getValue(3L) >= before)
        assertEquals(30L, sortOrders.getValue(4L))
    }

    // Room never takes over here, so every write goes through the legacy JSON fallback
    private suspend fun repository(
        scope: CoroutineScope,
        vararg seed: FavoritePlaylist,
        loaded: Boolean = true
    ): FavoritePlaylistRepository {
        if (seed.isNotEmpty()) primary.writeText(Gson().toJson(seed.toList()))
        val context = mock(Context::class.java)
        `when`(context.applicationContext).thenReturn(context)
        `when`(context.filesDir).thenReturn(temporaryFolder.root)
        val room = mock(FavoritePlaylistRoomStore::class.java)
        doAnswer { throw IOException("Room unavailable") }.`when`(room).importLegacyAndPromote(anyList(), anyLong())
        doAnswer { invocation -> invocation.getArgument<() -> Boolean>(0)() }
            .`when`(room).commitLegacyFallback(any<() -> Boolean>() ?: { false })
        return FavoritePlaylistRepository(context, room, syncStorage, scope).also { repository ->
            assertEquals(loaded, repository.awaitInitialized())
        }
    }

    private fun stored(): List<FavoritePlaylist> = Gson().fromJson(
        primary.readText(),
        object : TypeToken<List<FavoritePlaylist>>() {}.type
    )

    private fun favorite(id: Long, name: String, sortOrder: Long, source: String = "netease") = FavoritePlaylist(
        id = id,
        name = name,
        coverUrl = null,
        trackCount = 3,
        source = source,
        songs = emptyList(),
        addedTime = 10L,
        sortOrder = sortOrder,
        modifiedAt = 10L
    )

    /** 每次都接受的网易云账号 */
    private suspend fun acceptingSession(): NeteaseClient.FavoriteSession =
        mock(NeteaseClient.FavoriteSession::class.java).also { session ->
            `when`(session.isCurrent).thenReturn(true)
            for (subscribed in listOf(true, false)) doReturn(true).`when`(session).change(42, subscribed)
        }

    /** 打桩和核对时只看改了哪张歌单，不管传进来的“还要不要发”是哪一个 */
    private suspend fun NeteaseClient.FavoriteSession.change(playlistId: Long, subscribed: Boolean) {
        setPlaylistSubscribed(eq(playlistId), eq(subscribed), any() ?: { true })
    }
}
