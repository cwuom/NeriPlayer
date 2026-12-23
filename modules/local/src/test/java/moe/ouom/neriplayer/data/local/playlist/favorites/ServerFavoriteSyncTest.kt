package moe.ouom.neriplayer.data.local.playlist.favorites

import com.google.gson.Gson
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepositoryTestSupport
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerFavoriteSyncTest : LocalPlaylistRepositoryTestSupport() {
    private val profileId = "9e8a8fc4-1e35-4b5a-884d-8bb2423cc791"
    private val enabled = MutableStateFlow(true)
    private var now = 0L

    private class FakeServer(vararg profiles: String) : ServerFavorites {
        override val profileIds = MutableStateFlow(profiles.toList())
        val stars = linkedSetOf<String>()
        val missing = mutableSetOf<String>()
        // 文件暂时读不到：不出现在列表里，但星标还在
        val unreadable = mutableSetOf<String>()
        val asked = mutableListOf<String>()
        val writes = mutableListOf<Pair<Boolean, List<String>>>()
        var reads = 0
        var offline = false
        var beforeWrite: suspend (starred: Boolean) -> Unit = {}
        var beforeRead: suspend () -> Unit = {}

        override suspend fun starred(profileId: String): List<SongItem> {
            reads++
            beforeRead()
            if (offline) throw IOException("offline")
            return (stars - unreadable).map { serverSong(profileId, it) }
        }

        override suspend fun setStarred(profileId: String, songIds: Collection<String>, starred: Boolean) {
            if (songIds.isEmpty()) return
            beforeWrite(starred)
            writes += starred to songIds.toList()
            if (starred) stars += songIds - missing else stars -= songIds.toSet()
        }

        override suspend fun isUnstarred(profileId: String, songId: String): Boolean {
            asked += songId
            return songId !in stars && songId !in missing
        }
    }

    private class MemoryStore : ServerFavoriteSharedStore {
        val saved = mutableMapOf<String, Set<String>>()
        override fun read(profileId: String) = saved[profileId].orEmpty()
        override fun write(profileId: String, songIds: Set<String>) { saved[profileId] = songIds }
        override fun clear() = saved.clear()
    }

    private val server = FakeServer(profileId)
    private val store = MemoryStore()

    private fun repository(vararg songIds: String): LocalPlaylistRepository {
        val favorites = LocalPlaylist(
            id = FavoritesPlaylist.SYSTEM_ID, name = "Favorites", modifiedAt = 1_000L,
            songs = (songIds.map { serverSong(profileId, it) } + remoteNeteaseSong(id = 42L)).toMutableList()
        )
        return LocalPlaylistRepository.createForTest(
            context = mockContext(),
            file = File(tempFolder.root, "server_favorites.json"),
            storage = RecordingStorage(primary = Gson().toJson(listOf(favorites)))
        )
    }

    private fun sync(repository: LocalPlaylistRepository, on: Flow<Boolean> = enabled) =
        ServerFavoriteSync(on, server, store, clock = { now }) { repository }

    private fun LocalPlaylistRepository.serverFavorites(): Set<String> = serverFavoriteIds(playlists.value)[profileId].orEmpty()

    private fun LocalPlaylistRepository.favorites() = requireNotNull(FavoritesPlaylist.firstOrNull(playlists.value))

    /** 让距上次同步的间隔超过最短时间，再像回到前台那样同步一次 */
    private suspend fun ServerFavoriteSync.resume() {
        now += 60_000L
        refresh()
    }

    /** 像用户那样关掉开关再打开 */
    private suspend fun toggle(sync: ServerFavoriteSync) = coroutineScope {
        val observing = launch(Dispatchers.Default) { sync.observe() }
        enabled.value = false
        withTimeout(10_000L) { sync.status.first { it == ServerFavoriteSync.Status.IDLE } }
        observing.cancelAndJoin()
        enabled.value = true
    }

    @Test
    fun `the first sync joins both lists and leaves other platforms alone`() = runBlocking {
        server.stars += listOf("both", "server")
        val repository = repository("both", "phone")

        val sync = sync(repository)
        sync.refresh()

        assertEquals(setOf("both", "server", "phone"), repository.serverFavorites())
        assertEquals(setOf("both", "server", "phone"), server.stars)
        assertTrue(repository.favorites().songs.any { it.id == 42L })
        assertEquals(setOf("both", "server", "phone"), store.read(profileId))
        assertEquals(ServerFavoriteSync.Status.SYNCED, sync.status.value)
    }

    @Test
    fun `later changes on either side reach the other`() = runBlocking {
        server.stars += listOf("a", "b")
        val repository = repository("a", "b")
        val sync = sync(repository)
        sync.refresh()

        server.stars -= "a"
        server.stars += "c"
        repository.removeFromFavorites(serverSong(profileId, "b"))
        repository.addToFavorites(serverSong(profileId, "d"))
        sync.resume()

        assertEquals(setOf("c", "d"), repository.serverFavorites())
        assertEquals(setOf("c", "d"), server.stars)
    }

    @Test
    fun `a song the server refuses stays a local favorite and is asked for once`() = runBlocking {
        server.missing += "removed from library"
        val repository = repository("removed from library")
        val sync = sync(repository)

        sync.refresh()
        sync.resume()
        sync.resume()

        assertEquals(setOf("removed from library"), repository.serverFavorites())
        assertEquals(1, server.writes.size)
        assertEquals(emptySet<String>(), store.read(profileId))
    }

    @Test
    fun `an unreachable server changes nothing and the next sync finishes the work`() = runBlocking {
        server.stars += "server"
        server.offline = true
        val repository = repository("phone")
        val sync = sync(repository)

        sync.refresh()
        assertEquals(ServerFavoriteSync.Status.FAILED, sync.status.value)
        assertEquals(setOf("phone"), repository.serverFavorites())

        server.offline = false
        sync.resume()
        assertEquals(setOf("phone", "server"), repository.serverFavorites())
        assertEquals(setOf("phone", "server"), server.stars)
    }

    @Test
    fun `a rebuilt server keeps the local favorites and gets them back once the user asks for it`() = runBlocking {
        val ids = (1..12).map { "song-$it" }
        server.stars += ids
        val repository = repository(*ids.toTypedArray())
        val sync = sync(repository)
        sync.refresh()

        server.stars.clear()
        server.stars += "new"
        sync.resume()
        sync.resume()

        assertEquals(ServerFavoriteSync.Status.HELD, sync.status.value)
        assertEquals(ids.toSet() + "new", repository.serverFavorites())
        assertEquals(setOf("new"), server.stars)
        assertTrue(server.writes.isEmpty() && server.asked.isEmpty())

        toggle(sync)
        // 补到一半断网，下一次要接着补，不能把还没补上的当成被取消
        server.beforeWrite = { server.stars += ids.take(8); throw IOException("connection lost") }
        sync.resume()
        server.beforeWrite = {}
        sync.resume()

        assertEquals(ids.toSet() + "new", repository.serverFavorites())
        assertEquals(ids.toSet() + "new", server.stars)
        assertEquals(ServerFavoriteSync.Status.SYNCED, sync.status.value)
    }

    @Test
    fun `clearing the local favorites leaves the server alone until the stars are gone there too`() = runBlocking {
        val ids = (1..5).map { "song-$it" }
        server.stars += ids
        val repository = repository(*ids.toTypedArray())
        val sync = sync(repository)
        sync.refresh()

        ids.forEach { repository.removeFromFavorites(serverSong(profileId, it)) }
        sync.resume()
        assertEquals(ids.toSet(), server.stars)
        assertEquals(emptySet<String>(), repository.serverFavorites())
        assertEquals(ServerFavoriteSync.Status.HELD, sync.status.value)

        server.stars.clear()
        sync.resume()
        assertEquals(ServerFavoriteSync.Status.SYNCED, sync.status.value)
        assertEquals(emptySet<String>(), store.read(profileId))
    }

    @Test
    fun `songs whose files are away for a while stay favorites`() = runBlocking {
        val others = setOf("d", "e", "f", "g")
        server.stars += others + listOf("a", "b", "c")
        val repository = repository("a", "b", "c", *others.toTypedArray())
        val sync = sync(repository)
        sync.refresh()

        server.unreadable += listOf("a", "b")
        server.stars -= "c"
        sync.resume()
        sync.resume()
        assertEquals(others + "a" + "b", repository.serverFavorites())
        assertEquals(listOf("a", "b", "c"), server.asked.sorted())

        server.unreadable.clear()
        sync.resume()
        server.stars -= "a"
        sync.resume()
        assertEquals(others + "b", repository.serverFavorites())
        assertTrue(server.writes.isEmpty())
    }

    @Test
    fun `an imported download still counts as the song of the server`() = runBlocking {
        server.stars += listOf("a", "b")
        val repository = repository("b")
        repository.addToFavorites(serverSong(profileId, "a").let { song ->
            song.copy(mediaUri = "content://media/external/audio/media/7", channelId = "local", audioId = null, sourceStableKey = song.stableKey())
        })
        val sync = sync(repository)
        sync.refresh()
        sync.resume()

        assertEquals(setOf("a", "b"), server.stars)
        assertTrue(server.writes.isEmpty())
        assertEquals(1, repository.favorites().songs.count { it.name == "a" })
    }

    @Test
    fun `a song favorited again while its removal is being sent stays a favorite`() = runBlocking {
        server.stars += listOf("a", "b")
        val repository = repository("a", "b")
        val sync = sync(repository)
        sync.refresh()

        repository.removeFromFavorites(serverSong(profileId, "a"))
        server.beforeWrite = { starred -> if (!starred) repository.addToFavorites(serverSong(profileId, "a")) }
        sync.resume()
        server.beforeWrite = {}
        sync.resume()

        assertEquals(setOf("a", "b"), repository.serverFavorites())
        assertEquals(setOf("a", "b"), server.stars)
    }

    @Test
    fun `a song favorited again after an unanswered removal stays a favorite`() = runBlocking {
        server.stars += listOf("a", "b")
        val repository = repository("a", "b")
        val sync = sync(repository)
        sync.refresh()

        repository.removeFromFavorites(serverSong(profileId, "a"))
        server.beforeWrite = { server.stars -= "a"; throw IOException("no answer") }
        sync.resume()
        assertEquals(ServerFavoriteSync.Status.FAILED, sync.status.value)

        server.beforeWrite = {}
        repository.addToFavorites(serverSong(profileId, "a"))
        sync.resume()

        assertEquals(setOf("a", "b"), repository.serverFavorites())
        assertEquals(setOf("a", "b"), server.stars)
    }

    @Test
    fun `a song taken back after an unanswered star is not added again`() = runBlocking {
        val repository = repository("a")
        val sync = sync(repository)
        server.beforeWrite = { server.stars += "a"; throw IOException("no answer") }
        sync.refresh()
        assertEquals(ServerFavoriteSync.Status.FAILED, sync.status.value)

        server.beforeWrite = {}
        repository.removeFromFavorites(serverSong(profileId, "a"))
        sync.resume()

        assertEquals(emptySet<String>(), repository.serverFavorites())
        assertEquals(emptySet<String>(), server.stars)
    }

    @Test
    fun `a refused song is sent again after it was favorited again`() = runBlocking {
        server.missing += "a"
        val repository = repository("a")
        val sync = sync(repository)
        sync.refresh()

        repository.removeFromFavorites(serverSong(profileId, "a"))
        sync.resume()
        server.missing.clear()
        repository.addToFavorites(serverSong(profileId, "a"))
        sync.resume()

        assertEquals(setOf("a"), server.stars)
    }

    @Test
    fun `switching off stops a sync before it writes anything`() = runBlocking {
        val repository = repository("phone")
        val sync = sync(repository)
        val reading = CompletableDeferred<Unit>()
        server.beforeRead = { reading.complete(Unit); awaitCancellation() }
        val refreshing = launch(Dispatchers.Default) { sync.refresh() }
        withTimeout(10_000L) { reading.await() }

        enabled.value = false
        withTimeout(10_000L) { refreshing.join() }

        assertTrue(server.writes.isEmpty())
        assertEquals(ServerFavoriteSync.Status.IDLE, sync.status.value)
    }

    @Test
    fun `an account changed during a sync does not end the watching`() = runBlocking {
        val repository = repository("a")
        val sync = sync(repository)
        server.beforeRead = { throw CancellationException("account changed") }
        val observing = launch(Dispatchers.Default) { sync.observe() }
        try {
            withTimeout(10_000L) { sync.status.first { it == ServerFavoriteSync.Status.FAILED } }
            server.beforeRead = {}
            repository.addToFavorites(serverSong(profileId, "b"))
            withTimeout(10_000L) { while (store.read(profileId) != setOf("a", "b")) delay(10L) }
        } finally { observing.cancel() }
        assertEquals(setOf("a", "b"), server.stars)
    }

    @Test
    fun `coming back quickly does not ask the server again`() = runBlocking {
        val sync = sync(repository())
        sync.refresh()
        now += 59_999L
        sync.refresh()
        assertEquals(1, server.reads)
        now += 1L
        sync.refresh()
        assertEquals(2, server.reads)
    }

    @Test
    fun `switched off means no request and no memory of the last sync`() = runBlocking {
        enabled.value = false
        store.write(profileId, setOf("old"))
        val sync = sync(repository("phone"))
        sync.refresh()
        assertEquals(0, server.reads)

        val observing = launch(Dispatchers.Default) { sync.observe() }
        try {
            withTimeout(10_000L) { while (store.saved.isNotEmpty()) delay(10L) }
        } finally { observing.cancel() }
        assertEquals(ServerFavoriteSync.Status.IDLE, sync.status.value)
        assertTrue(server.stars.isEmpty())
    }

    @Test
    fun `a new favorite is sent while the app is running`() = runBlocking {
        val repository = repository("a")
        val sync = sync(repository)
        val observing = launch(Dispatchers.Default) { sync.observe() }
        try {
            withTimeout(10_000L) { sync.status.first { it == ServerFavoriteSync.Status.SYNCED } }
            repository.addToFavorites(serverSong(profileId, "b"))
            withTimeout(10_000L) { while (store.read(profileId) != setOf("a", "b")) delay(10L) }
        } finally { observing.cancel() }
        assertEquals(setOf("a", "b"), server.stars)
    }
}

private fun serverSong(profileId: String, id: String): SongItem = ServerSongRef(profileId, id).let { ref ->
    SongItem(id = ref.numericId, name = id, artist = "Artist", album = "Album", albumId = 0L, durationMs = 1_000L,
        coverUrl = null, mediaUri = ref.mediaUri, channelId = ServerSongRef.CHANNEL, audioId = ref.audioId)
}
