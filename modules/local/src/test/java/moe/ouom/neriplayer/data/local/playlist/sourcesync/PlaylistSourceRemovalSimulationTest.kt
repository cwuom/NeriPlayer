package moe.ouom.neriplayer.data.local.playlist.sourcesync

import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.SongSourceTags
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceCandidate
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceType
import moe.ouom.neriplayer.data.sync.model.SyncCausalToken
import moe.ouom.neriplayer.platform.bilibili.favorite.toCanonicalBiliSongItem
import moe.ouom.neriplayer.ui.viewmodel.playlist.BiliVideoItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 一张歌单绑着两个网易云歌单和一个 B 站收藏夹，平台的回答随机出错，内容、本地歌单也一直在变
 *
 * 判断“给全了没有”的条件再改，都要在这里站得住：
 * 1. 仍在来源里的歌从不被删
 * 2. 用户自己加的歌从不被删
 * 3. 平台恢复正常后，真正移出的歌会被删，来源里的歌也都在
 */
class PlaylistSourceRemovalSimulationTest {
    @Test
    fun `only songs that really left every source are removed, however the platforms answer`() {
        val removed = (1..SEEDS).sumOf { seed -> SourceSyncSimulation(seed).run() }
        assertTrue("only $removed songs were ever removed, which proves little", removed > SEEDS * ROUNDS / 4)
    }

    companion object {
        const val SEEDS = 4
        const val ROUNDS = 700
    }
}

private const val PLAYLIST = 10L
private const val RECOVERY_EVERY = 20
private const val HOUR_MS = 60L * 60L * 1000L
private const val COLLECTION_ID = 9_000L

/** 一个来源，[seen] 是同步见过、之后一直没离开过来源的歌 */
private class SimulatedSource(
    val candidate: PlaylistSyncSourceCandidate,
    val keysBefore: () -> Set<String>,
    val keysAfter: () -> Set<String>,
    val playableKeys: () -> Set<String>
) {
    var seen: Set<String> = emptySet()
}

private class SourceSyncSimulation(private val seed: Int) {
    private val random = Random(seed)
    private val plan = FaultPlan(seed)
    private val bili = SimulatedBilibili(plan)
    private val netease = SimulatedNetease(plan)
    private val targetStore = FakeTargetStore(LocalPlaylist(id = PLAYLIST, name = "Mixed", songs = mutableListOf()))
    private val syncRepo = PlaylistSourceSyncRepository(InMemorySourceSyncDao())
    private val sources = listOf(neteaseSource(50L), neteaseSource(51L), biliSource())

    @Volatile
    private var now = 1_800_000_000_000L
    private val manager = PlaylistSourceSyncManager(
        scope = CoroutineScope(SupervisorJob()),
        syncRepo = syncRepo,
        targetStore = targetStore,
        remoteGateway = DefaultPlaylistSourceRemoteGateway(netease.fetcher { now }, bili.fetcher { now }),
        scheduler = object : PlaylistSourceSyncScheduler {
            override fun updatePeriodicSchedule(enabled: Boolean) = Unit
        },
        clock = { now }
    )

    private val ownedByUser = HashSet<String>()
    private val removedByUser = HashSet<String>()
    private var userTokens = 0L

    /** 返回一共删了几首 */
    fun run(): Int = runBlocking {
        manager.saveConfigAndSync(PLAYLIST, autoSyncEnabled = true, candidates = sources.map { it.candidate }, triggerImmediateSync = false)
        var removed = 0
        repeat(PlaylistSourceRemovalSimulationTest.ROUNDS) { round ->
            plan.round = round
            plan.healthy = round % RECOVERY_EVERY == RECOVERY_EVERY - 1
            now += if (plan.healthy) 7 * HOUR_MS else random.nextLong(HOUR_MS / 6, 3 * HOUR_MS)
            changePlatforms()
            if (!plan.healthy) actAsUser()
            removed += syncOnce("seed=$seed round=$round")
        }
        bili.close()
        removed
    }

    private suspend fun syncOnce(where: String): Int {
        val before = targetStore.songKeys(PLAYLIST)
        manager.syncPlaylist(PLAYLIST, forceRefresh = !plan.healthy && random.nextInt(4) == 0)
        val left = targetStore.songKeys(PLAYLIST)
        val gone = before - left

        val stillThere = sources.flatMap { source -> source.seen intersect source.keysBefore() intersect source.keysAfter() }
        assertEquals("$where: still in a source", emptySet<String>(), gone intersect stillThere.toSet())
        assertEquals("$where: added by the user", emptySet<String>(), gone intersect ownedByUser)
        if (plan.healthy) {
            val expected = sources.flatMap { it.keysAfter() }.toSet()
            assertEquals("$where: left every source", emptySet<String>(), left - ownedByUser - expected)
            val playable = sources.flatMap { it.playableKeys() }.toSet()
            assertEquals("$where: not added", emptySet<String>(), playable - left - removedByUser)
        }

        val recorded = syncRepo.getTrackKeysBySource(PLAYLIST)
        sources.forEach { source ->
            source.seen = (source.seen + recorded[source.candidate.sourceKey].orEmpty()) intersect source.keysAfter()
        }
        return gone.size
    }

