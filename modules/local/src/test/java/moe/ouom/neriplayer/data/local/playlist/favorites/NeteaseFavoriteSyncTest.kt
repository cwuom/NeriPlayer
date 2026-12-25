package moe.ouom.neriplayer.data.local.playlist.favorites

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.settings.playback.FavoriteTarget
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseApiException
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseThrottledException
import moe.ouom.neriplayer.platform.netease.playlist.NeteasePlaylistAddOutcome
import moe.ouom.neriplayer.platform.netease.playlist.NeteasePlaylistBatchAddResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import java.io.IOException

class NeteaseFavoriteSyncTest {
    private val songs = MutableStateFlow(emptyList<LocalPlaylist>())
    private val remote = linkedSetOf<Long>()
    private var shared = emptySet<Long>()
    private val details = mutableMapOf<Long, String>()
    private val addRequests = mutableListOf<List<Long>>()
    private val unlikeRequests = mutableListOf<Long>()
    private var add: (List<Long>) -> NeteasePlaylistBatchAddResult? = { ids ->
        remote += ids
        NeteasePlaylistBatchAddResult(ids.toSet(), emptySet())
    }
    private var unlike: (Long) -> Unit = { remote -= it }
    private var readRemote: () -> Set<Long> = { remote.toSet() }
    private var account = 9L

    /** 不改 remote 就是网易云说接受了、但云端收藏里还读不到 */
    private var like: (Long) -> Unit = { remote += it }

    @Test
    fun `one rejected song no longer fails the whole sync`() = runBlocking {
        setLocal(1L, 2L, 3L)
        rejectSongs(1L)

        val result = sync().refresh(retrySkipped = true)

        assertEquals(NeteaseFavoriteSyncResult.Synced(skipped = 1, reason = "歌曲已下架"), result)
        assertEquals(setOf(2L, 3L), remote)
        assertEquals(setOf(2L, 3L), shared)
        assertEquals(setOf(1L, 2L, 3L), localIds())
    }

    @Test
    fun `automatic refresh does not repeat rejected writes until a manual sync`() = runBlocking {
        setLocal(1L)
        rejectSongs(1L)
        val sync = sync()

        sync.refresh()
        sync.refresh()
        assertEquals(listOf(listOf(1L)), addRequests)

        sync.refresh(retrySkipped = true)
        assertEquals(listOf(listOf(1L), listOf(1L)), addRequests)
    }

    @Test
    fun `a song accepted but missing from the account never removes the local favorite`() = runBlocking {
        setLocal(1L)
        add = { ids -> NeteasePlaylistBatchAddResult(ids.toSet(), emptySet()) }
        val sync = sync()

        assertEquals(NeteaseFavoriteSyncResult.Synced(skipped = 1), sync.refresh())
        assertEquals(emptySet<Long>(), shared)

        sync.refresh()
        assertEquals(setOf(1L), localIds())
    }

    @Test
    fun `rate limited songs stay pending and are sent again by the next refresh`() = runBlocking {
        setLocal(1L, 2L)
        add = { ids ->
            remote += ids.first()
            NeteasePlaylistBatchAddResult(setOf(ids.first()), ids.drop(1).toSet())
        }
        val sync = sync()

        assertEquals(NeteaseFavoriteSyncResult.Synced(pending = 1), sync.refresh())
        assertEquals(NeteaseFavoriteSyncResult.Synced(), sync.refresh())
        assertEquals(listOf(listOf(1L, 2L), listOf(2L)), addRequests)
    }

    @Test
    fun `an expired login while adding fails the sync`() = runBlocking {
        setLocal(1L)
        add = { ids ->
            NeteasePlaylistBatchAddResult(
                emptySet(), ids.toSet(), ids.associateWith { NeteasePlaylistAddOutcome.Rejected(301, null) }
            )
        }

        assertEquals(NeteaseFavoriteSyncResult.Failed, sync().refresh())
        assertEquals(emptySet<Long>(), shared)
    }

