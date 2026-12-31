package moe.ouom.neriplayer.data.local.playlist.sourcesync

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkRequest
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.common.storage.VolatileSharedPreferences
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.dao.PlaylistSourceSyncDao
import moe.ouom.neriplayer.data.local.database.entity.LocalPlaylistSyncConfigEntity
import moe.ouom.neriplayer.data.local.database.entity.LocalPlaylistSyncManagedTrackEntity
import moe.ouom.neriplayer.data.local.database.entity.LocalPlaylistSyncSourceEntity
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.SecureLocalPlaylistSyncMutationStore
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.SongSourceTags
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSource
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceCandidate
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceStatus
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceType
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncTrackState
import moe.ouom.neriplayer.data.sync.model.SyncCausalToken
import moe.ouom.neriplayer.data.sync.store.github.SecureTokenStorage
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceFetchResult
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlaylistSourceSyncManagerTest {
    private lateinit var database: NeriUserDataDatabase
    private lateinit var syncRepo: PlaylistSourceSyncRepository

    private val netease1 = song(1L, "${SongSourceTags.NETEASE}N1", "netease")
    private val netease2 = song(2L, "${SongSourceTags.NETEASE}N2", "netease")
    private val bili1 = song(101L, "${SongSourceTags.BILIBILI}|0|BV1sync00001", "bilibili")
    private val manualSong = song(999L, "Manual", "local")

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, NeriUserDataDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        syncRepo = PlaylistSourceSyncRepository(database.playlistSourceSyncDao())
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `binds NetEase and Bili sources, syncs additions and removals, and preserves manual tracks`() = runTest {
        val targetStore = FakeTargetStore(LocalPlaylist(id = 10L, name = "Mixed", songs = mutableListOf(manualSong)))
        val gateway = FakeRemoteGateway(
            responses = mutableMapOf(
                "netease:playlist:50" to PlaylistSourceFetchResult.Updated(listOf(netease1, netease2), "n-v1"),
                "bili:fav:60" to PlaylistSourceFetchResult.Updated(listOf(bili1), "b-v1")
            )
        )
        val scheduler = FakeScheduler()
        var now = 1_000_000L
        val manager = PlaylistSourceSyncManager(
            scope = TestScope(),
            syncRepo = syncRepo,
            targetStore = targetStore,
            remoteGateway = gateway,
            scheduler = scheduler,
            clock = { now }
        )

        val first = manager.saveConfigAndSync(
            playlistId = 10L,
            autoSyncEnabled = true,
            candidates = listOf(
                PlaylistSyncSourceCandidate(PlaylistSyncSourceType.NETEASE_PLAYLIST, 50L, displayName = "NetEase"),
                PlaylistSyncSourceCandidate(PlaylistSyncSourceType.BILIBILI_FAVORITE_FOLDER, 60L, displayName = "Bili")
            )
        )!!

        assertEquals(3, first.addedCount)
        assertEquals(0, first.removedCount)
        assertEquals(true, scheduler.lastScheduled)
        assertEquals(
            setOf(manualSong.stableKey(), netease1.stableKey(), netease2.stableKey(), bili1.stableKey()),
            targetStore.findPlaylist(10L)!!.songs.map { it.stableKey() }.toSet()
        )

        // 源端网易云移除 netease2，B 站拉取失败：应只移除 netease2，保留 bili1 和 manualSong
        now += 60_000L
        gateway.responses["netease:playlist:50"] = PlaylistSourceFetchResult.Updated(listOf(netease1), "n-v2")
        gateway.responses["bili:fav:60"] = PlaylistSourceFetchResult.Failed(PlaylistSyncSourceStatus.INCOMPLETE, "412")

        val second = manager.syncPlaylist(10L, forceRefresh = true)
        assertEquals(0, second.addedCount)
        assertEquals(1, second.removedCount)
        assertTrue(second.hasFailures)
        assertEquals(
            setOf(manualSong.stableKey(), netease1.stableKey(), bili1.stableKey()),
            targetStore.findPlaylist(10L)!!.songs.map { it.stableKey() }.toSet()
        )
    }

    @Test
    fun `an upgraded source backfills subtitles without readding removed songs or replacing edits`() = runTest {
        val key = "netease:playlist:50"
        val target = FakeTargetStore(LocalPlaylist(10L, "Mixed", mutableListOf(manualSong)))
        val gateway = FakeRemoteGateway(mutableMapOf(
            key to PlaylistSourceFetchResult.Updated(listOf(netease1, netease2), "old")
        ))
        val manager = manager(target, gateway)
        manager.saveConfigAndSync(10L, true, listOf(
            PlaylistSyncSourceCandidate(PlaylistSyncSourceType.NETEASE_PLAYLIST, 50L, displayName = "Mix")
        ))
        val edited = target.findPlaylist(10L)!!.songs.single { it.id == netease1.id }.copy(customName = "Custom")
        target.setSongs(10L, manualSong, edited)
        gateway.responses[key] = PlaylistSourceFetchResult.Updated(
            listOf(netease1.copy(name = "Remote", subtitle = "译名"), netease2.copy(subtitle = "Removed")), "v2:new"
        )

        val result = manager.syncPlaylist(10L, forceRefresh = false)
        assertFalse(result.unchanged)
        assertEquals(0 to 0, result.addedCount to result.removedCount)
        assertEquals(listOf(manualSong, edited.copy(subtitle = "译名")), target.findPlaylist(10L)!!.songs)
        assertTrue(manager.syncPlaylist(10L, forceRefresh = true).unchanged)
        gateway.responses[key] = PlaylistSourceFetchResult.Updated(emptyList(), "v2:empty")
        assertEquals(1, manager.syncPlaylist(10L, forceRefresh = true).removedCount)
        assertEquals(listOf(manualSong), target.findPlaylist(10L)!!.songs)
    }

    @Test
    fun `unlinking source supports keeping or removing exclusive songs and cancels schedule when empty`() = runTest {
        val targetStore = FakeTargetStore(LocalPlaylist(id = 10L, name = "Mixed", songs = mutableListOf(manualSong)))
        val gateway = FakeRemoteGateway(
            responses = mutableMapOf(
                "netease:playlist:50" to PlaylistSourceFetchResult.Updated(listOf(netease1), "n1"),
                "bili:fav:60" to PlaylistSourceFetchResult.Updated(listOf(bili1), "b1")
            )
        )
        val scheduler = FakeScheduler()
        val manager = PlaylistSourceSyncManager(
            scope = TestScope(),
            syncRepo = syncRepo,
            targetStore = targetStore,
            remoteGateway = gateway,
            scheduler = scheduler
        )
        manager.saveConfigAndSync(
            playlistId = 10L,
            autoSyncEnabled = true,
            candidates = listOf(
                PlaylistSyncSourceCandidate(PlaylistSyncSourceType.NETEASE_PLAYLIST, 50L, displayName = "NetEase"),
                PlaylistSyncSourceCandidate(PlaylistSyncSourceType.BILIBILI_FAVORITE_FOLDER, 60L, displayName = "Bili")
            )
        )

        // 解绑网易云但保留歌曲
        val removedKeep = manager.removeSource(10L, "netease:playlist:50", removeExclusiveSongs = false)
        assertEquals(0, removedKeep)
        assertTrue(targetStore.findPlaylist(10L)!!.songs.any { it.stableKey() == netease1.stableKey() })
        assertEquals(true, scheduler.lastScheduled)

        // 解绑 B 站并一并移除歌曲 -> 最后一个来源移除后取消周期任务
        val removedDrop = manager.removeSource(10L, "bili:fav:60", removeExclusiveSongs = true)
        assertEquals(1, removedDrop)
        assertFalse(targetStore.findPlaylist(10L)!!.songs.any { it.stableKey() == bili1.stableKey() })
        assertTrue(targetStore.findPlaylist(10L)!!.songs.any { it.stableKey() == manualSong.stableKey() })
        assertEquals(false, scheduler.lastScheduled)
    }

    @Test
    fun `deduplicates shared remote source fetches within a single syncAllAutoEnabled round and honors offline`() = runTest {
        val targetStore = FakeTargetStore(
            LocalPlaylist(id = 10L, name = "Mix A", songs = mutableListOf()),
            LocalPlaylist(id = 20L, name = "Mix B", songs = mutableListOf())
        )
        val gateway = FakeRemoteGateway(
            responses = mutableMapOf(
                "bili:fav:60" to PlaylistSourceFetchResult.Updated(listOf(bili1), "b1")
            )
        )
        var offline = false
        val manager = PlaylistSourceSyncManager(
            scope = TestScope(),
            syncRepo = syncRepo,
            targetStore = targetStore,
            remoteGateway = gateway,
            scheduler = FakeScheduler(),
            isOffline = { offline }
        )
        val sharedCandidate = listOf(
            PlaylistSyncSourceCandidate(PlaylistSyncSourceType.BILIBILI_FAVORITE_FOLDER, 60L, displayName = "Bili")
        )
        manager.saveConfigAndSync(10L, autoSyncEnabled = true, candidates = sharedCandidate, triggerImmediateSync = false)
        manager.saveConfigAndSync(20L, autoSyncEnabled = true, candidates = sharedCandidate, triggerImmediateSync = false)

        // 两个歌单绑了同一个来源，一轮里只拉一次，第一次同步也一样
        manager.syncAllAutoEnabled(reason = "periodic", forceRefresh = false, cooldownMs = 0L)
        assertEquals(1, gateway.fetchCount["bili:fav:60"])
        assertEquals(setOf(bili1.stableKey()), targetStore.songKeys(10L))
        assertEquals(setOf(bili1.stableKey()), targetStore.songKeys(20L))

        offline = true
        val offlineResult = manager.syncPlaylist(10L, forceRefresh = true)
        assertTrue(offlineResult.skippedBecauseOffline)
    }

    @Test
    fun `in-flight sync does not re-enable disabled source or resurrect removed source`() = runTest {
        val targetStore = FakeTargetStore(LocalPlaylist(id = 10L, name = "Mixed", songs = mutableListOf(manualSong)))
        val fetchStarted = CompletableDeferred<Unit>()
        val releaseFetch = CompletableDeferred<Unit>()
        val gateway = FakeRemoteGateway(
            responses = mutableMapOf(
                "netease:playlist:50" to PlaylistSourceFetchResult.Updated(listOf(netease1), "n1"),
                "bili:fav:60" to PlaylistSourceFetchResult.Updated(listOf(bili1), "b1")
            ),
            onBeforeFetch = { source ->
                if (source.sourceKey == "netease:playlist:50") {
                    fetchStarted.complete(Unit)
                    releaseFetch.await()
                }
            }
        )
        val manager = PlaylistSourceSyncManager(
            scope = TestScope(),
            syncRepo = syncRepo,
            targetStore = targetStore,
            remoteGateway = gateway,
            scheduler = FakeScheduler()
        )
        manager.saveConfigAndSync(
            playlistId = 10L,
            autoSyncEnabled = true,
            candidates = listOf(
                PlaylistSyncSourceCandidate(PlaylistSyncSourceType.NETEASE_PLAYLIST, 50L, displayName = "NetEase"),
                PlaylistSyncSourceCandidate(PlaylistSyncSourceType.BILIBILI_FAVORITE_FOLDER, 60L, displayName = "Bili")
            ),
            triggerImmediateSync = false
        )

        val syncJob = async { manager.syncPlaylist(10L, forceRefresh = true) }
        fetchStarted.await()

        // 抓取进行中：用户停用网易云来源，并移除 B 站来源
        manager.setSourceEnabled(10L, "netease:playlist:50", enabled = false)
        manager.removeSource(10L, "bili:fav:60", removeExclusiveSongs = false)

        releaseFetch.complete(Unit)
        syncJob.await()

        val latestConfig = syncRepo.getConfig(10L)!!
        assertEquals(listOf("netease:playlist:50"), latestConfig.sources.map { it.sourceKey })
        assertFalse(latestConfig.sources.single().enabled)
        // 停用和已移除的来源均不得向歌单写入歌曲
        assertEquals(listOf(manualSong.stableKey()), targetStore.findPlaylist(10L)!!.songs.map { it.stableKey() })
    }

    @Test
    fun `unlinking source with removeExclusiveSongs preserves pre-existing manual song matching source`() = runTest {
        // 用户先手动加入了 netease1，再绑定包含 netease1 和 netease2 的网易云歌单
        val targetStore = FakeTargetStore(LocalPlaylist(id = 10L, name = "Mixed", songs = mutableListOf(netease1)))
        val gateway = FakeRemoteGateway(
            responses = mutableMapOf(
                "netease:playlist:50" to PlaylistSourceFetchResult.Updated(listOf(netease1, netease2), "n1")
            )
        )
        val manager = PlaylistSourceSyncManager(
            scope = TestScope(),
            syncRepo = syncRepo,
            targetStore = targetStore,
            remoteGateway = gateway,
            scheduler = FakeScheduler()
        )
        manager.saveConfigAndSync(
            playlistId = 10L,
            autoSyncEnabled = true,
            candidates = listOf(
                PlaylistSyncSourceCandidate(PlaylistSyncSourceType.NETEASE_PLAYLIST, 50L, displayName = "NetEase")
            )
        )

        val removed = manager.removeSource(10L, "netease:playlist:50", removeExclusiveSongs = true)
        assertEquals(1, removed)
        assertEquals(listOf(netease1.stableKey()), targetStore.findPlaylist(10L)!!.songs.map { it.stableKey() })
    }

    @Test
    fun `resetAuthErrorsForType only clears status without touching disabled flag or resurrecting unlinked source`() = runTest {
        val targetStore = FakeTargetStore(LocalPlaylist(id = 10L, name = "Mixed", songs = mutableListOf()))
        val gateway = FakeRemoteGateway(
            responses = mutableMapOf(
                "netease:playlist:50" to PlaylistSourceFetchResult.Failed(PlaylistSyncSourceStatus.AUTH_REQUIRED, "301"),
                "bili:fav:60" to PlaylistSourceFetchResult.Failed(PlaylistSyncSourceStatus.AUTH_REQUIRED, "-101")
            )
        )
        val manager = PlaylistSourceSyncManager(
            scope = TestScope(),
            syncRepo = syncRepo,
            targetStore = targetStore,
            remoteGateway = gateway,
            scheduler = FakeScheduler()
        )
        manager.saveConfigAndSync(
            playlistId = 10L,
            autoSyncEnabled = true,
            candidates = listOf(
                PlaylistSyncSourceCandidate(PlaylistSyncSourceType.NETEASE_PLAYLIST, 50L, displayName = "NetEase"),
                PlaylistSyncSourceCandidate(PlaylistSyncSourceType.BILIBILI_FAVORITE_FOLDER, 60L, displayName = "Bili")
            )
        )
        manager.setSourceEnabled(10L, "netease:playlist:50", enabled = false)
        syncRepo.resetAuthErrorsForType(PlaylistSyncSourceType.NETEASE_PLAYLIST)

        val updated = syncRepo.getConfig(10L)!!
        val neteaseSource = updated.sources.first { it.sourceKey == "netease:playlist:50" }
        val biliSource = updated.sources.first { it.sourceKey == "bili:fav:60" }
        assertEquals(PlaylistSyncSourceStatus.IDLE, neteaseSource.lastStatus)
        assertFalse(neteaseSource.enabled)
        assertEquals(PlaylistSyncSourceStatus.AUTH_REQUIRED, biliSource.lastStatus)
    }

    @Test
    fun `syncAllAutoEnabled rechecks autoSyncEnabled before processing queued playlists while manual sync still works`() = runTest {
        val targetStore = FakeTargetStore(
            LocalPlaylist(id = 10L, name = "First", songs = mutableListOf()),
            LocalPlaylist(id = 20L, name = "Second", songs = mutableListOf())
        )
        val firstFetchStarted = CompletableDeferred<Unit>()
        val releaseFirstFetch = CompletableDeferred<Unit>()
        val gateway = FakeRemoteGateway(
            responses = mutableMapOf(
                "netease:playlist:50" to PlaylistSourceFetchResult.Updated(listOf(netease1), "n1"),
                "bili:fav:60" to PlaylistSourceFetchResult.Updated(listOf(bili1), "b1")
            ),
            onBeforeFetch = { source ->
                if (source.sourceKey == "netease:playlist:50") {
                    firstFetchStarted.complete(Unit)
                    releaseFirstFetch.await()
                }
            }
        )
        val manager = PlaylistSourceSyncManager(
            scope = TestScope(),
            syncRepo = syncRepo,
            targetStore = targetStore,
            remoteGateway = gateway,
            scheduler = FakeScheduler()
        )
        manager.saveConfigAndSync(
            playlistId = 10L,
            autoSyncEnabled = true,
            candidates = listOf(
                PlaylistSyncSourceCandidate(PlaylistSyncSourceType.NETEASE_PLAYLIST, 50L, displayName = "NetEase")
            ),
            triggerImmediateSync = false
        )
        manager.saveConfigAndSync(
            playlistId = 20L,
            autoSyncEnabled = true,
            candidates = listOf(
                PlaylistSyncSourceCandidate(PlaylistSyncSourceType.BILIBILI_FAVORITE_FOLDER, 60L, displayName = "Bili")
            ),
            triggerImmediateSync = false
        )

        val autoJob = async { manager.syncAllAutoEnabled(reason = "periodic", forceRefresh = false, cooldownMs = 0L) }
        firstFetchStarted.await()

        // 在第一个歌单同步期间关闭第二个歌单的自动同步开关
        manager.setAutoSyncEnabled(20L, enabled = false)
        releaseFirstFetch.complete(Unit)
        autoJob.await()

        // 第二个歌单在排队轮到自己时必须重新检查 autoSyncEnabled，不再发起抓取也不改歌单
        assertEquals(0, gateway.fetchCount["bili:fav:60"] ?: 0)
        assertTrue(targetStore.findPlaylist(20L)!!.songs.isEmpty())

        // 显式手动立即同步仍应正常执行
        val manual = manager.syncPlaylist(20L, forceRefresh = true)
        assertEquals(1, manual.addedCount)
        assertEquals(listOf(bili1.stableKey()), targetStore.findPlaylist(20L)!!.songs.map { it.stableKey() })
    }

    @Test
    fun `sync keeps running and commits after the caller goes away`() = runTest {
        val targetStore = FakeTargetStore(LocalPlaylist(id = 10L, name = "Mixed", songs = mutableListOf(manualSong)))
        val fetchStarted = CompletableDeferred<Unit>()
        val releaseFetch = CompletableDeferred<Unit>()
        val gateway = FakeRemoteGateway(
            responses = mutableMapOf(NETEASE_KEY to PlaylistSourceFetchResult.Updated(listOf(netease1), "n1")),
            onBeforeFetch = {
                fetchStarted.complete(Unit)
                releaseFetch.await()
            }
        )
        val manager = manager(targetStore, gateway)

        val sheet = launch { manager.saveConfigAndSync(10L, autoSyncEnabled = true, candidates = listOf(neteaseCandidate)) }
        fetchStarted.await()
        sheet.cancelAndJoin()
        releaseFetch.complete(Unit)
        withContext(Dispatchers.IO) {
            withTimeout(10_000L) { manager.runtimeStates.first { it[10L]?.lastResult != null } }
        }

        assertEquals(setOf(netease1.stableKey(), manualSong.stableKey()), targetStore.songKeys(10L))
        assertEquals(PlaylistSyncSourceStatus.SUCCESS, syncRepo.getConfig(10L)!!.sources.single().lastStatus)
    }

    @Test
    fun `schedule only counts existing playlists and survives a failed lookup`() = runTest {
        val targetStore = FakeTargetStore(LocalPlaylist(id = 10L, name = "Mixed", songs = mutableListOf()))
        val scheduler = FakeScheduler()
        val manager = manager(targetStore, FakeRemoteGateway(mutableMapOf()), scheduler)
        manager.saveConfigAndSync(10L, true, listOf(neteaseCandidate), triggerImmediateSync = false)
        assertEquals(true, scheduler.lastScheduled)

        scheduler.lastScheduled = null
        targetStore.initialized = { error("storage unavailable") }
        manager.refreshPeriodicSchedule()
        targetStore.initialized = { false }
        manager.refreshPeriodicSchedule()
        assertNull(scheduler.lastScheduled)

        targetStore.initialized = { awaitCancellation() }
        val refresh = launch { manager.refreshPeriodicSchedule() }
        testScheduler.runCurrent()
        refresh.cancelAndJoin()
        assertNull(scheduler.lastScheduled)

        targetStore.initialized = { true }
        targetStore.deletePlaylist(10L)
        manager.refreshPeriodicSchedule()
        assertEquals(false, scheduler.lastScheduled)
    }

    @Test
    fun `config that cannot be read is read again instead of failing the screen`() = runTest {
        syncRepo.saveConfigAndSources(10L, autoSyncEnabled = true, candidates = listOf(neteaseCandidate))
        val dao = database.playlistSourceSyncDao()
        var failuresLeft = 0
        fun <T> failingFirst(source: Flow<T>): Flow<T> = flow {
            if (failuresLeft-- > 0) throw SQLiteException("disk I/O error")
            emitAll(source)
        }
        val unreliable = PlaylistSourceSyncRepository(object : PlaylistSourceSyncDao by dao {
            override fun observeConfigs() = failingFirst(dao.observeConfigs())
            override fun observeSourcesForPlaylist(playlistId: Long) = failingFirst(dao.observeSourcesForPlaylist(playlistId))
        })

        failuresLeft = 2
        assertEquals(listOf(10L), unreliable.observeConfigs().first().map { it.playlistId })
        failuresLeft = 2
        assertEquals(listOf(NETEASE_KEY), unreliable.observeConfig(10L).first()!!.sources.map { it.sourceKey })
    }

    @Test
    fun `background sync stops with a deleted playlist and comes back when it is restored`() = runTest {
        val playlist = LocalPlaylist(id = 10L, name = "Mixed", songs = mutableListOf())
        val targetStore = FakeTargetStore(playlist)
        val scheduler = FakeScheduler()
        val manager = manager(targetStore, FakeRemoteGateway(mutableMapOf()), scheduler)
        manager.saveConfigAndSync(10L, true, listOf(neteaseCandidate), triggerImmediateSync = false)
        val following = launch { manager.keepPeriodicScheduleUpdated() }

        targetStore.deletePlaylist(10L)
        scheduler.awaitScheduled(false)
        targetStore.restorePlaylist(playlist)
        scheduler.awaitScheduled(true)
        following.cancelAndJoin()
    }

    @Test
    fun `song deleted by the user stays deleted while the source keeps changing`() = runTest {
        val targetStore = FakeTargetStore(LocalPlaylist(id = 10L, name = "Mixed", songs = mutableListOf()))
        val gateway = FakeRemoteGateway(
            mutableMapOf(NETEASE_KEY to PlaylistSourceFetchResult.Updated(listOf(netease1), "n1"))
        )
        val manager = manager(targetStore, gateway)
        manager.saveConfigAndSync(10L, true, listOf(neteaseCandidate))
        targetStore.setSongs(10L)

        gateway.responses[NETEASE_KEY] = PlaylistSourceFetchResult.Updated(listOf(netease1, netease2), "n2")
        val result = manager.syncPlaylist(10L)

        assertEquals(1, result.addedCount)
        assertEquals(setOf(netease2.stableKey()), targetStore.songKeys(10L))
    }

    @Test
    fun `incomplete source adds songs, keeps the rest, and reports incomplete`() = runTest {
        val targetStore = FakeTargetStore(LocalPlaylist(id = 10L, name = "Mixed", songs = mutableListOf()))
        val gateway = FakeRemoteGateway(
            mutableMapOf(NETEASE_KEY to PlaylistSourceFetchResult.Updated(listOf(netease1), "n1"))
        )
        val manager = manager(targetStore, gateway)
        manager.saveConfigAndSync(10L, true, listOf(neteaseCandidate))

        gateway.responses[NETEASE_KEY] =
            PlaylistSourceFetchResult.Updated(listOf(netease2), "n2", complete = false)
        val partial = manager.syncPlaylist(10L)

        assertEquals(1, partial.addedCount)
        assertEquals(0, partial.removedCount)
        assertEquals(PlaylistSyncSourceStatus.INCOMPLETE, partial.failedOutcomes.single().status)
        assertEquals(setOf(netease1.stableKey(), netease2.stableKey()), targetStore.songKeys(10L))

        // 没有变化的那次也得说清楚内容不完整，首数沿用上次的
        gateway.responses[NETEASE_KEY] = PlaylistSourceFetchResult.Unchanged("n2", complete = false)
        val unchanged = manager.syncPlaylist(10L)
        assertEquals(PlaylistSyncSourceStatus.INCOMPLETE, unchanged.sourceOutcomes.single().status)
        assertEquals(1, syncRepo.getConfig(10L)!!.sources.single().lastTrackCount)
    }

    @Test
    fun `source keeps the platform's song count when some songs are unavailable`() = runTest {
        val targetStore = FakeTargetStore(LocalPlaylist(id = 10L, name = "Mixed", songs = mutableListOf()))
        val gateway = FakeRemoteGateway(
            mutableMapOf(
                NETEASE_KEY to PlaylistSourceFetchResult.Updated(listOf(netease1), "n1", unavailableSongs = listOf(netease2))
            )
        )
        val manager = manager(targetStore, gateway)

        val result = manager.saveConfigAndSync(10L, true, listOf(neteaseCandidate))!!

        assertEquals(1, result.addedCount)
        assertEquals(2, syncRepo.getConfig(10L)!!.sources.single().lastTrackCount)
    }

    @Test
    fun `songs are removed only after the platform named the same songs twice`() = runTest {
        val targetStore = FakeTargetStore(LocalPlaylist(id = 10L, name = "Mixed", songs = mutableListOf()))
        val gateway = FakeRemoteGateway(
            mutableMapOf(NETEASE_KEY to PlaylistSourceFetchResult.Updated(listOf(netease1, netease2), "n1"))
        )
        val manager = manager(targetStore, gateway)
        manager.saveConfigAndSync(10L, true, listOf(neteaseCandidate))
        manager.syncPlaylist(10L)
        assertEquals("nothing went missing, so nothing is asked again", 0, gateway.checks)

        gateway.responses[NETEASE_KEY] = PlaylistSourceFetchResult.Updated(listOf(netease1), "n2")
        val confirming = gateway.members
        val unhelpful = listOf(
            true to PlaylistSourceFetchResult.Failed(PlaylistSyncSourceStatus.INCOMPLETE),
            true to named(),
            true to named(netease1, netease2),
            true to named(netease1, complete = false),
            false to named(netease1)
        )
        for ((signedIn, answer) in unhelpful) {
            gateway.signedIn = signedIn
            gateway.members = { answer }
            val result = manager.syncPlaylist(10L)
            assertEquals("$signedIn $answer", 0, result.removedCount)
            assertEquals(PlaylistSyncSourceStatus.INCOMPLETE, result.sourceOutcomes.single().status)
            assertEquals("the next sync reads it again", "", syncRepo.getConfig(10L)!!.sources.single().lastSnapshotSignature)
        }
        assertEquals("a signed out account is not asked", 4, gateway.checks)
        assertEquals(setOf(netease1.stableKey(), netease2.stableKey()), targetStore.songKeys(10L))

        gateway.signedIn = true
        gateway.members = confirming
        assertEquals(1, manager.syncPlaylist(10L).removedCount)
        assertEquals(setOf(netease1.stableKey()), targetStore.songKeys(10L))
    }

    @Test
    fun `a source keeps its song on record until its removal is confirmed, even if another source has it`() = runTest {
        val other = neteaseCandidate.copy(remoteId = 51L)
        val targetStore = FakeTargetStore(LocalPlaylist(id = 10L, name = "Mixed", songs = mutableListOf()))
        val both = listOf(netease1, netease2)
        val gateway = FakeRemoteGateway(
            mutableMapOf(
                NETEASE_KEY to PlaylistSourceFetchResult.Updated(both, "n1"),
                other.sourceKey to PlaylistSourceFetchResult.Updated(both, "m1")
            )
        )
        val manager = manager(targetStore, gateway)
        manager.saveConfigAndSync(10L, true, listOf(neteaseCandidate, other))

        // 第一个来源漏给了一首，另一个来源还有，歌单里看不出来；之后另一个来源真的移出了它
        val confirming = gateway.members
        gateway.members = { named(netease1, netease2) }
        gateway.responses[NETEASE_KEY] = PlaylistSourceFetchResult.Updated(listOf(netease1), "n2")
        manager.syncPlaylist(10L)
        gateway.members = confirming
        gateway.responses[NETEASE_KEY] = PlaylistSourceFetchResult.Failed(PlaylistSyncSourceStatus.NETWORK_ERROR)
        gateway.responses[other.sourceKey] = PlaylistSourceFetchResult.Updated(listOf(netease1), "m2")

        assertEquals(0, manager.syncPlaylist(10L).removedCount)
        assertEquals(setOf(netease1.stableKey(), netease2.stableKey()), targetStore.songKeys(10L))
    }

    @Test
    fun `a song only the check of another source mentions stays`() = runTest {
        val netease3 = netease1.copy(id = 99L, audioId = "99")
        val other = neteaseCandidate.copy(remoteId = 51L)
        val targetStore = FakeTargetStore(LocalPlaylist(id = 10L, name = "Mixed", songs = mutableListOf()))
        val gateway = FakeRemoteGateway(
            mutableMapOf(
                NETEASE_KEY to PlaylistSourceFetchResult.Updated(listOf(netease1, netease3), "n1"),
                other.sourceKey to PlaylistSourceFetchResult.Updated(listOf(netease1, netease2), "m1")
            )
        )
        val manager = manager(targetStore, gateway)
        manager.saveConfigAndSync(10L, true, listOf(neteaseCandidate, other))

        // 歌从第二个来源移到了第一个，第一个来源第一遍还没列出它，核对那一遍列出了
        gateway.responses[NETEASE_KEY] = PlaylistSourceFetchResult.Updated(listOf(netease1), "n2")
        gateway.responses[other.sourceKey] = PlaylistSourceFetchResult.Updated(listOf(netease1), "m2")
        val confirming = gateway.members
        gateway.members = { key -> if (key == NETEASE_KEY) named(netease1, netease2) else confirming(key) }

        assertEquals(0, manager.syncPlaylist(10L).removedCount)
        assertEquals(setOf(netease1, netease2, netease3).map { it.stableKey() }.toSet(), targetStore.songKeys(10L))

        gateway.members = confirming
        assertEquals("both sources let go of them now", 2, manager.syncPlaylist(10L).removedCount)
        assertEquals(setOf(netease1.stableKey()), targetStore.songKeys(10L))
    }

    @Test
    fun `a source that is always refused does not keep the others of its platform waiting`() = runTest {
        val targetStore = FakeTargetStore(
            LocalPlaylist(id = 10L, name = "First", songs = mutableListOf()),
            LocalPlaylist(id = 11L, name = "Second", songs = mutableListOf())
        )
        val second = neteaseCandidate.copy(remoteId = 51L)
        val refused = PlaylistSourceFetchResult.Failed(PlaylistSyncSourceStatus.FAILED, "slow down", refused = true)
        val gateway = FakeRemoteGateway(
            mutableMapOf(NETEASE_KEY to refused, second.sourceKey to PlaylistSourceFetchResult.Updated(listOf(netease2), "m1"))
        )
        var now = 1_000_000_000L
        val manager = manager(targetStore, gateway, clock = { now })
        manager.saveConfigAndSync(10L, true, listOf(neteaseCandidate), triggerImmediateSync = false)
        manager.saveConfigAndSync(11L, true, listOf(second), triggerImmediateSync = false)

        manager.syncAllAutoEnabled(reason = "periodic", cooldownMs = 0L)
        assertEquals("the platform had enough", mapOf(NETEASE_KEY to 1), gateway.fetchCount)
        assertEquals(PlaylistSyncSourceStatus.FAILED, syncRepo.getConfig(11L)!!.sources.single().lastStatus)

        now += 1_000L
        manager.syncAllAutoEnabled(reason = "periodic", cooldownMs = 0L)
        assertEquals(mapOf(NETEASE_KEY to 2, second.sourceKey to 1), gateway.fetchCount)
        assertEquals(setOf(netease2.stableKey()), targetStore.songKeys(11L))
    }

    @Test
    fun `songs read before a source broke off are added and a dead network is worth a retry`() = runTest {
        val targetStore = FakeTargetStore(LocalPlaylist(id = 10L, name = "Mixed", songs = mutableListOf()))
        val dead = PlaylistSourceFetchResult.Failed(PlaylistSyncSourceStatus.NETWORK_ERROR, "timeout")
        val gateway = FakeRemoteGateway(
            mutableMapOf(NETEASE_KEY to PlaylistSourceFetchResult.Updated(listOf(netease1, netease2), "n1"))
        )
        var now = 1_000_000_000L
        val manager = manager(targetStore, gateway, clock = { now })
        manager.saveConfigAndSync(10L, true, listOf(neteaseCandidate))

        val netease3 = netease1.copy(id = 99L, audioId = "99")
        gateway.responses[NETEASE_KEY] = PlaylistSourceFetchResult.Updated(listOf(netease3), "", complete = false, shortfall = dead)
        now += 1_000L
        assertFalse("the background job comes back soon", manager.runPeriodicSync(isRetry = false))
        assertEquals(setOf(netease1, netease2, netease3).map { it.stableKey() }.toSet(), targetStore.songKeys(10L))
        val source = syncRepo.getConfig(10L)!!.sources.single()
        assertEquals(PlaylistSyncSourceStatus.NETWORK_ERROR to "timeout", source.lastStatus to source.lastErrorMessage)
        assertEquals("a part of the list must not make the playlist look shorter", 2, source.lastTrackCount)

        gateway.responses[NETEASE_KEY] = PlaylistSourceFetchResult.Updated(listOf(netease1, netease2, netease3), "n2")
        now += 1_000L
        assertTrue(manager.runPeriodicSync(isRetry = true))
        assertEquals(PlaylistSyncSourceStatus.SUCCESS, syncRepo.getConfig(10L)!!.sources.single().lastStatus)
    }

    @Test
    fun `last synced time only moves when a source succeeded`() = runTest {
        val targetStore = FakeTargetStore(LocalPlaylist(id = 10L, name = "Mixed", songs = mutableListOf()))
        val gateway = FakeRemoteGateway(
            mutableMapOf(NETEASE_KEY to PlaylistSourceFetchResult.Updated(listOf(netease1), "n1"))
        )
        var now = 1_000L
        val manager = manager(targetStore, gateway, clock = { now })
        manager.saveConfigAndSync(10L, true, listOf(neteaseCandidate))
        assertEquals(1_000L, syncRepo.getConfig(10L)!!.lastSyncedAt)

        now = 2_000L
        gateway.responses[NETEASE_KEY] = PlaylistSourceFetchResult.Failed(PlaylistSyncSourceStatus.NETWORK_ERROR)
        manager.syncPlaylist(10L)
        assertEquals(1_000L, syncRepo.getConfig(10L)!!.lastSyncedAt)

        now = 3_000L
        gateway.responses[NETEASE_KEY] = PlaylistSourceFetchResult.Unchanged("n1")
        manager.syncPlaylist(10L)
        assertEquals(3_000L, syncRepo.getConfig(10L)!!.lastSyncedAt)
    }

    @Test
    fun `a background sync that hit a dead network fetches again on its first retry`() = runTest {
        val targetStore = FakeTargetStore(LocalPlaylist(id = 10L, name = "Mixed", songs = mutableListOf()))
        val gateway = FakeRemoteGateway(
            mutableMapOf(NETEASE_KEY to PlaylistSourceFetchResult.Failed(PlaylistSyncSourceStatus.NETWORK_ERROR))
        )
        var now = 1_000_000L
        val manager = manager(targetStore, gateway, clock = { now })
        manager.saveConfigAndSync(10L, true, listOf(neteaseCandidate), triggerImmediateSync = false)

        assertFalse(manager.runPeriodicSync(isRetry = false))

        // 升级前就排好的任务只隔半分钟重试，比自动同步的冷却时间短得多
        now += WorkRequest.DEFAULT_BACKOFF_DELAY_MILLIS
        assertFalse(manager.runPeriodicSync(isRetry = true))
        now += periodicPlaylistSourceSyncRequest().workSpec.backoffDelayDuration
        gateway.responses[NETEASE_KEY] = PlaylistSourceFetchResult.Updated(listOf(netease1), "n1")
        assertTrue(manager.runPeriodicSync(isRetry = true))
        assertEquals(3, gateway.fetchCount[NETEASE_KEY])
        assertEquals(setOf(netease1.stableKey()), targetStore.songKeys(10L))
    }

    @Test
    fun `a retry leaves alone the sources that were already fetched`() = runTest {
        val targetStore = FakeTargetStore(
            LocalPlaylist(id = 10L, name = "Mixed", songs = mutableListOf()),
            LocalPlaylist(id = 11L, name = "Fine", songs = mutableListOf())
        )
        val other = neteaseCandidate.copy(remoteId = 51L)
        val broken = neteaseCandidate.copy(remoteId = 52L)
        val gateway = FakeRemoteGateway(
            mutableMapOf(
                NETEASE_KEY to PlaylistSourceFetchResult.Updated(listOf(netease1), "n1"),
                other.sourceKey to PlaylistSourceFetchResult.Updated(listOf(netease2), "m1"),
                broken.sourceKey to PlaylistSourceFetchResult.Failed(PlaylistSyncSourceStatus.NETWORK_ERROR)
            )
        )
        var now = 1_000_000_000L
        val manager = manager(targetStore, gateway, clock = { now })
        manager.saveConfigAndSync(10L, true, listOf(neteaseCandidate, broken), triggerImmediateSync = false)
        manager.saveConfigAndSync(11L, true, listOf(other), triggerImmediateSync = false)

        assertFalse(manager.runPeriodicSync(isRetry = false))
        repeat(2) {
            now += PlaylistSourceSyncManager.FOREGROUND_COOLDOWN_MS * 2
            assertFalse(manager.runPeriodicSync(isRetry = true))
        }

        assertEquals(mapOf(NETEASE_KEY to 1, other.sourceKey to 1, broken.sourceKey to 3), gateway.fetchCount)
        assertEquals("the songs of the other source stay", setOf(netease1.stableKey()), targetStore.songKeys(10L))
    }

    @Test
    fun `a retry picks up the playlists an aborted background sync never reached`() = runTest {
        val targetStore = FakeTargetStore(
            LocalPlaylist(id = 10L, name = "First", songs = mutableListOf()),
            LocalPlaylist(id = 11L, name = "Second", songs = mutableListOf())
        )
        val second = neteaseCandidate.copy(remoteId = 51L)
        val gateway = FakeRemoteGateway(
            mutableMapOf(
                NETEASE_KEY to PlaylistSourceFetchResult.Updated(listOf(netease1), "n1"),
                second.sourceKey to PlaylistSourceFetchResult.Updated(listOf(netease2), "m1")
            )
        )
        var now = 1_000_000_000L
        val manager = manager(targetStore, gateway, clock = { now })
        manager.saveConfigAndSync(10L, true, listOf(neteaseCandidate), triggerImmediateSync = false)
        manager.saveConfigAndSync(11L, true, listOf(second), triggerImmediateSync = false)
        targetStore.interruptBeforeWriting { manager.runPeriodicSync(isRetry = false) }

        now += 1_000L
        assertTrue(manager.runPeriodicSync(isRetry = true))
        assertEquals(setOf(netease1.stableKey()), targetStore.songKeys(10L))
        assertEquals(setOf(netease2.stableKey()), targetStore.songKeys(11L))
    }

    @Test
    fun `a retry does not skip a source just because it was refused in an earlier period`() = runTest {
        val targetStore = FakeTargetStore(
            LocalPlaylist(id = 10L, name = "First", songs = mutableListOf()),
            LocalPlaylist(id = 11L, name = "Second", songs = mutableListOf())
        )
        val second = neteaseCandidate.copy(remoteId = 51L)
        val gateway = FakeRemoteGateway(
            mutableMapOf(
                NETEASE_KEY to PlaylistSourceFetchResult.Updated(listOf(netease1), "n1"),
                second.sourceKey to PlaylistSourceFetchResult.Failed(PlaylistSyncSourceStatus.INCOMPLETE)
            )
        )
        var now = 1_000_000_000L
        val manager = manager(targetStore, gateway, clock = { now })
        manager.saveConfigAndSync(10L, true, listOf(neteaseCandidate), triggerImmediateSync = false)
        manager.saveConfigAndSync(11L, true, listOf(second), triggerImmediateSync = false)
        assertTrue(manager.runPeriodicSync(isRetry = false))

        // 到了下一个周期，前一个歌单写到一半停下，没轮到的那个来源这时已经恢复
        now += periodicPlaylistSourceSyncRequest().workSpec.intervalDuration
        gateway.responses[NETEASE_KEY] = PlaylistSourceFetchResult.Updated(listOf(netease1, netease2), "n2")
        gateway.responses[second.sourceKey] = PlaylistSourceFetchResult.Updated(listOf(netease2), "m1")
        targetStore.interruptBeforeWriting { manager.runPeriodicSync(isRetry = false) }
        now += 60_000L

        assertTrue(manager.runPeriodicSync(isRetry = true))
        assertEquals(setOf(netease2.stableKey()), targetStore.songKeys(11L))
    }

    @Test
    fun `background sync does not ask for a retry when trying again soon cannot help`() = runTest {
        val targetStore = FakeTargetStore(LocalPlaylist(id = 10L, name = "Mixed", songs = mutableListOf()))
        val gateway = FakeRemoteGateway(mutableMapOf())
        var now = 1_000_000L
        val manager = manager(targetStore, gateway, clock = { now })
        manager.saveConfigAndSync(10L, true, listOf(neteaseCandidate), triggerImmediateSync = false)

        // 登录失效、来源没了、被限流，马上再拉也是一样
        for (status in listOf(
            PlaylistSyncSourceStatus.AUTH_REQUIRED,
            PlaylistSyncSourceStatus.NOT_FOUND,
            PlaylistSyncSourceStatus.INCOMPLETE,
            PlaylistSyncSourceStatus.FAILED
        )) {
            now += PlaylistSourceSyncManager.FOREGROUND_COOLDOWN_MS
            gateway.responses[NETEASE_KEY] = PlaylistSourceFetchResult.Failed(status)
            assertTrue("$status", manager.runPeriodicSync(isRetry = false))
            assertTrue("$status", manager.runPeriodicSync(isRetry = true))
        }
        assertEquals(4, gateway.fetchCount[NETEASE_KEY])
    }

    @Test
    fun `interrupted add is picked up again even when the source did not change`() = runTest {
        val targetStore = FakeTargetStore(LocalPlaylist(id = 10L, name = "Mixed", songs = mutableListOf()))
        val gateway = FakeRemoteGateway(
            mutableMapOf(NETEASE_KEY to PlaylistSourceFetchResult.Updated(listOf(netease1), "n1"))
        )
        val manager = manager(targetStore, gateway)
        manager.saveConfigAndSync(10L, true, listOf(neteaseCandidate), triggerImmediateSync = false)
        targetStore.interruptBeforeWriting { manager.syncPlaylist(10L) }
        gateway.forcedFetches.clear()

        manager.syncAllAutoEnabled(reason = "periodic", cooldownMs = 0L)

        assertEquals(listOf(true), gateway.forcedFetches)
        assertEquals(setOf(netease1.stableKey()), targetStore.songKeys(10L))
        assertEquals(
            PlaylistSyncTrackState.SYNCED,
            syncRepo.getTracksBySource(10L, targetStore.findPlaylist(10L)!!.songs) { emptySet() }
                .getValue(NETEASE_KEY).getValue(netease1.stableKey())
        )
    }

    @Test
    fun `song the user added after an interrupted sync stays when the source drops it`() = runTest {
        val targetStore = FakeTargetStore(LocalPlaylist(id = 10L, name = "Mixed", songs = mutableListOf()))
        val gateway = FakeRemoteGateway(
            mutableMapOf(NETEASE_KEY to PlaylistSourceFetchResult.Updated(listOf(netease1), "n1"))
        )
        val manager = manager(targetStore, gateway)
        manager.saveConfigAndSync(10L, true, listOf(neteaseCandidate), triggerImmediateSync = false)
        targetStore.interruptBeforeWriting { manager.syncPlaylist(10L) }
        targetStore.setSongs(10L, netease1.copy(syncMembershipTokens = listOf(SyncCausalToken("phone", 500L))))

        gateway.responses[NETEASE_KEY] = PlaylistSourceFetchResult.Updated(emptyList(), "n2")
        val result = manager.syncPlaylist(10L)

        assertEquals(0, result.removedCount)
        assertEquals(setOf(netease1.stableKey()), targetStore.songKeys(10L))
    }

    @Test
    fun `unlinking with songs leaves a song the user added after an interrupted sync`() = runTest {
        val targetStore = FakeTargetStore(LocalPlaylist(id = 10L, name = "Mixed", songs = mutableListOf()))
        val gateway = FakeRemoteGateway(
            mutableMapOf(NETEASE_KEY to PlaylistSourceFetchResult.Updated(listOf(netease1), "n1"))
        )
        val manager = manager(targetStore, gateway)
        manager.saveConfigAndSync(10L, true, listOf(neteaseCandidate), triggerImmediateSync = false)
        targetStore.interruptBeforeWriting { manager.syncPlaylist(10L) }
        targetStore.setSongs(10L, netease1.copy(syncMembershipTokens = listOf(SyncCausalToken("phone", 500L))))

        assertEquals(0, manager.removeSource(10L, NETEASE_KEY, removeExclusiveSongs = true))
        assertEquals(setOf(netease1.stableKey()), targetStore.songKeys(10L))
    }

    @Test
    fun `song written before the sync state was saved still follows its source`() = runTest {
        val targetStore = FakeTargetStore(LocalPlaylist(id = 10L, name = "Mixed", songs = mutableListOf()))
        val gateway = FakeRemoteGateway(
            mutableMapOf(NETEASE_KEY to PlaylistSourceFetchResult.Updated(listOf(netease1), "n1"))
        )
        val interrupted = manager(targetStore, gateway, syncRepo = syncRepoThatCannotSaveResults())
        assertTrue(runCatching { interrupted.saveConfigAndSync(10L, true, listOf(neteaseCandidate)) }.isFailure)
        assertEquals(setOf(netease1.stableKey()), targetStore.songKeys(10L))

        gateway.responses[NETEASE_KEY] = PlaylistSourceFetchResult.Updated(emptyList(), "n2")
        assertEquals(1, manager(targetStore, gateway).syncPlaylist(10L).removedCount)
        assertTrue(targetStore.songKeys(10L).isEmpty())
    }

    @Test
    fun `song the user removed after its sync state was lost does not come back`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val deletions = SecureTokenStorage.forTest(VolatileSharedPreferences.shared("interrupted-source-sync"))
        val playlists = LocalPlaylistRepository.createForTest(
            context,
            File(context.cacheDir, "interrupted_source_sync.json"),
            syncMutationStore = SecureLocalPlaylistSyncMutationStore(deletions)
        )
        playlists.createPlaylist("Mixed")
        val playlistId = playlists.playlists.value.single().id
        fun songs() = playlists.playlists.value.single().songs
        val targetStore = LocalPlaylistRepositorySourceTargetStore { playlists }
        val gateway = FakeRemoteGateway(
            mutableMapOf(NETEASE_KEY to PlaylistSourceFetchResult.Updated(listOf(netease1, netease2), "n1"))
        )
        val interrupted = manager(targetStore, gateway, syncRepo = syncRepoThatCannotSaveResults())
        assertTrue(runCatching { interrupted.saveConfigAndSync(playlistId, true, listOf(neteaseCandidate)) }.isFailure)
        assertEquals(setOf(1L, 2L), songs().mapTo(HashSet()) { it.id })

        playlists.removeSongsFromPlaylistByIdentity(playlistId, songs().filter { it.id == 1L })
        assertEquals(0, manager(targetStore, gateway).syncPlaylist(playlistId).addedCount)
        assertEquals(listOf(2L), songs().map { it.id })
        assertEquals(0, manager(targetStore, gateway).syncPlaylist(playlistId, forceRefresh = true).addedCount)
        assertEquals(listOf(2L), songs().map { it.id })
    }

    @Test
    fun `unfinished add recorded without a token never claims a song that is in the playlist`() = runTest {
        val targetStore = FakeTargetStore(LocalPlaylist(id = 10L, name = "Mixed", songs = mutableListOf()))
        val gateway = FakeRemoteGateway(mutableMapOf(NETEASE_KEY to PlaylistSourceFetchResult.Updated(emptyList(), "n1")))
        val manager = manager(targetStore, gateway)
        manager.saveConfigAndSync(10L, true, listOf(neteaseCandidate), triggerImmediateSync = false)
        val adding = PlaylistSyncTrackState.ADDING.name
        database.playlistSourceSyncDao().upsertManagedTracks(
            listOf(LocalPlaylistSyncManagedTrackEntity(10L, NETEASE_KEY, netease1.stableKey(), adding))
        )
        targetStore.setSongs(10L, netease1.copy(syncMembershipTokens = listOf(SyncCausalToken("phone", 500L))))

        assertEquals(0, manager.syncPlaylist(10L).removedCount)
        assertEquals(setOf(netease1.stableKey()), targetStore.songKeys(10L))
    }

    @Test
    fun `unlinking with songs leaves songs another source still contains`() = runTest {
        val targetStore = FakeTargetStore(LocalPlaylist(id = 10L, name = "Mixed", songs = mutableListOf()))
        val gateway = FakeRemoteGateway(
            mutableMapOf(
                NETEASE_KEY to PlaylistSourceFetchResult.Updated(listOf(netease1, netease2), "n1"),
                "netease:playlist:51" to PlaylistSourceFetchResult.Updated(listOf(netease2), "m1")
            )
        )
        val manager = manager(targetStore, gateway)
        manager.saveConfigAndSync(10L, true, listOf(neteaseCandidate, neteaseCandidate.copy(remoteId = 51L)))

        assertEquals(1, manager.removeSource(10L, NETEASE_KEY, removeExclusiveSongs = true))
        assertEquals(setOf(netease2.stableKey()), targetStore.songKeys(10L))
    }

    @Test
    fun `song the user removed and added again is theirs from then on`() = runTest {
        val targetStore = FakeTargetStore(LocalPlaylist(id = 10L, name = "Mixed", songs = mutableListOf()))
        val gateway = FakeRemoteGateway(
            mutableMapOf(NETEASE_KEY to PlaylistSourceFetchResult.Updated(listOf(netease1, netease2), "n1"))
        )
        val manager = manager(targetStore, gateway)
        manager.saveConfigAndSync(10L, true, listOf(neteaseCandidate))
        // 两次同步之间移出又手动加回，歌还是同一首，成员标识换了新的
        val synced2 = targetStore.findPlaylist(10L)!!.songs.first { it.stableKey() == netease2.stableKey() }
        val addedAgain = netease1.copy(syncMembershipTokens = listOf(SyncCausalToken("phone", 500L)))
        targetStore.setSongs(10L, addedAgain, synced2)

        gateway.responses[NETEASE_KEY] = PlaylistSourceFetchResult.Updated(emptyList(), "n2")
        val result = manager.syncPlaylist(10L)

        assertEquals(1, result.removedCount)
        assertEquals(setOf(netease1.stableKey()), targetStore.songKeys(10L))
    }

    @Test
    fun `song the user also added on another device is theirs`() = runTest {
        val targetStore = FakeTargetStore(LocalPlaylist(id = 10L, name = "Mixed", songs = mutableListOf()))
        val gateway = FakeRemoteGateway(
            mutableMapOf(NETEASE_KEY to PlaylistSourceFetchResult.Updated(listOf(netease1, netease2), "n1"))
        )
        val manager = manager(targetStore, gateway)
        manager.saveConfigAndSync(10L, true, listOf(neteaseCandidate))
        // 云同步合并后，两台设备各自加进来的标识都留在这首歌上
        val (first, second) = targetStore.findPlaylist(10L)!!.songs
        val merged = first.syncMembershipTokens.orEmpty() + SyncCausalToken("tablet", 3L)
        targetStore.setSongs(10L, first.copy(syncMembershipTokens = merged), second)

        gateway.responses[NETEASE_KEY] = PlaylistSourceFetchResult.Updated(emptyList(), "n2")
        assertEquals(1, manager.syncPlaylist(10L).removedCount)
        assertEquals(setOf(first.stableKey()), targetStore.songKeys(10L))
    }

    @Test
    fun `unlinking with songs leaves a song the user added again`() = runTest {
        val targetStore = FakeTargetStore(LocalPlaylist(id = 10L, name = "Mixed", songs = mutableListOf()))
        val gateway = FakeRemoteGateway(
            mutableMapOf(NETEASE_KEY to PlaylistSourceFetchResult.Updated(listOf(netease1), "n1"))
        )
        val manager = manager(targetStore, gateway)
        manager.saveConfigAndSync(10L, true, listOf(neteaseCandidate))
        targetStore.setSongs(10L, netease1.copy(syncMembershipTokens = listOf(SyncCausalToken("phone", 500L))))

        assertEquals(0, manager.removeSource(10L, NETEASE_KEY, removeExclusiveSongs = true))
        assertEquals(setOf(netease1.stableKey()), targetStore.songKeys(10L))
    }

    @Test
    fun `unlinking with songs changes nothing while local playlists cannot be read`() = runTest {
        val targetStore = FakeTargetStore(LocalPlaylist(id = 10L, name = "Mixed", songs = mutableListOf()))
        val gateway = FakeRemoteGateway(
            mutableMapOf(NETEASE_KEY to PlaylistSourceFetchResult.Updated(listOf(netease1), "n1"))
        )
        val manager = manager(targetStore, gateway)
        manager.saveConfigAndSync(10L, true, listOf(neteaseCandidate))

        targetStore.initialized = { false }
        assertNull(manager.removeSource(10L, NETEASE_KEY, removeExclusiveSongs = true))
        assertEquals(1, syncRepo.getConfig(10L)!!.sources.size)

        targetStore.initialized = { true }
        assertEquals(1, manager.removeSource(10L, NETEASE_KEY, removeExclusiveSongs = true))
        assertTrue(targetStore.songKeys(10L).isEmpty())
    }

    @Test
    fun `syncing says so when the local playlist cannot be read or was deleted meanwhile`() = runTest {
        val targetStore = FakeTargetStore(LocalPlaylist(id = 10L, name = "Mixed", songs = mutableListOf()))
        var deleteDuringFetch = false
        val gateway = FakeRemoteGateway(
            mutableMapOf(NETEASE_KEY to PlaylistSourceFetchResult.Updated(listOf(netease1), "n1")),
            onBeforeFetch = { if (deleteDuringFetch) targetStore.deletePlaylist(10L) }
        )
        val manager = manager(targetStore, gateway)
        manager.saveConfigAndSync(10L, true, listOf(neteaseCandidate), triggerImmediateSync = false)

        targetStore.initialized = { false }
        assertTrue(manager.syncPlaylist(10L).playlistUnavailable)
        assertTrue(manager.saveConfigAndSync(10L, true, listOf(neteaseCandidate))!!.playlistUnavailable)

        targetStore.initialized = { true }
        assertFalse(manager.syncPlaylist(10L).playlistUnavailable)

        deleteDuringFetch = true
        assertTrue(manager.syncPlaylist(10L).playlistUnavailable)
        assertTrue(manager.syncPlaylist(10L).playlistUnavailable)
    }

    @Test
    fun `source linked again during a sync starts over instead of taking the old result`() = runTest {
        val targetStore = FakeTargetStore(LocalPlaylist(id = 10L, name = "Mixed", songs = mutableListOf()))
        val fetchStarted = CompletableDeferred<Unit>()
        val releaseFetch = CompletableDeferred<Unit>()
        var holdFetch = false
        val gateway = FakeRemoteGateway(
            responses = mutableMapOf(NETEASE_KEY to PlaylistSourceFetchResult.Updated(listOf(netease1), "n1")),
            onBeforeFetch = {
                if (holdFetch) {
                    fetchStarted.complete(Unit)
                    releaseFetch.await()
                }
            }
        )
        val manager = manager(targetStore, gateway)
        manager.saveConfigAndSync(10L, true, listOf(neteaseCandidate))
        targetStore.setSongs(10L)

        holdFetch = true
        gateway.responses[NETEASE_KEY] = PlaylistSourceFetchResult.Unchanged("n1")
        val oldSync = async { manager.syncPlaylist(10L) }
        fetchStarted.await()
        manager.removeSource(10L, NETEASE_KEY, removeExclusiveSongs = false)
        manager.saveConfigAndSync(10L, true, listOf(neteaseCandidate), triggerImmediateSync = false)
        releaseFetch.complete(Unit)
        oldSync.await()

        // 旧签名没有写到新绑定上，下一次同步会完整拉取，把歌加回来
        assertNull(syncRepo.getConfig(10L)!!.sources.single().lastSnapshotSignature)
        gateway.responses[NETEASE_KEY] = PlaylistSourceFetchResult.Updated(listOf(netease1), "n1")
        assertEquals(1, manager.syncPlaylist(10L).addedCount)
    }

    @Test
    fun `saving an old selection does not link a source that was unlinked meanwhile`() = runTest {
        val targetStore = FakeTargetStore(LocalPlaylist(id = 10L, name = "Mixed", songs = mutableListOf()))
        val manager = manager(targetStore, FakeRemoteGateway(mutableMapOf()))
        val second = neteaseCandidate.copy(remoteId = 51L)
        val third = neteaseCandidate.copy(remoteId = 52L)
        manager.saveConfigAndSync(10L, true, listOf(neteaseCandidate, second), triggerImmediateSync = false)
        val shown = syncRepo.getConfig(10L)!!.sources.mapTo(HashSet()) { it.sourceKey }

        manager.removeSource(10L, NETEASE_KEY, removeExclusiveSongs = false)
        manager.saveConfigAndSync(
            playlistId = 10L,
            autoSyncEnabled = true,
            candidates = listOf(neteaseCandidate, second, third),
            shownSourceKeys = shown,
            triggerImmediateSync = false
        )

        assertEquals(listOf(second, third).map { it.sourceKey }, syncRepo.getConfig(10L)!!.sources.map { it.sourceKey })
    }

    @Test
    fun `saving an old selection keeps a source that was linked meanwhile`() = runTest {
        val targetStore = FakeTargetStore(LocalPlaylist(id = 10L, name = "Mixed", songs = mutableListOf()))
        val manager = manager(targetStore, FakeRemoteGateway(mutableMapOf()))
        val second = neteaseCandidate.copy(remoteId = 51L)
        val third = neteaseCandidate.copy(remoteId = 52L)
        manager.saveConfigAndSync(10L, true, listOf(neteaseCandidate, second), triggerImmediateSync = false)

        // 打开面板时只看到第一个来源，这次取消了它，另选了第三个
        manager.saveConfigAndSync(
            playlistId = 10L,
            autoSyncEnabled = true,
            candidates = listOf(third),
            shownSourceKeys = setOf(NETEASE_KEY),
            triggerImmediateSync = false
        )
        assertEquals(listOf(third, second).map { it.sourceKey }, syncRepo.getConfig(10L)!!.sources.map { it.sourceKey })

        manager.saveConfigAndSync(10L, true, emptyList(), setOf(third.sourceKey), triggerImmediateSync = false)
        assertEquals(listOf(second.sourceKey), syncRepo.getConfig(10L)!!.sources.map { it.sourceKey })
    }

    private val neteaseCandidate =
        PlaylistSyncSourceCandidate(PlaylistSyncSourceType.NETEASE_PLAYLIST, 50L, displayName = "NetEase")

    /** 歌已经写进歌单，对应的同步记录却没存上 */
    private fun syncRepoThatCannotSaveResults(): PlaylistSourceSyncRepository {
        val dao = database.playlistSourceSyncDao()
        return PlaylistSourceSyncRepository(
            object : PlaylistSourceSyncDao by dao {
                override suspend fun commitSyncState(
                    config: LocalPlaylistSyncConfigEntity,
                    updatedSources: List<LocalPlaylistSyncSourceEntity>,
                    managedTracksBySource: Map<String, List<LocalPlaylistSyncManagedTrackEntity>>
                ): Unit = throw SQLiteException("disk I/O error")
            }
        )
    }

    private fun manager(
        targetStore: PlaylistSourceTargetStore,
        gateway: FakeRemoteGateway,
        scheduler: FakeScheduler = FakeScheduler(),
        syncRepo: PlaylistSourceSyncRepository = this.syncRepo,
        clock: () -> Long = System::currentTimeMillis
    ) = PlaylistSourceSyncManager(
        scope = CoroutineScope(SupervisorJob()),
        syncRepo = syncRepo,
        targetStore = targetStore,
        remoteGateway = gateway,
        scheduler = scheduler,
        clock = clock
    )

    /** 核对时的回答，只说有哪些歌 */
    private fun named(vararg songs: SongItem, complete: Boolean = true): PlaylistSourceFetchResult =
        PlaylistSourceFetchResult.Updated(emptyList(), "", unavailableSongs = songs.toList(), complete = complete)

    private fun song(id: Long, album: String, channel: String): SongItem = SongItem(
        id = id,
        name = "Song $id",
        artist = "Artist",
        album = album,
        albumId = id,
        durationMs = 180_000L,
        coverUrl = null,
        channelId = channel,
        audioId = id.toString()
    )

    private class FakeRemoteGateway(
        val responses: MutableMap<String, PlaylistSourceFetchResult>,
        private val onBeforeFetch: (suspend (PlaylistSyncSource) -> Unit)? = null
    ) : PlaylistSourceRemoteGateway {
        val fetchCount = mutableMapOf<String, Int>()
        val forcedFetches = mutableListOf<Boolean>()
        var signedIn = true
        var checks = 0

        /** 删歌之前再问一次时的回答，默认和刚拉到的一样 */
        var members: (sourceKey: String) -> PlaylistSourceFetchResult = { key -> responses.getValue(key) }

        override fun hasLogin(type: PlaylistSyncSourceType): Boolean = signedIn
        override suspend fun listMembers(source: PlaylistSyncSource): PlaylistSourceFetchResult {
            checks += 1
            return members(source.sourceKey)
        }

        override suspend fun fetchSource(
            source: PlaylistSyncSource,
            forceRefresh: Boolean
        ): PlaylistSourceFetchResult {
            onBeforeFetch?.invoke(source)
            forcedFetches += forceRefresh
            fetchCount[source.sourceKey] = (fetchCount[source.sourceKey] ?: 0) + 1
            return responses[source.sourceKey]
                ?: PlaylistSourceFetchResult.Failed(PlaylistSyncSourceStatus.NOT_FOUND, "missing")
        }

        override suspend fun loadCandidates(type: PlaylistSyncSourceType): List<PlaylistSyncSourceCandidate> = emptyList()
    }

    private class FakeScheduler : PlaylistSourceSyncScheduler {
        private val scheduled = MutableStateFlow<Boolean?>(null)
        var lastScheduled: Boolean?
            get() = scheduled.value
            set(value) {
                scheduled.value = value
            }

        override fun updatePeriodicSchedule(enabled: Boolean) {
            lastScheduled = enabled
        }

        suspend fun awaitScheduled(enabled: Boolean) = withContext(Dispatchers.IO) {
            withTimeout(10_000L) { scheduled.first { it == enabled } }
        }
    }

    private companion object {
        const val NETEASE_KEY = "netease:playlist:50"
    }
}