    /** 变动可能落在同步之前、两次请求之间，或者翻到一半的时候 */
    private fun changePlatforms() {
        netease.startRound()
        netease.playlists.values.forEach { it.change(positions = listOf(0, 2), ::editSongs) }
        val requests = listOf(2, 3, SimulatedBilibili.PAGES_LIMIT, SimulatedBilibili.PAGES_LIMIT + 2)
        val middle = (1..2).flatMap { read -> requests.map { SimulatedBilibili.positionOfPage(read, it) } }
        bili.folder.change(positions = middle + 0, ::editFolder)
        if (random.nextInt(5) == 0) bili.archives = List(8) { random.nextLong(1_001, 1_081) }.distinct()
        bili.startRound(shortened = !plan.healthy && random.nextInt(10) == 0)
    }

    private fun <T> SimulatedContent<T>.change(positions: List<Int>, edit: (List<T>) -> List<T>) {
        before = after
        if (plan.healthy || random.nextInt(3) == 0) return
        after = edit(before)
        changesAt = positions.random(random)
    }

    private fun <T> keepMost(items: List<T>): List<T> = when (random.nextInt(40)) {
        0 -> emptyList()
        1 -> items.filter { random.nextBoolean() }
        else -> items.filter { random.nextInt(25) != 0 }
    }

    private fun editSongs(songs: List<Long>): List<Long> {
        val edited = (List(random.nextInt(4)) { random.nextLong(1, 61) } + keepMost(songs)).distinct().take(40)
        // 剩下的全都下架时一首详情也拿不到，和接口出错分不清，本来就不删
        return if (edited.isNotEmpty() && edited.all(::isDelisted)) edited + 1L else edited
    }

    private fun editFolder(entries: List<BiliEntry>): List<BiliEntry> {
        val kept = keepMost(entries).map { entry ->
            if (entry.look == BiliLook.COLLECTION || random.nextInt(20) != 0) entry
            else entry.copy(look = listOf(BiliLook.PLAYABLE, BiliLook.MARKED_INVALID, BiliLook.HIDDEN).random(random))
        }
        val collection = listOf(BiliEntry(COLLECTION_ID, BiliLook.COLLECTION)).filter { random.nextInt(10) == 0 }
        return (List(random.nextInt(7)) { BiliEntry(random.nextLong(1_001, 1_081)) } + collection + kept).distinctBy { it.id }.take(55)
    }

    private fun actAsUser() {
        val songs = targetStore.findPlaylist(PLAYLIST)?.songs.orEmpty().toMutableList()
        if (songs.isNotEmpty() && random.nextInt(3) == 0) {
            val key = songs.removeAt(random.nextInt(songs.size)).stableKey()
            ownedByUser -= key
            removedByUser += key
        }
        val wanted = if (random.nextBoolean()) neteaseSong(random.nextLong(1, 61)) else biliSong(random.nextLong(1_001, 1_081))
        if (random.nextInt(6) == 0 && songs.none { it.stableKey() == wanted.stableKey() }) {
            songs += wanted.copy(syncMembershipTokens = listOf(SyncCausalToken("user", ++userTokens)))
            ownedByUser += wanted.stableKey()
        }
        targetStore.setSongs(PLAYLIST, *songs.toTypedArray())
    }

    private fun neteaseSource(id: Long): SimulatedSource {
        val content = netease.playlists.getOrPut(id) { SimulatedContent(emptyList()) }
        return SimulatedSource(
            candidate = PlaylistSyncSourceCandidate(PlaylistSyncSourceType.NETEASE_PLAYLIST, id, displayName = "NetEase $id"),
            keysBefore = { content.before.mapTo(HashSet(), ::neteaseKey) },
            keysAfter = { content.after.mapTo(HashSet(), ::neteaseKey) },
            playableKeys = { content.after.filterNot(::isDelisted).mapTo(HashSet(), ::neteaseKey) }
        )
    }

    private fun biliSource() = SimulatedSource(
        candidate = PlaylistSyncSourceCandidate(PlaylistSyncSourceType.BILIBILI_FAVORITE_FOLDER, SimulatedBilibili.FOLDER, displayName = "Bili"),
        keysBefore = { bili.folder.before.videoKeys() },
        keysAfter = { bili.folder.after.videoKeys() },
        playableKeys = {
            val broken = bili.folder.after.filter { it.look == BiliLook.MARKED_INVALID || it.look == BiliLook.HIDDEN }
            bili.folder.after.videoKeys() - broken.videoKeys()
        }
    )

    private fun List<BiliEntry>.videoKeys(): Set<String> =
        flatMap { if (it.look == BiliLook.COLLECTION) bili.archives else listOf(it.id) }.mapTo(HashSet(), ::biliKey)
}

private fun neteaseSong(id: Long) = SongItem(
    id = id, name = "Song $id", artist = "", album = SongSourceTags.NETEASE, albumId = 0L, durationMs = 1_000L, coverUrl = null,
    channelId = "netease", audioId = id.toString()
)

private fun biliSong(id: Long): SongItem = BiliVideoItem(
    id = id, bvid = "BV$id", title = "Video $id", uploader = "UP", coverUrl = "", durationSec = 200
).toCanonicalBiliSongItem()

private val songKeys = HashMap<Long, String>()

private fun neteaseKey(id: Long): String = songKeys.getOrPut(id) { neteaseSong(id).stableKey() }

private fun biliKey(id: Long): String = songKeys.getOrPut(id) { biliSong(id).stableKey() }