    @Test
    fun `a missing liked playlist fails the sync`() = runBlocking {
        setLocal(1L)
        add = { null }

        assertEquals(NeteaseFavoriteSyncResult.Failed, sync().refresh())
    }

    @Test
    fun `favorites deleted from NetEase are skipped while the others are restored locally`() = runBlocking {
        setLocal()
        remote += listOf(5L, 6L)
        details[5L] = """{"id":5,"name":"song-5","ar":[{"name":"artist"}],"dt":1000}"""

        assertEquals(NeteaseFavoriteSyncResult.Synced(skipped = 1), sync().refresh())
        assertEquals(setOf(5L), localIds())
        assertEquals(setOf(5L), shared)
    }

    @Test
    fun `a rejected removal keeps the remaining removals going`() = runBlocking {
        setLocal()
        remote += listOf(7L, 8L)
        shared = setOf(7L, 8L)
        unlike = { id -> if (id == 7L) throw NeteaseApiException(524, "环境异常") else remote -= id }

        assertEquals(NeteaseFavoriteSyncResult.Synced(skipped = 1, reason = "环境异常"), sync().refresh())
        assertEquals(setOf(7L), remote)
        assertEquals(setOf(7L), shared)
    }

    @Test
    fun `a throttled removal stops early and keeps the rest pending`() = runBlocking {
        setLocal()
        remote += listOf(7L, 8L)
        shared = setOf(7L, 8L)
        unlike = { throw NeteaseThrottledException(405, "操作频繁") }

        assertEquals(NeteaseFavoriteSyncResult.Synced(pending = 2), sync().refresh())
        assertEquals(listOf(7L), unlikeRequests)
        assertEquals(setOf(7L, 8L), shared)
    }

    @Test
    fun `network failures and expired logins during removals fail the sync`() = runBlocking {
        for (error in listOf(IOException("offline"), NeteaseApiException(301, null))) {
            setLocal()
            remote += 7L
            shared = setOf(7L)
            unlike = { throw error }

            assertEquals(NeteaseFavoriteSyncResult.Failed, sync().refresh())
            assertEquals(setOf(7L), shared)
        }
    }

    @Test
    fun `busy responses during removals pause instead of skipping songs`() = runBlocking {
        setLocal()
        remote += listOf(7L, 8L)
        shared = setOf(7L, 8L)
        unlike = { throw NeteaseApiException(429, null) }

        assertEquals(NeteaseFavoriteSyncResult.Synced(pending = 2), sync().refresh())
        assertEquals(listOf(7L), unlikeRequests)
    }

    @Test
    fun `losing the network while adding fails the sync but keeps confirmed songs`() = runBlocking {
        setLocal(1L, 2L)
        add = {
            remote += 1L
            NeteasePlaylistBatchAddResult(
                setOf(1L), setOf(2L), stoppedBy = NeteasePlaylistAddOutcome.Transient(-1, "offline")
            )
        }

        assertEquals(NeteaseFavoriteSyncResult.Failed, sync().refresh())
        assertEquals(setOf(1L), shared)
    }

    @Test
    fun `a lost response does not fail the sync when NetEase saved every song`() = runBlocking {
        setLocal(1L)
        add = { ids ->
            remote += ids
            NeteasePlaylistBatchAddResult(
                emptySet(), ids.toSet(), stoppedBy = NeteasePlaylistAddOutcome.Transient(-1, "timeout")
            )
        }

        assertEquals(NeteaseFavoriteSyncResult.Synced(), sync().refresh())
        assertEquals(setOf(1L), shared)
    }

