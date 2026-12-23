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
import moe.ouom.neriplayer.data.testing.InMemorySharedPreferences
import moe.ouom.neriplayer.platform.subsonic.repository.ServerSongStar
import moe.ouom.neriplayer.platform.subsonic.repository.ServerStarResult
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
        // 账号不能改这几首歌的星标
        val forbidden = mutableSetOf<String>()
        // 数据库被清空的服务器、连不上的服务器
        val wiped = mutableSetOf<String>()
        val unreachable = mutableSetOf<String>()
        val asked = mutableListOf<String>()
        val writes = mutableListOf<Pair<Boolean, List<String>>>()
        var reads = 0
        var offline = false
        var beforeWrite: suspend (starred: Boolean) -> Unit = {}
        var beforeRead: suspend () -> Unit = {}
        var beforeAnswer: suspend (songId: String) -> Unit = {}

        override suspend fun starred(profileId: String, reread: Boolean): List<SongItem> {
            if (reread) reads++
            beforeRead()
            if (offline || profileId in unreachable) throw IOException("offline")
            if (profileId in wiped) return emptyList()
            return (stars - unreadable).map { serverSong(profileId, it) }
        }

        override suspend fun setStarred(profileId: String, songIds: Collection<String>, starred: Boolean,
            stillWanted: (List<String>) -> List<String>, accepted: (Set<String>) -> Unit): ServerStarResult {
            for (part in songIds.chunked(50)) {
                val wanted = stillWanted(part)
                if (wanted.isEmpty()) continue
                beforeWrite(starred)
                writes += starred to wanted
                val changed = wanted.toSet() - forbidden - missing
                if (starred) stars += changed else stars -= changed
                if (changed.isNotEmpty()) accepted(changed)
            }
            return ServerStarResult(unknown = songIds.toSet() intersect missing, refused = songIds.toSet() intersect forbidden)
        }

        override suspend fun starOf(profileId: String, songId: String): ServerSongStar {
            asked += songId
            beforeAnswer(songId)
            return if (songId in missing) ServerSongStar.GONE else if (songId in stars) ServerSongStar.STARRED else ServerSongStar.UNSTARRED
        }
    }

    private val server = FakeServer(profileId)
    private val preferences = InMemorySharedPreferences()
    private val records = ServerFavoriteRecords { preferences }

    private fun repository(vararg songIds: String): LocalPlaylistRepository {
        val favorites = LocalPlaylist(
            id = FavoritesPlaylist.SYSTEM_ID, name = "Favorites", modifiedAt = 1_000L,
            songs = (songIds.map { serverSong(profileId, it) } + remoteNeteaseSong(id = 42L)).toMutableList()
        )
        return LocalPlaylistRepository.createForTest(
            context = mockContext(),
            file = File(tempFolder.root, "server_favorites.json"),
            storage = RecordingStorage(primary = Gson().toJson(listOf(favorites))),
            serverFavorites = records
        )
    }

    /** 开关已经打开；再调用一次相当于应用重新启动 */
    private fun sync(repository: LocalPlaylistRepository, on: Flow<Boolean> = enabled): ServerFavoriteSync {
        records.start()
        return ServerFavoriteSync(on, server, records, clock = { now }) { repository }
    }

    private fun known() = records.read(profileId).known
    private fun taps() = records.read(profileId).taps

    private suspend fun LocalPlaylistRepository.like(id: String) = addToFavorites(serverSong(profileId, id))
    private suspend fun LocalPlaylistRepository.unlike(id: String) = removeFromFavorites(serverSong(profileId, id))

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
        records.start()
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
        assertEquals(setOf("both", "server", "phone"), known())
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
        repository.unlike("b")
        repository.like("d")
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
        assertEquals(emptySet<String>(), known())
        assertEquals(ServerFavoriteSync.Status.SYNCED, sync.status.value)
    }

    @Test
    fun `a song the server did not have counts as new once it is there`() = runBlocking {
        server.stars += "kept"
        val repository = repository("kept")
        val sync = sync(repository)
        sync.refresh()

        server.missing += "rebuilt"
        repository.like("rebuilt")
        server.beforeRead = { if (server.writes.isNotEmpty()) throw IOException("connection lost") }
        sync.resume()
        assertEquals(setOf("kept"), known())
        server.missing.clear()
        server.beforeRead = {}
        sync.resume()

        assertEquals(setOf("kept", "rebuilt"), repository.serverFavorites())
        assertEquals(setOf("kept", "rebuilt"), server.stars)
    }

    @Test
    fun `one tap reads the list of the server once`() = runBlocking {
        server.stars += "a"
        val repository = repository("a")
        val sync = sync(repository)
        sync.refresh()
        val before = server.reads

        repository.like("b")
        sync.resume()

        assertEquals(setOf("a", "b"), server.stars)
        assertEquals(before + 1, server.reads)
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

        // 用户在服务器上自己补回了大半，剩下的也不能就此当成被取消
        server.stars += ids.take(9)
        sync(repository).also { it.refresh() }.let { assertEquals(ServerFavoriteSync.Status.HELD, it.status.value) }
        assertEquals(ids.toSet() + "new", repository.serverFavorites())
        server.stars -= ids.toSet()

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
    fun `favorites the user clears lose their stars at once`() = runBlocking {
        val ids = (1..30).map { "song-$it" }
        server.stars += ids + "kept"
        val repository = repository("kept", *ids.toTypedArray())
        val sync = sync(repository)
        sync.refresh()

        repository.removeSongsFromPlaylistByIdentity(FavoritesPlaylist.SYSTEM_ID, ids.map { serverSong(profileId, it) })
        sync.resume()

        assertEquals(setOf("kept"), server.stars)
        assertEquals(setOf("kept"), repository.serverFavorites())
        assertEquals(ServerFavoriteSync.Status.SYNCED, sync.status.value)
    }

    @Test
    fun `favorites that disappear without a tap keep their stars and do not come back`() = runBlocking {
        server.stars += listOf("a", "b", "c")
        val repository = repository("a", "b", "c")
        val sync = sync(repository)
        sync.refresh()

        // 其他设备的删除经云同步合并进来
        val merged = repository.playlists.value.map { list -> list.copy(songs = list.songs.filter { it.name == "a" }.toMutableList()) }
        assertTrue(repository.applySyncedPlaylistsIfUnchanged(merged, expectedMutationVersion = 0L))
        repeat(2) { sync.resume() }

        assertEquals(setOf("a"), repository.serverFavorites())
        assertEquals(setOf("a", "b", "c"), server.stars)
        assertTrue(server.writes.isEmpty() && taps().isEmpty())
    }

    @Test
    fun `a song removed on another device does not return with its file`() = runBlocking {
        server.stars += listOf("a", "b")
        val repository = repository("a", "b")
        val sync = sync(repository)
        sync.refresh()
        val merged = repository.playlists.value.map { list -> list.copy(songs = list.songs.filter { it.name == "a" }.toMutableList()) }
        assertTrue(repository.applySyncedPlaylistsIfUnchanged(merged, expectedMutationVersion = 0L))

        server.unreadable += "b"
        sync.resume()
        server.unreadable.clear()
        sync.resume()
        assertEquals(setOf("a"), repository.serverFavorites())

        // 星标真的取消过一次之后，再加上就是新的收藏
        server.stars -= "b"
        sync.resume()
        server.stars += "b"
        sync.resume()
        assertEquals(setOf("a", "b"), repository.serverFavorites())
        assertTrue(server.writes.isEmpty())
    }

    @Test
    fun `a star given elsewhere while this app writes is picked up next time`() = runBlocking {
        val repository = repository("phone")
        val sync = sync(repository)
        server.beforeWrite = { server.stars += "elsewhere" }
        sync.refresh()
        sync.resume()

        assertEquals(setOf("phone", "elsewhere"), repository.serverFavorites())
        assertEquals(setOf("phone", "elsewhere"), server.stars)
    }

    @Test
    fun `what the server has accepted is not sent again after a later failure`() = runBlocking {
        val ids = (1..130).map { "song-$it" }
        server.stars += ids
        val repository = repository(*ids.toTypedArray())
        val sync = sync(repository)
        sync.refresh()
        repository.removeSongsFromPlaylistByIdentity(FavoritesPlaylist.SYSTEM_ID, ids.map { serverSong(profileId, it) })

        server.beforeWrite = { if (server.writes.isNotEmpty()) throw IOException("connection lost") }
        sync.resume()
        assertEquals(80, taps().size)
        // 在别处重新加上的星标，不能被已经写过的取消再去掉一次
        val again = server.writes.single().second.first()
        server.stars += again
        server.beforeWrite = {}
        sync.resume()

        assertEquals(listOf(50, 50, 30), server.writes.map { it.second.size })
        assertEquals(setOf(again), server.stars)
        assertEquals(setOf(again), repository.serverFavorites())
    }

    @Test
    fun `a favorite fetched before the connection was lost is not taken for a new one`() = runBlocking {
        server.stars += listOf("kept", "old")
        val repository = repository("kept", "old")
        val sync = sync(repository)
        sync.refresh()

        server.stars += "new"
        server.stars -= "old"
        server.beforeAnswer = { throw IOException("connection lost") }
        sync.resume()
        assertEquals(ServerFavoriteSync.Status.FAILED, sync.status.value)
        assertEquals(setOf("kept", "old", "new"), repository.serverFavorites())

        server.stars -= "new"
        server.beforeAnswer = {}
        sync.resume()
        assertEquals(setOf("kept"), repository.serverFavorites())
        assertTrue(server.writes.isEmpty())
    }

    @Test
    fun `a star the server took before a failure is not given again`() = runBlocking {
        server.stars += listOf("kept", "b")
        val repository = repository("kept", "b")
        val sync = sync(repository)
        sync.refresh()

        repository.like("a")
        repository.unlike("b")
        server.beforeWrite = { starred -> if (!starred) throw IOException("connection lost") }
        sync.resume()
        assertEquals(setOf("kept", "a", "b"), server.stars)

        // 别处马上又取消了刚加上的星标
        server.stars -= "a"
        server.beforeWrite = {}
        sync.resume()
        assertEquals(setOf("kept"), repository.serverFavorites())
        assertEquals(setOf("kept"), server.stars)
    }

    @Test
    fun `taps reach a server that cannot be asked about single songs`() = runBlocking {
        server.stars += listOf("kept", "away", "b")
        val repository = repository("kept", "away", "b")
        val sync = sync(repository)
        sync.refresh()

        server.unreadable += "away"
        server.beforeAnswer = { throw IOException("not found") }
        repository.like("a")
        repository.unlike("b")
        sync.resume()

        assertEquals(setOf("kept", "away", "a"), server.stars)
        assertEquals(setOf("kept", "away", "a"), repository.serverFavorites())
        assertEquals(emptyMap<String, Boolean>(), taps())
        assertEquals(ServerFavoriteSync.Status.FAILED, sync.status.value)
    }

    @Test
    fun `a song liked again while many others are sent keeps its star`() = runBlocking {
        val ids = (1..60).map { "song-$it" }
        server.stars += ids + "kept"
        val repository = repository("kept", *ids.toTypedArray())
        val sync = sync(repository)
        sync.refresh()
        repository.removeSongsFromPlaylistByIdentity(FavoritesPlaylist.SYSTEM_ID, ids.map { serverSong(profileId, it) })

        // 第一批还没写完，用户就把第二批里的一首加了回来
        val again = taps().keys.last()
        server.beforeWrite = { if (server.writes.isEmpty()) repository.like(again) }
        repeat(2) { sync.resume() }

        assertEquals(listOf(50, 9), server.writes.map { it.second.size })
        assertEquals(setOf("kept", again), server.stars)
        assertEquals(setOf("kept", again), repository.serverFavorites())
        assertEquals(emptyMap<String, Boolean>(), taps())
    }

    @Test
    fun `a refused star still counts when more songs disappear`() = runBlocking {
        val ids = listOf("a", "b", "c", "d", "e")
        server.stars += ids
        val repository = repository(*ids.toTypedArray())
        val sync = sync(repository)
        sync.refresh()

        server.unreadable += "a"
        server.forbidden += "a"
        repository.unlike("a")
        repository.like("a")
        sync.resume()
        server.stars -= setOf("b", "c")
        sync.resume()

        assertEquals(ServerFavoriteSync.Status.HELD, sync.status.value)
        assertEquals(ids.toSet(), repository.serverFavorites())
    }

    @Test
    fun `the hint about lost stars goes away with its account`() = runBlocking {
        val ids = listOf("a", "b", "c")
        server.stars += ids
        val sync = sync(repository(*ids.toTypedArray()))
        sync.refresh()
        server.stars.clear()
        sync.resume()
        assertEquals(ServerFavoriteSync.Status.HELD, sync.status.value)

        val observing = launch(Dispatchers.Default) { sync.observe() }
        try {
            server.profileIds.value = emptyList()
            withTimeout(10_000L) { sync.status.first { it == ServerFavoriteSync.Status.IDLE } }
        } finally { observing.cancel() }
        assertTrue(server.writes.isEmpty())
    }

    @Test
    fun `the hint goes away even when its server could not be reached before`() = runBlocking {
        val other = "0b0c1f0e-5a51-4a0c-9d55-0d3a1b0f6b11"
        server.stars += listOf("a", "b", "c", "d")
        server.profileIds.value = listOf(profileId, other)
        val sync = sync(repository("a", "b", "c", "d"))
        sync.refresh()
        server.wiped += other
        sync.resume()
        server.unreachable += other
        sync.resume()
        assertEquals(ServerFavoriteSync.Status.HELD, sync.status.value)

        server.profileIds.value = listOf(profileId)
        val observing = launch(Dispatchers.Default) { sync.observe() }
        try {
            withTimeout(10_000L) { sync.status.first { it == ServerFavoriteSync.Status.SYNCED } }
        } finally { observing.cancel() }
        assertTrue(server.writes.isEmpty())
    }

    @Test
    fun `a hold ends as soon as the user has restored the last star`() = runBlocking {
        server.stars += listOf("a", "b", "c", "d")
        val repository = repository("a", "b", "c", "d")
        val sync = sync(repository)
        sync.refresh()
        server.stars -= setOf("a", "b", "c")
        sync.resume()
        server.stars += setOf("a", "b")
        sync.resume()
        assertEquals(ServerFavoriteSync.Status.HELD, sync.status.value)

        repository.unlike("c")
        repository.like("c")
        sync.resume()
        assertEquals(ServerFavoriteSync.Status.SYNCED, sync.status.value)

        // 下一次同步之前又在服务器上取消了另一首
        server.stars -= "a"
        sync.resume()
        assertEquals(setOf("b", "c", "d"), repository.serverFavorites())
    }

    @Test
    fun `a hold stays visible while another song is refused`() = runBlocking {
        server.stars += listOf("a", "b", "c", "d")
        server.forbidden += "locked"
        val repository = repository("a", "b", "c", "d", "locked")
        val sync = sync(repository)
        sync.refresh()
        assertEquals(ServerFavoriteSync.Status.FAILED, sync.status.value)

        server.stars -= setOf("a", "b", "c")
        sync.resume()
        assertEquals(ServerFavoriteSync.Status.HELD, sync.status.value)
        server.offline = true
        sync.resume()
        assertEquals(ServerFavoriteSync.Status.HELD, sync.status.value)
        assertEquals(setOf("a", "b", "c", "d", "locked"), repository.serverFavorites())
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
        repeat(2) { sync.resume() }
        assertEquals(others + "a" + "b", repository.serverFavorites())

        server.unreadable.clear()
        sync.resume()
        server.stars -= "a"
        sync.resume()
        assertEquals(others + "b", repository.serverFavorites())
        assertTrue(server.writes.isEmpty())
    }

    @Test
    fun `a song taken back while its file is away does not return with the file`() = runBlocking {
        server.stars += listOf("a", "b")
        val repository = repository("a", "b")
        val sync = sync(repository)
        sync.refresh()

        server.unreadable += "a"
        sync.resume()
        repository.unlike("a")
        sync.resume()
        server.unreadable.clear()
        sync.resume()

        assertEquals(setOf("b"), repository.serverFavorites())
        assertEquals(setOf("b"), server.stars)
    }

    @Test
    fun `taps made without a connection reach the server after a restart`() = runBlocking {
        server.stars += listOf("a", "b")
        val repository = repository("a", "b")
        sync(repository).refresh()

        server.offline = true
        repository.unlike("a")
        repository.like("c")
        sync(repository).refresh()
        assertEquals(mapOf("a" to false, "c" to true), taps())

        server.offline = false
        sync(repository).refresh()
        assertEquals(setOf("b", "c"), repository.serverFavorites())
        assertEquals(setOf("b", "c"), server.stars)
        assertEquals(emptyMap<String, Boolean>(), taps())
    }

    @Test
    fun `a song the server refuses does not hold up the others`() = runBlocking {
        server.stars += listOf("locked", "b")
        server.forbidden += listOf("locked", "new and locked")
        val repository = repository("locked", "b")
        val sync = sync(repository)
        sync.refresh()

        repository.unlike("locked")
        repository.unlike("b")
        repository.like("new and locked")
        repository.like("c")
        repeat(2) { sync.resume() }

        assertEquals(setOf("new and locked", "c"), repository.serverFavorites())
        assertEquals(setOf("locked", "c"), server.stars)
        assertEquals(mapOf("locked" to false, "new and locked" to true), taps())
        assertEquals(ServerFavoriteSync.Status.FAILED, sync.status.value)

        server.forbidden.clear()
        sync.resume()
        assertEquals(setOf("new and locked", "c"), server.stars)
        assertEquals(emptyMap<String, Boolean>(), taps())
        assertEquals(ServerFavoriteSync.Status.SYNCED, sync.status.value)
    }

    @Test
    fun `a favorite the server refuses to star again is not taken for unstarred`() = runBlocking {
        server.stars += listOf("a", "b")
        val repository = repository("a", "b")
        val sync = sync(repository)
        sync.refresh()

        repository.unlike("a")
        repository.like("a")
        server.stars -= "a"
        server.forbidden += "a"
        repeat(3) { sync.resume() }

        assertEquals(setOf("a", "b"), repository.serverFavorites())
    }

    @Test
    fun `a song liked while the server is asked about it stays`() = runBlocking {
        server.stars += listOf("a", "b")
        val repository = repository("a", "b")
        val sync = sync(repository)
        sync.refresh()

        server.stars -= "a"
        server.beforeAnswer = { repository.unlike("a"); repository.like("a") }
        sync.resume()
        server.beforeAnswer = {}
        sync.resume()

        assertEquals(setOf("a", "b"), repository.serverFavorites())
        assertEquals(setOf("a", "b"), server.stars)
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

        repository.unlike("a")
        server.beforeWrite = { starred -> if (!starred) repository.like("a") }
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

        repository.unlike("a")
        server.beforeWrite = { server.stars -= "a"; throw IOException("no answer") }
        sync.resume()
        assertEquals(ServerFavoriteSync.Status.FAILED, sync.status.value)

        server.beforeWrite = {}
        repository.like("a")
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
        repository.unlike("a")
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

        repository.unlike("a")
        sync.resume()
        server.missing.clear()
        repository.like("a")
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
            repository.like("b")
            withTimeout(10_000L) { while (known() != setOf("a", "b")) delay(10L) }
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
    fun `coming back after a failed sync tries again at once`() = runBlocking {
        val sync = sync(repository("phone"))
        server.offline = true
        sync.refresh()
        assertEquals(ServerFavoriteSync.Status.FAILED, sync.status.value)

        server.offline = false
        sync.refresh()

        assertEquals(setOf("phone"), server.stars)
        assertEquals(ServerFavoriteSync.Status.SYNCED, sync.status.value)
    }

    @Test
    fun `a sync still waiting when the switch went off does nothing`() = runBlocking {
        server.stars += "server"
        val repository = repository("phone")
        val sync = sync(repository)
        records.clear()

        sync.refresh()

        assertEquals(0, server.reads)
        assertEquals(emptySet<String>(), known())
        assertEquals(setOf("phone"), repository.serverFavorites())
    }

    @Test
    fun `switched off means no request and no memory of the last sync`() = runBlocking {
        enabled.value = false
        records.save(profileId, setOf("old"), held = true)
        val sync = sync(repository("phone"))
        sync.refresh()
        assertEquals(0, server.reads)

        val observing = launch(Dispatchers.Default) { sync.observe() }
        try {
            withTimeout(10_000L) { while (preferences.all.isNotEmpty()) delay(10L) }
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
            repository.like("b")
            withTimeout(10_000L) { while (known() != setOf("a", "b")) delay(10L) }
        } finally { observing.cancel() }
        assertEquals(setOf("a", "b"), server.stars)
    }
}

private fun serverSong(profileId: String, id: String): SongItem = ServerSongRef(profileId, id).let { ref ->
    SongItem(id = ref.numericId, name = id, artist = "Artist", album = "Album", albumId = 0L, durationMs = 1_000L,
        coverUrl = null, mediaUri = ref.mediaUri, channelId = ServerSongRef.CHANNEL, audioId = ref.audioId)
}
