package moe.ouom.neriplayer.data.local.playlist.sourcesync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.SongSourceTags
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSource
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceCandidate
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceStatus
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceType
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceFetchResult
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

        // 首次同步强制拉取，各自拉取建立托管集合后，下一轮不强制时复用单轮缓存
        manager.syncAllAutoEnabled(reason = "initial", forceRefresh = true)
        gateway.fetchCount.clear()

        manager.syncAllAutoEnabled(reason = "periodic", forceRefresh = false, cooldownMs = 0L)
        assertEquals(1, gateway.fetchCount["bili:fav:60"])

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

    private class FakeTargetStore(vararg initial: LocalPlaylist) : PlaylistSourceTargetStore {
        private val map = initial.associateBy { it.id }.toMutableMap()

        override suspend fun awaitInitialized(): Boolean = true
        override fun findPlaylist(playlistId: Long): LocalPlaylist? = map[playlistId]
        override fun allPlaylistIds(): Set<Long> = map.keys.toSet()

        override suspend fun <T> commitSyncedPlaylistUpdate(
            playlistId: Long,
            block: suspend (
                currentPlaylist: LocalPlaylist?,
                applySongs: suspend (songsToAdd: List<SongItem>, songsToRemove: List<SongItem>) -> Pair<Int, Int>
            ) -> T
        ): T = block(map[playlistId]) { songsToAdd, songsToRemove ->
            val playlist = map[playlistId] ?: return@block 0 to 0
            val removeKeys = songsToRemove.mapTo(HashSet()) { it.stableKey() }
            val kept = playlist.songs.filterNot { it.stableKey() in removeKeys }
            val removed = playlist.songs.size - kept.size
            val existingKeys = kept.mapTo(HashSet()) { it.stableKey() }
            val added = songsToAdd.filter { it.stableKey() !in existingKeys }
            map[playlistId] = playlist.copy(songs = (added + kept).toMutableList())
            added.size to removed
        }
    }

    private class FakeRemoteGateway(
        val responses: MutableMap<String, PlaylistSourceFetchResult>,
        private val onBeforeFetch: (suspend (PlaylistSyncSource) -> Unit)? = null
    ) : PlaylistSourceRemoteGateway {
        val fetchCount = mutableMapOf<String, Int>()
        override fun hasLogin(type: PlaylistSyncSourceType): Boolean = true
        override suspend fun fetchSource(
            source: PlaylistSyncSource,
            forceRefresh: Boolean,
            existingSongs: List<SongItem>
        ): PlaylistSourceFetchResult {
            onBeforeFetch?.invoke(source)
            fetchCount[source.sourceKey] = (fetchCount[source.sourceKey] ?: 0) + 1
            return responses[source.sourceKey]
                ?: PlaylistSourceFetchResult.Failed(PlaylistSyncSourceStatus.NOT_FOUND, "missing")
        }

        override suspend fun loadCandidates(type: PlaylistSyncSourceType): List<PlaylistSyncSourceCandidate> = emptyList()
    }

    private class FakeScheduler : PlaylistSourceSyncScheduler {
        var lastScheduled: Boolean? = null
        override fun updatePeriodicSchedule(enabled: Boolean) {
            lastScheduled = enabled
        }
    }
}