    @Test
    fun `a removal made after an unconfirmed upload still reaches NetEase`() = runBlocking {
        setLocal(1L)
        var reads = 0
        readRemote = { if (++reads == 2) throw IOException("offline") else remote.toSet() }
        val sync = sync()

        assertEquals(NeteaseFavoriteSyncResult.Failed, sync.refresh())
        assertEquals(emptySet<Long>(), shared)
        setLocal()

        assertEquals(NeteaseFavoriteSyncResult.Synced(), sync.refresh())
        assertEquals(emptySet<Long>(), remote)
        assertEquals(emptySet<Long>(), localIds())
    }

    @Test
    fun `an upload that shows up late can still be removed from NetEase`() = runBlocking {
        setLocal(1L)
        var visible = false
        readRemote = { if (visible) remote.toSet() else emptySet() }
        val sync = sync()

        assertEquals(NeteaseFavoriteSyncResult.Synced(skipped = 1), sync.refresh())
        sync.refresh()
        assertEquals(listOf(listOf(1L)), addRequests)
        setLocal()
        // 本地取消后先同步一次，此时云端仍然读不到这首歌
        sync.refresh()
        visible = true

        assertEquals(NeteaseFavoriteSyncResult.Synced(), sync.refresh())
        assertEquals(listOf(1L), unlikeRequests)
        assertEquals(emptySet<Long>(), remote)
        assertEquals(emptySet<Long>(), localIds())
    }

    @Test
    fun `throttling while adding postpones removals instead of sending them`() = runBlocking {
        val throttled = NeteasePlaylistAddOutcome.Transient(405, "操作频繁")
        for (interrupted in listOf(
            NeteasePlaylistBatchAddResult(emptySet(), setOf(1L), stoppedBy = throttled),
            NeteasePlaylistBatchAddResult(
                emptySet(), setOf(1L), mapOf(1L to NeteasePlaylistAddOutcome.Rejected(524, "环境异常", throttled))
            )
        )) {
            setLocal(1L)
            remote += 7L
            shared = setOf(7L)
            addRequests.clear()
            add = { interrupted }
            val sync = sync()

            assertEquals(NeteaseFavoriteSyncResult.Synced(pending = 2), sync.refresh())
            assertEquals(emptyList<Long>(), unlikeRequests)
            assertEquals(setOf(7L), shared)

            sync.refresh()
            assertEquals(listOf(listOf(1L), listOf(1L)), addRequests)
        }
    }

    @Test
    fun `a song whose fallback lost the network fails the sync and is sent again`() = runBlocking {
        setLocal(1L, 2L)
        add = {
            remote += 2L
            val offline = NeteasePlaylistAddOutcome.Transient(-1, "offline")
            NeteasePlaylistBatchAddResult(
                setOf(2L), setOf(1L), mapOf(1L to NeteasePlaylistAddOutcome.Rejected(524, "环境异常", offline))
            )
        }
        val sync = sync()

        assertEquals(NeteaseFavoriteSyncResult.Failed, sync.refresh())
        assertEquals(setOf(2L), shared)

        sync.refresh()
        assertEquals(listOf(listOf(1L, 2L), listOf(1L)), addRequests)
    }

    @Test
    fun `confirming an upload keeps songs imported in the same sync shared`() = runBlocking {
        setLocal(1L)
        remote += 5L
        details[5L] = """{"id":5,"name":"song-5","ar":[{"name":"artist"}],"dt":1000}"""
        add = { ids ->
            remote -= 5L
            remote += ids
            NeteasePlaylistBatchAddResult(ids.toSet(), emptySet())
        }

        assertEquals(NeteaseFavoriteSyncResult.Synced(), sync().refresh())
        assertEquals(setOf(1L, 5L), shared)
    }

    @Test
    fun `an accepted tap is saved on both sides`() = runBlocking {
        setLocal()
        val sync = sync()

        assertEquals(NeteaseFavoriteWriteResult.Saved, sync.setLiked(song(1L), like = true, expectedAccount = null))
        assertEquals(setOf(1L), remote)
        assertEquals(setOf(1L), localIds())
        assertEquals(setOf(1L), shared)

        assertEquals(NeteaseFavoriteWriteResult.Saved, sync.setLiked(song(1L), like = false, expectedAccount = 9L))
        assertEquals(emptySet<Long>(), remote)
        assertEquals(emptySet<Long>(), localIds())
        assertEquals(emptySet<Long>(), shared)
    }

