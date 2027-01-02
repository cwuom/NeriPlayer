package moe.ouom.neriplayer.data.local.playlist.favorites

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongIdentity
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.settings.appearance.FavoriteHeartSource
import moe.ouom.neriplayer.data.model.settings.playback.FavoriteTarget
import moe.ouom.neriplayer.data.model.stableKey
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
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class NeteaseFavoriteSyncTest {
    private val songs = MutableStateFlow(emptyList<LocalPlaylist>())
    private val localChanges = MutableStateFlow(0)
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
    private var onDetails: () -> Unit = {}
    private var saveHere: () -> Unit = {}
    private var account = 9L
    private var signedIn = true
    private var readAccount: (Long) -> Long = { it }
    private val heartSource = MutableStateFlow(FavoriteHeartSource.BOTH)
    private val heartsOn = MutableStateFlow(true)
    private var likesRead = 0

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
            assertEquals(if (target == FavoriteTarget.BOTH) setOf(1L) else emptySet(), localIds())
            assertEquals("the new account never had it", emptySet<Long>(), shared)
        }
    }

    @Test
    fun `a like that could not be taken back is removed from NetEase once it shows up`() = runBlocking {
        setLocal()
        like = { }
        unlike = { throw IOException("offline") }
        val sync = sync()
        sync.setLiked(song(1L), like = true, expectedAccount = null)

        val result = sync.setLiked(song(1L), like = false, expectedAccount = null)

        assertEquals(NeteaseFavoriteWriteResult.Failed(null), result)
        assertEquals(emptySet<Long>(), localIds())
        unlike = { remote -= it }
        remote += 1L
        sync.refresh()
        assertEquals(emptySet<Long>(), remote)
        assertEquals(emptySet<Long>(), localIds())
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
    fun `a refused tap says why and keeps what this device saved`() = runBlocking {
        val reasons = listOf(
            NeteaseApiException(524, "当前环境异常，已取消喜欢") to "当前环境异常，已取消喜欢",
            NeteaseThrottledException(405, null) to "code 405",
            NeteaseApiException(301, "需要登录") to null,
            IOException("offline") to null
        )
        for (target in listOf(FavoriteTarget.NETEASE, FavoriteTarget.BOTH)) for ((error, reason) in reasons) {
            setLocal()
            // 上次取消到一半时留下的记号
            shared = setOf(1L)
            remote.clear()
            like = { throw error }
            val sync = sync(target)

            val result = sync.setLiked(song(1L), like = true, expectedAccount = null)

            assertEquals(NeteaseFavoriteWriteResult.Failed(reason), result)
            if (target == FavoriteTarget.NETEASE) {
                assertEquals(emptySet<Long>(), localIds())
                assertEquals(emptySet<Long>(), sync.favorites.first()?.ids)
            } else {
                assertEquals(setOf(1L), localIds())
                sync.refresh()
                assertEquals("the next sync sends it instead of removing it here", setOf(1L), remote)
                assertEquals(setOf(1L), localIds())
            }
        }
    }

    @Test
    fun `this device is updated before NetEase is asked`() = runBlocking {
        setLocal()
        val here = mutableListOf<Set<Long>>()
        like = { here += localIds(); remote += it }
        unlike = { here += localIds(); remote -= it }
        val sync = sync()

        sync.setLiked(song(1L), like = true, expectedAccount = null)
        sync.setLiked(song(1L), like = false, expectedAccount = null)

        assertEquals(listOf(setOf(1L), emptySet()), here)
    }

    @Test
    fun `a tap does not wait for a running sync and is not undone by it`() = runBlocking {
        // 两边都有、但还没同步过，云端多出来的歌会被当成要加到本机
        setLocal(1L)
        remote += 1L
        details[1L] = """{"id":1,"name":"song-1","ar":[{"name":"artist"}],"dt":1000}"""
        val sync = sync()
        val reading = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<Unit>()
        readRemote = {
            reading.complete(Unit)
            runBlocking { answer.await() }
            remote.toSet()
        }
        val refresh = async(Dispatchers.Default) { sync.refresh() }
        reading.await()

        val tap = async { sync.setLiked(song(1L), like = false, expectedAccount = null) }
        withTimeout(5_000) { songs.first { 1L !in localIds() } }
        assertTrue(refresh.isActive)
        answer.complete(Unit)

        refresh.await()
        assertEquals(NeteaseFavoriteWriteResult.Saved, tap.await())
        assertEquals(emptySet<Long>(), localIds())
        assertEquals(emptySet<Long>(), remote)
    }

    @Test
    fun `quick taps end where the last one left the heart`() = runBlocking {
        for (taps in listOf(listOf(true, false, true), listOf(true, false))) {
            setLocal()
            remote.clear()
            unlikeRequests.clear()
            shared = emptySet()
            localChanges.value = 0
            var likes = 0
            like = { likes++; remote += it }
            val sync = sync()
            val reading = CompletableDeferred<Unit>()
            val answer = CompletableDeferred<Unit>()
            readRemote = {
                reading.complete(Unit)
                runBlocking { answer.await() }
                remote.toSet()
            }
            val sent = taps.map { wanted ->
                async(start = CoroutineStart.UNDISPATCHED) { sync.setLiked(song(1L), wanted, expectedAccount = null) }
            }
            reading.await()
            val wanted = if (taps.last()) setOf(1L) else emptySet()
            withTimeout(5_000) { localChanges.first { it == taps.size } }
            answer.complete(Unit)

            assertEquals(taps.map { NeteaseFavoriteWriteResult.Saved }, sent.awaitAll())
            assertEquals(wanted, localIds())
            assertEquals(wanted, remote)
            assertEquals("only the last state is sent", wanted.size, likes)
            assertTrue(unlikeRequests.isEmpty())
            assertEquals("a removal that needed no request leaves no mark", wanted, shared)
        }
    }

    @Test
    fun `quick taps on a refused song ask NetEase once`() = runBlocking {
        for (target in listOf(FavoriteTarget.NETEASE, FavoriteTarget.BOTH)) {
            setLocal()
            var likes = 0
            like = { likes++; throw NeteaseThrottledException(405, "操作过于频繁") }
            val reading = CompletableDeferred<Unit>()
            val answer = CompletableDeferred<Unit>()
            readRemote = { reading.complete(Unit); runBlocking { answer.await() }; emptySet() }
            val sync = sync(target)
            val refresh = async(Dispatchers.Default) { sync.refresh() }
            reading.await()
            val saved = AtomicInteger()
            val sent = listOf(true, false, true).map { wanted ->
                async(start = CoroutineStart.UNDISPATCHED) {
                    sync.setLiked(song(1L), wanted, expectedAccount = null) { saved.incrementAndGet() }
                }
            }
            if (target == FavoriteTarget.BOTH) withTimeout(5_000) { while (saved.get() < 3) delay(1) } else delay(200)
            answer.complete(Unit)
            refresh.await()

            assertEquals(1, sent.awaitAll().count { it == NeteaseFavoriteWriteResult.Failed("操作过于频繁") })
            assertEquals(1, likes)
        }
    }

    @Test
    fun `taps made before NetEase could be read keep their direction`() = runBlocking {
        details[1L] = """{"id":1,"name":"song-1","ar":[{"name":"artist"}],"dt":1000}"""
        // 两边都有、还没记为共有的取消，和留着旧记号的收藏，都不能被下次同步改回去
        for ((wanted, mark) in listOf(false to emptySet(), true to setOf(1L))) {
            if (wanted) setLocal() else setLocal(1L)
            remote.clear()
            if (!wanted) remote += 1L
            shared = mark
            val sync = sync()
            readRemote = { throw IOException("offline") }

            assertEquals(
                NeteaseFavoriteWriteResult.Failed(null), sync.setLiked(song(1L), wanted, expectedAccount = null)
            )
            readRemote = { remote.toSet() }
            sync.refresh()

            assertEquals(if (wanted) setOf(1L) else emptySet(), localIds())
            assertEquals(if (wanted) setOf(1L) else emptySet(), remote)
        }
    }

    @Test
    fun `liking a song again after a sync lost the answer to its removal sends it again`() = runBlocking {
        setLocal()
        remote += 1L
        shared = setOf(1L)
        unlike = { remote -= it; throw IOException("no answer") }
        val sync = sync()
        assertEquals(NeteaseFavoriteSyncResult.Failed, sync.refresh())

        assertEquals(NeteaseFavoriteWriteResult.Saved, sync.setLiked(song(1L), like = true, expectedAccount = 9L))
        sync.refresh()

        assertEquals(setOf(1L), localIds())
        assertEquals(setOf(1L), remote)
    }

    @Test
    fun `a like NetEase shows late is still taken back`() = runBlocking {
        setLocal()
        details[1L] = """{"id":1,"name":"song-1","ar":[{"name":"artist"}],"dt":1000}"""
        like = { throw IOException("no answer") }
        val sync = sync()
        sync.setLiked(song(1L), like = true, expectedAccount = null)
        sync.setLiked(song(1L), like = false, expectedAccount = null)

        remote += 1L
        sync.refresh()

        assertEquals(emptySet<Long>(), localIds())
        assertEquals(emptySet<Long>(), remote)
    }

    @Test
    fun `saving only on NetEase takes back a like whose answer was lost`() = runBlocking {
        like = { remote += it; throw IOException("no answer") }
        val sync = sync(FavoriteTarget.NETEASE)
        sync.setLiked(song(1L), like = true, expectedAccount = null)

        assertEquals(NeteaseFavoriteWriteResult.Saved, sync.setLiked(song(1L), like = false, expectedAccount = null))

        assertEquals(emptySet<Long>(), remote)
    }

    @Test
    fun `a heart shown for one account is not changed in another`() = runBlocking {
        for (target in listOf(FavoriteTarget.NETEASE, FavoriteTarget.BOTH)) {
            setLocal()
            account = 8L

            assertEquals(
                NeteaseFavoriteWriteResult.Failed(null),
                sync(target).setLiked(song(1L), like = true, expectedAccount = 9L)
            )
            assertEquals(emptySet<Long>(), remote)
        }
    }

    @Test
    fun `a removal NetEase did not get is not sent to another account`() = runBlocking {
        setLocal(1L)
        details[1L] = """{"id":1,"name":"song-1","ar":[{"name":"artist"}],"dt":1000}"""
        val sync = sync()
        readRemote = { throw IOException("offline") }
        sync.setLiked(song(1L), like = false, expectedAccount = null)

        account = 8L
        remote += 1L
        readRemote = { remote.toSet() }
        sync.refresh()

        assertTrue(unlikeRequests.isEmpty())
        assertEquals(setOf(1L), remote)
    }

    @Test
    fun `a like this device could not save does not remove it from NetEase`() = runBlocking {
        setLocal()
        details[1L] = """{"id":1,"name":"song-1","ar":[{"name":"artist"}],"dt":1000}"""
        remote += 1L
        saveHere = { throw IOException("disk full") }
        val sync = sync()

        assertEquals(
            NeteaseFavoriteWriteResult.Failed(null), sync.setLiked(song(1L), like = true, expectedAccount = null)
        )
        sync.refresh()

        assertTrue(unlikeRequests.isEmpty())
        assertEquals(setOf(1L), remote)
    }

    @Test
    fun `liking a song again after its removal got no answer sends it again`() = runBlocking {
        setLocal(1L)
        remote += 1L
        shared = setOf(1L)
        unlike = { remote -= it; throw IOException("no answer") }
        val sync = sync()
        sync.refresh()
        assertEquals(
            NeteaseFavoriteWriteResult.Failed(null), sync.setLiked(song(1L), like = false, expectedAccount = null)
        )

        assertEquals(
            NeteaseFavoriteWriteResult.Saved, sync.setLiked(song(1L), like = true, expectedAccount = null)
        )
        sync.refresh()

        assertEquals(setOf(1L), localIds())
        assertEquals(setOf(1L), remote)
    }

    @Test
    fun `taps made after a sync has made its plan win over the plan`() = runBlocking {
        // 1 在别处取消了，2 在别处收藏了，按计划本机要删掉 1、加上 2
        setLocal(1L)
        remote += 2L
        shared = setOf(1L)
        for (id in 1L..2L) details[id] = """{"id":$id,"name":"song-$id","ar":[{"name":"artist"}],"dt":1000}"""
        val sync = sync()
        val planned = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<Unit>()
        onDetails = { planned.complete(Unit); runBlocking { answer.await() } }
        val refresh = async(Dispatchers.Default) { sync.refresh() }
        planned.await()
        val taps = listOf(1L to false, 1L to true, 2L to true, 2L to false).map { (id, wanted) ->
            async(start = CoroutineStart.UNDISPATCHED) { sync.setLiked(song(id), wanted, expectedAccount = null) }
        }
        withTimeout(5_000) { localChanges.first { it == taps.size } }
        answer.complete(Unit)
        refresh.await()
        taps.awaitAll()

        assertEquals(setOf(1L), localIds())
        assertEquals(setOf(1L), remote)
    }

    @Test
    fun `a refused removal stays removed here and is sent again by the next sync`() = runBlocking {
        setLocal(1L)
        remote += 1L
        details[1L] = """{"id":1,"name":"song-1","ar":[{"name":"artist"}],"dt":1000}"""
        unlike = { throw NeteaseThrottledException(405, "操作过于频繁") }
        val sync = sync()

        val result = sync.setLiked(song(1L), like = false, expectedAccount = null)

        assertEquals(NeteaseFavoriteWriteResult.Failed("操作过于频繁"), result)
        assertEquals(emptySet<Long>(), localIds())
        unlike = { remote -= it }
        sync.refresh()
        assertEquals(emptySet<Long>(), remote)
        assertEquals(emptySet<Long>(), localIds())
    }

    @Test
    fun `a like whose answer was lost can still be taken back`() = runBlocking {
        setLocal()
        details[1L] = """{"id":1,"name":"song-1","ar":[{"name":"artist"}],"dt":1000}"""
        like = { remote += it; throw IOException("no answer") }
        val sync = sync()
        assertEquals(
            NeteaseFavoriteWriteResult.Failed(null), sync.setLiked(song(1L), like = true, expectedAccount = null)
        )

        assertEquals(
            NeteaseFavoriteWriteResult.Saved, sync.setLiked(song(1L), like = false, expectedAccount = null)
        )
        sync.refresh()

        assertEquals("not brought back as a new favorite", emptySet<Long>(), localIds())
        assertEquals(emptySet<Long>(), remote)
    }

    @Test
    fun `leaving the player does not stop the tap halfway`() = runBlocking {
        setLocal()
        val asked = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<Unit>()
        like = { asked.complete(Unit); runBlocking { answer.await() }; remote += it }
        val sync = sync()
        val page = launch { sync.setLiked(song(1L), like = true, expectedAccount = null) }
        asked.await()
        page.cancel()
        answer.complete(Unit)
        page.join()

        assertEquals(setOf(1L), remote)
        assertEquals(setOf(1L), shared)
    }

    @Test
    fun `local only target never changes either side`() = runBlocking {
        setLocal(1L)
        remote += 5L

        assertEquals(NeteaseFavoriteSyncResult.Synced(), sync(FavoriteTarget.LOCAL).refresh())

        assertTrue(addRequests.isEmpty())
        assertTrue(unlikeRequests.isEmpty())
        assertEquals(setOf(1L), localIds())
        assertEquals(emptySet<Long>(), shared)
    }

    @Test
    fun `hearts follow likes changed elsewhere on every refresh with a local only target`() = runBlocking {
        remote += 5L
        val sync = sync(FavoriteTarget.LOCAL)

        sync.refresh()
        assertEquals(setOf(5L), sync.favorites.first()?.ids)

        remote -= 5L
        remote += 6L
        sync.refresh()
        assertEquals(setOf(6L), sync.favorites.first()?.ids)
    }

    @Test
    fun `local only hearts never contact NetEase`() = runBlocking {
        heartSource.value = FavoriteHeartSource.LOCAL
        readRemote = { error("Not needed") }
        val sync = sync(FavoriteTarget.LOCAL)

        assertEquals(NeteaseFavoriteSyncResult.Synced(), sync.refresh())
        assertEquals(null, sync.favorites.first())
    }

    @Test
    fun `hearts that are off contact NetEase only after they are turned on`() = runTest {
        heartsOn.value = false
        remote += 5L
        val sync = following(FavoriteTarget.LOCAL)

        sync.refresh()
        assertEquals(0, likesRead)
        assertEquals(null, sync.favorites.first())

        heartsOn.value = true
        assertEquals(setOf(5L), sync.favorites.filterNotNull().first().ids)
        assertEquals(1, likesRead)
    }

    @Test
    fun `likes that changed while the hearts were off are read when they are turned on again`() = runTest {
        remote += 5L
        val sync = following(FavoriteTarget.LOCAL)
        sync.refresh()

        heartsOn.value = false
        runCurrent()
        remote -= 5L
        remote += 6L
        // 回到前台时红心关着，这次读取被跳过
        sync.refresh()
        assertEquals(setOf(5L), sync.favorites.first()?.ids)

        heartsOn.value = true
        assertEquals(setOf(6L), sync.favorites.filterNotNull().first { it.ids != setOf(5L) }.ids)
        assertEquals(2, likesRead)
    }

    @Test
    fun `the signed in account is known without reading the likes`() = runBlocking {
        readRemote = { error("Not needed") }
        val sync = sync(FavoriteTarget.LOCAL)
        assertEquals(9L, sync.signedInAccount())

        readAccount = { error("No network") }
        assertEquals(null, sync.signedInAccount())

        signedIn = false
        assertEquals(0L, sync.signedInAccount())
    }

    @Test
    fun `a signed out account is not a failed refresh`() = runBlocking {
        signedIn = false
        val sync = sync(FavoriteTarget.LOCAL)

        assertEquals(NeteaseFavoriteSyncResult.Synced(), sync.refresh())
        assertEquals(null, sync.favorites.first())
    }

    @Test
    fun `switching the hearts to NetEase reads the likes once`() = runTest {
        heartSource.value = FavoriteHeartSource.LOCAL
        remote += 5L
        val sync = following(FavoriteTarget.LOCAL)
        assertEquals(0, likesRead)

        heartSource.value = FavoriteHeartSource.NETEASE
        assertEquals(setOf(5L), sync.favorites.filterNotNull().first().ids)

        // 已经读过，中间也没有跳过同步，来回切换不用再读
        for (source in listOf(FavoriteHeartSource.BOTH, FavoriteHeartSource.LOCAL, FavoriteHeartSource.NETEASE)) {
            heartSource.value = source
            runCurrent()
        }
        // 多读的那次会排在这次前面
        sync.refresh()
        assertEquals(2, likesRead)
    }

    @Test
    fun `hearts stay when favorites go back to this device only`() = runBlocking {
        remote += 5L
        val sync = sync(FavoriteTarget.NETEASE)
        sync.refresh()

        sync.setTarget(FavoriteTarget.LOCAL)
        assertEquals(setOf(5L), sync.favorites.first()?.ids)

        sync.setTarget(FavoriteTarget.BOTH)
        assertEquals(null, sync.favorites.first())
    }

    @Test
    fun `podcast episodes stay on this device`() = runBlocking {
        songs.value = favorites(listOf(song(1L), episode(2L), downloadedEpisode(3L)))
        val sync = sync()

        assertEquals(NeteaseFavoriteSyncResult.Synced(), sync.refresh())

        assertEquals(listOf(listOf(1L)), addRequests)
        assertEquals(setOf(1L), remote)
        assertEquals(setOf(1L), shared)
        assertEquals(setOf(1L, 2L, 3L), localIds())
    }

    @Test
    fun `an episode sent by an older version is only removed from NetEase together with its heart here`() = runBlocking {
        songs.value = favorites(listOf(episode(2L), episode(3L)))
        remote += 2L
        // 3 以前也发过，后来在网易云取消了
        shared = setOf(2L, 3L)
        val sync = sync()

        sync.refresh()
        assertEquals(setOf(2L, 3L), localIds())
        assertEquals(setOf(2L), remote)
        assertEquals(emptyList<List<Long>>(), addRequests)
        assertEquals(emptyList<Long>(), unlikeRequests)

        songs.value = favorites(emptyList())
        sync.refresh()
        assertEquals(listOf(2L), unlikeRequests)
        assertEquals(emptySet<Long>(), remote)
        assertEquals(emptySet<Long>(), localIds())
    }

    @Test
    fun `an episode is never sent as a tapped song`() = runBlocking {
        songs.value = favorites(emptyList())

        assertTrue(sync(FavoriteTarget.NETEASE).setLiked(episode(2L), like = true, expectedAccount = account) is NeteaseFavoriteWriteResult.Failed)

        assertEquals(emptySet<Long>(), remote)
        assertEquals(null, FavoritesPlaylist.originalNeteaseSongId(downloadedEpisode(3L)))
        assertEquals(1L, FavoritesPlaylist.originalNeteaseSongId(song(1L)))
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

    @Test
    fun `refreshing all accounts releases clients after successful and empty sessions`() = runBlocking {
        setLocal(1L)
        val released = mutableListOf<String>()
        fun tempClient(id: String, open: NeteaseClient.FavoriteSession?) =
            mock(NeteaseClient::class.java) { call ->
                when (call.method.name) {
                    "openFavoriteSession" -> open
                    "evictConnections" -> {
                        released += id
                        null
                    }
                    else -> error("Unexpected call: ${call.method.name}")
                }
            }
        val first = tempClient("one", session(owner = 1L))
        val second = tempClient("two", null)
        val sync = NeteaseFavoriteSync(
            settings = settings(FavoriteTarget.BOTH),
            client = { client() },
            addLikedSongs = { _, _, ids ->
                addRequests += ids
                add(ids)
            },
            likeSong = { _, _, id -> like(id) },
            accountCookies = {
                listOf(
                    "one" to mapOf("MUSIC_U" to "one"),
                    "two" to mapOf("MUSIC_U" to "two")
                )
            },
            newClient = { cookies -> if (cookies["MUSIC_U"] == "one") first else second },
            local = { repository() }
        )

        val result = sync.refreshAll()

        assertEquals(NeteaseFavoriteSyncResult.Failed, result)
        assertEquals(listOf("one", "two"), released)
    }

    @Test
    fun `refreshing all accounts skips podcast episodes and confirms uploads by reading the account`() = runBlocking {
        songs.value = favorites(listOf(song(1L), episode(2L)))
        add = { ids -> NeteasePlaylistBatchAddResult(ids.toSet(), emptySet()) }
        val released = mutableListOf<String>()
        fun tempClient(id: String) =
            mock(NeteaseClient::class.java) { call ->
                when (call.method.name) {
                    "openFavoriteSession" -> session(owner = 1L)
                    "evictConnections" -> {
                        released += id
                        null
                    }
                    else -> error("Unexpected call: ${call.method.name}")
                }
            }
        val first = tempClient("one")
        val second = tempClient("two")
        val sync = NeteaseFavoriteSync(
            settings = settings(FavoriteTarget.BOTH),
            client = { client() },
            addLikedSongs = { _, _, ids ->
                addRequests += ids
                add(ids)
            },
            likeSong = { _, _, id -> like(id) },
            accountCookies = {
                listOf(
                    "one" to mapOf("MUSIC_U" to "one"),
                    "two" to mapOf("MUSIC_U" to "two")
                )
            },
            newClient = { cookies -> if (cookies["MUSIC_U"] == "one") first else second },
            local = { repository() }
        )

        val result = sync.refreshAll()

        assertEquals(listOf(listOf(1L), listOf(1L)), addRequests)
        assertEquals(NeteaseFavoriteSyncResult.Synced(skipped = 2), result)
        assertEquals(listOf("one", "two"), released)
    }

    @Test
    fun `refreshing all accounts reports a missing liked playlist as failed`() = runBlocking {
        setLocal(1L)
        val released = mutableListOf<String>()
        fun tempClient(id: String) =
            mock(NeteaseClient::class.java) { call ->
                when (call.method.name) {
                    "openFavoriteSession" -> session(owner = 1L)
                    "evictConnections" -> {
                        released += id
                        null
                    }
                    else -> error("Unexpected call: ${call.method.name}")
                }
            }
        val first = tempClient("one")
        val second = tempClient("two")
        val sync = NeteaseFavoriteSync(
            settings = settings(FavoriteTarget.BOTH),
            client = { client() },
            addLikedSongs = { _, _, _ -> null },
            likeSong = { _, _, id -> like(id) },
            accountCookies = {
                listOf(
                    "one" to mapOf("MUSIC_U" to "one"),
                    "two" to mapOf("MUSIC_U" to "two")
                )
            },
            newClient = { cookies -> if (cookies["MUSIC_U"] == "one") first else second },
            local = { repository() }
        )

        assertEquals(NeteaseFavoriteSyncResult.Failed, sync.refreshAll())
        assertEquals(listOf("one", "two"), released)
    }

    @Test
    fun `refreshing all accounts reports login rejection as failed`() = runBlocking {
        setLocal(1L)
        val released = mutableListOf<String>()
        fun tempClient(id: String) =
            mock(NeteaseClient::class.java) { call ->
                when (call.method.name) {
                    "openFavoriteSession" -> session(owner = 1L)
                    "evictConnections" -> {
                        released += id
                        null
                    }
                    else -> error("Unexpected call: ${call.method.name}")
                }
            }
        val first = tempClient("one")
        val second = tempClient("two")
        val sync = NeteaseFavoriteSync(
            settings = settings(FavoriteTarget.BOTH),
            client = { client() },
            addLikedSongs = { _, _, ids ->
                NeteasePlaylistBatchAddResult(
                    emptySet(),
                    ids.toSet(),
                    ids.associateWith { NeteasePlaylistAddOutcome.Rejected(301, null) }
                )
            },
            likeSong = { _, _, id -> like(id) },
            accountCookies = {
                listOf(
                    "one" to mapOf("MUSIC_U" to "one"),
                    "two" to mapOf("MUSIC_U" to "two")
                )
            },
            newClient = { cookies -> if (cookies["MUSIC_U"] == "one") first else second },
            local = { repository() }
        )

        assertEquals(NeteaseFavoriteSyncResult.Failed, sync.refreshAll())
        assertEquals(listOf("one", "two"), released)
    }

    @Test
    fun `refreshing all accounts is hidden when only Netease favorites are selected`() = runBlocking {
        setLocal(1L)
        val sync = NeteaseFavoriteSync(
            settings = settings(FavoriteTarget.NETEASE),
            client = { client() },
            accountCookies = {
                listOf(
                    "one" to mapOf("MUSIC_U" to "one"),
                    "two" to mapOf("MUSIC_U" to "two")
                )
            },
            newClient = { error("should not create a client") },
            local = { repository() }
        )

        assertEquals(NeteaseFavoriteSyncResult.Failed, sync.refreshAll())
        assertEquals(emptyList<List<Long>>(), addRequests)
    }

    /** 像应用里那样一直看着红心的设置 */
    private fun TestScope.following(target: FavoriteTarget): NeteaseFavoriteSync = sync(target).also {
        backgroundScope.launch { it.readWhenHeartsNeedIt() }
        runCurrent()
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
                "accountId" -> readAccount(owner)
                "likedIds" -> { likesRead++; readRemote() }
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
                "openFavoriteSession" -> if (signedIn) session() else null
                "getSongDetailCancellable" -> {
                    onDetails()
                    """{"code":200,"songs":[${call.getArgument<List<Long>>(0).mapNotNull(details::get).joinToString(",")}]}"""
                }
                else -> error("Unexpected call: ${call.method.name}")
            }
        }

    private fun settings(target: FavoriteTarget, stored: MutableStateFlow<FavoriteTarget> = MutableStateFlow(target)): SettingsRepository =
        mock(SettingsRepository::class.java) { call ->
            when (call.method.name) {
                "getFavoriteTargetFlow" -> stored
                "getFavoriteHeartSourceFlow" -> heartSource
                "getFavoriteHeartEnabledFlow" -> heartsOn
                "setFavoriteTarget" -> {
                    stored.value = call.getArgument(0)
                    Unit
                }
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
                    saveHere()
                    songs.value = favorites(currentSongs() + call.getArgument<SongItem>(0))
                    localChanges.value++
                    Unit
                }
                "removeFromFavorites" -> {
                    val removed = call.getArgument<SongItem>(0).id
                    songs.value = favorites(currentSongs().filter { it.id != removed })
                    localChanges.value++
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

    private fun episode(id: Long) = song(id).copy(artist = "Night Harbour", album = "NeteaseNight Harbour")

    private fun downloadedEpisode(id: Long) = episode(id).copy(
        id = 900L + id, album = "Night Harbour", channelId = "local", audioId = null,
        mediaUri = "/music/$id.mp3", localFilePath = "/music/$id.mp3",
        sourceStableKey = SongIdentity(id, "netease", null).stableKey()
    )

    private fun song(id: Long) = SongItem(
        id = id, name = "song-$id", artist = "artist", album = "album", albumId = 0L,
        durationMs = 1_000L, coverUrl = null, channelId = "netease", audioId = id.toString()
    )
}