    @Test
    fun `an accepted like is not shared until NetEase shows it`() = runBlocking {
        setLocal()
        like = { }
        add = { ids -> NeteasePlaylistBatchAddResult(ids.toSet(), emptySet()) }
        val sync = sync()

        assertEquals(NeteaseFavoriteWriteResult.Saved, sync.setLiked(song(1L), like = true, expectedAccount = null))
        assertEquals(emptySet<Long>(), shared)
        sync.refresh()
        assertEquals("NetEase still does not show it", setOf(1L), localIds())
        assertEquals("the heart stays lit", setOf(1L), sync.favorites.first()?.ids)

        remote += 1L
        sync.refresh()
        assertEquals(setOf(1L), localIds())
        assertEquals(setOf(1L), shared)
    }

    @Test
    fun `the heart lights up before the accepted like is read back`() = runBlocking {
        setLocal()
        val sync = sync()
        var reads = 0
        var whileReading: Set<Long>? = null
        readRemote = {
            if (++reads == 2) whileReading = runBlocking { sync.favorites.first()?.ids }
            remote.toSet()
        }

        sync.setLiked(song(1L), like = true, expectedAccount = null)

        assertEquals(setOf(1L), whileReading)
    }

    @Test
    fun `tapping a like NetEase does not show yet takes it back`() = runBlocking {
        for (target in listOf(FavoriteTarget.NETEASE, FavoriteTarget.BOTH)) {
            setLocal()
            unlikeRequests.clear()
            like = { }
            add = { ids -> NeteasePlaylistBatchAddResult(ids.toSet(), emptySet()) }
            val sync = sync(target)
            sync.setLiked(song(1L), like = true, expectedAccount = null)
            sync.refresh()
            assertEquals(setOf(1L), sync.favorites.first()?.ids)

            sync.setLiked(song(1L), like = false, expectedAccount = 9L)

            assertEquals(listOf(1L), unlikeRequests)
            assertEquals(emptySet<Long>(), sync.favorites.first()?.ids)
            assertEquals(emptySet<Long>(), localIds())
        }
    }

    @Test
    fun `a like seen once is not kept lit after it was removed elsewhere`() = runBlocking {
        setLocal()
        like = { }
        val sync = sync(FavoriteTarget.NETEASE)
        sync.setLiked(song(1L), like = true, expectedAccount = null)
        remote += 1L
        sync.refresh()
        assertEquals(setOf(1L), sync.favorites.first()?.ids)

        remote -= 1L
        sync.refresh()

        assertEquals(emptySet<Long>(), sync.favorites.first()?.ids)
    }

    @Test
    fun `syncing another account keeps the likes the first one is waiting for`() = runBlocking {
        setLocal()
        like = { }
        val sync = sync()
        sync.setLiked(song(1L), like = true, expectedAccount = null)
        setLocal()
        account = 8L
        sync.refresh()

        account = 9L
        remote += 1L
        sync.refresh()

        assertEquals("taken back on this device meanwhile", listOf(1L), unlikeRequests)
        assertEquals(emptySet<Long>(), localIds())
    }

    @Test
    fun `liking a song again elsewhere after taking it back here brings it back`() = runBlocking {
        setLocal()
        like = { }
        val sync = sync()
        sync.setLiked(song(5L), like = true, expectedAccount = null)
        sync.setLiked(song(5L), like = false, expectedAccount = null)
        unlikeRequests.clear()

        remote += 5L
        details[5L] = """{"id":5,"name":"song-5","ar":[{"name":"artist"}],"dt":1000}"""
        sync.refresh()

        assertEquals(emptyList<Long>(), unlikeRequests)
        assertEquals(setOf(5L), localIds())
    }

    @Test
    fun `an accepted like is shared once NetEase lists it`() = runBlocking {
        setLocal()
        like = { remote += it }

        assertEquals(NeteaseFavoriteWriteResult.Saved, sync().setLiked(song(1L), like = true, expectedAccount = null))

        assertEquals(setOf(1L), localIds())
        assertEquals("removing it on NetEase later removes it here too", setOf(1L), shared)
    }

    @Test
    fun `an accepted like stays saved when it cannot be read back`() = runBlocking {
        setLocal()
        var reads = 0
        readRemote = { if (++reads == 2) error("Could not read NetEase favorites") else remote.toSet() }
        like = { remote += it }
        val sync = sync()

        assertEquals(NeteaseFavoriteWriteResult.Saved, sync.setLiked(song(1L), like = true, expectedAccount = null))
        assertEquals(setOf(1L), localIds())
        assertEquals(emptySet<Long>(), shared)

        sync.refresh()
        assertEquals(setOf(1L), shared)
    }

    @Test
    fun `an account switch while reading an accepted like back is not a success`() = runBlocking {
        for (target in listOf(FavoriteTarget.NETEASE, FavoriteTarget.BOTH)) {
            setLocal()
            account = 9L
            var reads = 0
            readRemote = {
                if (++reads == 2) { account = 8L; error("NetEase account changed") }
                emptySet()
            }
            like = { }

            val result = sync(target).setLiked(song(1L), like = true, expectedAccount = null)

            assertEquals(NeteaseFavoriteWriteResult.Failed(null), result)
            assertEquals(emptySet<Long>(), localIds())
        }
    }

    @Test
    fun `a like that could not be taken back keeps the local favorite`() = runBlocking {
        setLocal()
        like = { }
        unlike = { throw IOException("offline") }
        add = { ids -> NeteasePlaylistBatchAddResult(ids.toSet(), emptySet()) }
        val sync = sync()
        sync.setLiked(song(1L), like = true, expectedAccount = null)

        val result = sync.setLiked(song(1L), like = false, expectedAccount = null)

        assertEquals(NeteaseFavoriteWriteResult.Failed(null), result)
        assertEquals(emptySet<Long>(), shared)
        sync.refresh()
        assertEquals(setOf(1L), localIds())
    }

    @Test
    fun `an account switch during a removal does not lose it`() = runBlocking {
        setLocal()
        like = { }
        val sync = sync()
        sync.setLiked(song(1L), like = true, expectedAccount = null)
        setLocal()
        remote += 1L
        unlike = { account = 8L; error("NetEase account changed") }
        assertEquals(NeteaseFavoriteSyncResult.Failed, sync.refresh())

        account = 9L
        unlike = { remote -= it }
        sync.refresh()

        assertEquals(emptySet<Long>(), remote)
        assertEquals("not imported as a new favorite", emptySet<Long>(), localIds())
    }

    @Test
    fun `a refused tap says why and saves nothing`() = runBlocking {
        val reasons = listOf(
            NeteaseApiException(524, "当前环境异常，已取消喜欢") to "当前环境异常，已取消喜欢",
            NeteaseThrottledException(405, null) to "code 405",
            NeteaseApiException(301, "需要登录") to null,
            IOException("offline") to null
        )
        for ((error, reason) in reasons) {
            setLocal()
            like = { throw error }

            val result = sync().setLiked(song(1L), like = true, expectedAccount = null)

            assertEquals(NeteaseFavoriteWriteResult.Failed(reason), result)
            assertEquals(emptySet<Long>(), localIds())
            assertEquals(emptySet<Long>(), shared)
        }
    }

    @Test
    fun `local only target never contacts NetEase`() = runBlocking {
        setLocal(1L)

        assertEquals(NeteaseFavoriteSyncResult.Synced(), sync(FavoriteTarget.LOCAL).refresh())
        assertTrue(addRequests.isEmpty())
    }

    private fun rejectSongs(vararg rejected: Long) {
        add = { ids ->
            val failed = ids.filter { it in rejected }.toSet()
            val added = ids.toSet() - failed
            remote += added
            NeteasePlaylistBatchAddResult(
                added, failed, failed.associateWith { NeteasePlaylistAddOutcome.Rejected(512, "歌曲已下架") }
            )
        }
    }

    private fun sync(target: FavoriteTarget = FavoriteTarget.BOTH): NeteaseFavoriteSync {
        val client = client()
        val settings = settings(target)
        val repository = repository()
        return NeteaseFavoriteSync(
            settings = settings,
            client = { client },
            addLikedSongs = { _, _, ids ->
                addRequests += ids
                add(ids)
            },
            likeSong = { _, _, id -> like(id) },
            local = { repository }
        )
    }

    // 真实的 openFavoriteSession 每次都返回新对象
    private fun session(owner: Long = account): NeteaseClient.FavoriteSession =
        mock(NeteaseClient.FavoriteSession::class.java) { call ->
            when (call.method.name) {
                "isCurrent" -> owner == account
                "accountId" -> owner
                "likedIds" -> readRemote()
                "setLiked" -> {
                    val id = call.getArgument<Long>(0)
                    unlikeRequests += id
                    unlike(id)
                    null
                }
                else -> error("Unexpected call: ${call.method.name}")
            }
        }

    private fun client(): NeteaseClient =
        mock(NeteaseClient::class.java) { call ->
            when (call.method.name) {
                "openFavoriteSession" -> session()
                "getSongDetailCancellable" ->
                    """{"code":200,"songs":[${call.getArgument<List<Long>>(0).mapNotNull(details::get).joinToString(",")}]}"""
                else -> error("Unexpected call: ${call.method.name}")
            }
        }

    private fun settings(target: FavoriteTarget): SettingsRepository =
        mock(SettingsRepository::class.java) { call ->
            when (call.method.name) {
                "getFavoriteTargetFlow" -> flowOf(target)
                "sharedNeteaseFavoriteIds" -> shared
                "setSharedNeteaseFavoriteIds" -> {
                    shared = call.getArgument(1)
                    Unit
                }
                else -> error("Unexpected call: ${call.method.name}")
            }
        }

    private fun repository(): LocalPlaylistRepository =
        mock(LocalPlaylistRepository::class.java) { call ->
            when (call.method.name) {
                "getPlaylists" -> songs
                "awaitInitialized" -> true
                "addSongsToPlaylist" -> {
                    songs.value = favorites(currentSongs() + call.getArgument<List<SongItem>>(1))
                    Unit
                }
                "addToFavorites" -> {
                    songs.value = favorites(currentSongs() + call.getArgument<SongItem>(0))
                    Unit
                }
                "removeFromFavorites" -> {
                    val removed = call.getArgument<SongItem>(0).id
                    songs.value = favorites(currentSongs().filter { it.id != removed })
                    Unit
                }
                else -> error("Unexpected call: ${call.method.name}")
            }
        }

    private fun setLocal(vararg ids: Long) {
        songs.value = favorites(ids.map(::song))
    }

    private fun currentSongs(): List<SongItem> = songs.value.single().songs

    private fun localIds(): Set<Long> = localNeteaseFavoriteSongs(currentSongs()).keys

    private fun favorites(items: List<SongItem>) = listOf(
        LocalPlaylist(id = FavoritesPlaylist.SYSTEM_ID, name = "我喜欢的音乐", songs = items.toMutableList())
    )

    private fun song(id: Long) = SongItem(
        id = id, name = "song-$id", artist = "artist", album = "album", albumId = 0L,
        durationMs = 1_000L, coverUrl = null, channelId = "netease", audioId = id.toString()
    )
}
