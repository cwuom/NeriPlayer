package moe.ouom.neriplayer.data.local.playlist.sourcesync

import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.SongSourceTags
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceFetchResult
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSource
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceCandidate
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceType
import moe.ouom.neriplayer.data.sync.model.SyncCausalToken
import moe.ouom.neriplayer.platform.bilibili.favorite.toCanonicalBiliSongItem
import moe.ouom.neriplayer.ui.viewmodel.playlist.BiliVideoItem

private const val RECOVERY_EVERY = 20
private const val HOUR_MS = 60L * 60L * 1000L
private const val FIXED_FAULT_ROUNDS = 8

/** 有几个也单独收藏在收藏夹里；还在合集里的视频不会失效 */
private val COLLECTION_VIDEOS = 1_061L..1_160L

/** 现在里面有的歌，[playable] 是能加进歌单的那些，[steady] 是这一轮里从头到尾都在的 */
private class SimulatedSource(
    val candidate: PlaylistSyncSourceCandidate,
    val keys: () -> Set<String>,
    val steady: () -> Set<String>,
    val playable: () -> Set<String>
) {
    val key: String get() = candidate.sourceKey
}

/** 一张本地歌单，[possible] 是每个来源里还可能有的歌，没证明不在就一直算有 */
private class SimulatedPlaylist(val id: Long, val sources: List<SimulatedSource>) {
    val ownedByUser = HashSet<String>()
    val removedByUser = HashSet<String>()
    val possible = sources.associateTo(HashMap()) { it.key to emptySet<String>() }
}

/** 任何时候都要站得住的几条，和 [PlaylistSourceRemovalSimulationTest] 里写的一一对应 */
internal enum class SyncRule { REMOVALS_ARE_PROVEN, USER_SONGS_STAY, NAMED_SONGS_ARE_ADDED, REFUSALS_END_THE_ROUND, CATCHES_UP }

internal class BrokenRule(val rule: SyncRule, val details: String)

/** [trusting] 时平台说什么都当真，核对也总是点头，用来看少了那些判断会怎样 */
internal class SourceSyncSimulation(private val seed: Int, private val trusting: Boolean = false) {
    private val random = Random(seed)
    private val log = AnswerLog()
    private val plan = FaultPlan(seed)
    private val bili = SimulatedBilibili(plan, log)
    private val netease = SimulatedNetease(plan, log)
    private val playlists = listOf(
        SimulatedPlaylist(10L, listOf(neteaseSource(50L), neteaseSource(51L), biliSource(60L))),
        SimulatedPlaylist(20L, listOf(biliSource(60L), biliSource(61L), neteaseSource(50L)))
    )
    private val targetStore = FakeTargetStore(*playlists.map { LocalPlaylist(id = it.id, name = "Mix", songs = mutableListOf()) }.toTypedArray())

    @Volatile
    private var now = 1_800_000_000_000L
    private val manager = PlaylistSourceSyncManager(
        scope = CoroutineScope(SupervisorJob()),
        syncRepo = PlaylistSourceSyncRepository(InMemorySourceSyncDao()),
        targetStore = targetStore,
        remoteGateway = WatchedGateway(DefaultPlaylistSourceRemoteGateway(netease.fetcher { now }, bili.fetcher { now })),
        scheduler = object : PlaylistSourceSyncScheduler {
            override fun updatePeriodicSchedule(enabled: Boolean) = Unit
        },
        clock = { now }
    )

    private var userTokens = 0L
    private var where = ""

    @Volatile
    private var expectsAdditions = true
    val violations = ArrayList<BrokenRule>()
    var removed = 0
        private set

    /** 删掉的歌里，有来源其实一直都有的；歌换了来源、新的那个还没读到时也算，读到就会加回来 */
    var lost = 0
        private set
    val damages: Int get() = plan.damages.get()
    val refusals: Int get() = plan.refusals.get()

    /** 记下每遍读取从哪里开始，回答本身不动 */
    private inner class WatchedGateway(private val real: PlaylistSourceRemoteGateway) : PlaylistSourceRemoteGateway by real {
        private val lastRead = HashMap<String, PlaylistSourceFetchResult>()

        override suspend fun fetchSource(source: PlaylistSyncSource, forceRefresh: Boolean): PlaylistSourceFetchResult {
            log.startReading(source.sourceKey)
            val result = real.fetchSource(source, forceRefresh)
            log.finishReading(source.sourceKey, result)
            lastRead[source.sourceKey] = result
            return if (trusting && result is PlaylistSourceFetchResult.Updated) result.copy(complete = true) else result
        }

        override suspend fun listMembers(source: PlaylistSyncSource): PlaylistSourceFetchResult {
            val read = lastRead[source.sourceKey]
            return if (trusting && read is PlaylistSourceFetchResult.Updated) read.copy(complete = true) else real.listMembers(source)
        }
    }

    fun summary(): String =
        "seed=$seed damages=$damages refusals=$refusals removed=$removed still in a source=$lost violations=${violations.size}"

    fun run(rounds: Int) = simulate {
        repeat(rounds) { round ->
            val healthy = round % RECOVERY_EVERY == RECOVERY_EVERY - 1
            plan.trouble = if (healthy) FaultPlan.HEALTHY else FaultPlan.Trouble(damaged = 25, refused = 6)
            now += if (healthy) 7 * HOUR_MS else random.nextLong(HOUR_MS / 3, 3 * HOUR_MS)
            startRound("seed=$seed round=$round")
            changePlatforms(settled = healthy)
            if (!healthy) playlists.forEach(::actAsUser)
            expectsAdditions = healthy || random.nextInt(8) != 0
            if (expectsAdditions) manager.syncAllAutoEnabled("test", forceRefresh = !healthy && random.nextInt(4) == 0) else manager.runPeriodicSync(isRetry = true)
            finishRound()
            if (healthy) playlists.forEach(::compareWithSources)
        }
    }

    /** 固定坏在一个来源上，别的来源不受影响；这个来源自己给得出来的歌也照样要加 */
    fun runWithFixedFault() = simulate {
        val faulty = playlists.flatMap { it.sources }.random(random).key
        plan.fixed = fixedFaults(faulty)
        repeat(FIXED_FAULT_ROUNDS) { round ->
            now += 7 * HOUR_MS
            startRound("fixed=$seed round=$round")
            // 最后几轮内容不再变，轮得到每个来源
            changePlatforms(settled = round >= FIXED_FAULT_ROUNDS / 2)
            manager.syncAllAutoEnabled("test", forceRefresh = random.nextBoolean())
            finishRound()
        }
        playlists.forEach { playlist ->
            val expected = playlist.sources.filter { it.key != faulty }.flatMapTo(HashSet()) { it.playable() }
            report(SyncRule.NAMED_SONGS_ARE_ADDED, "never added while $faulty fails: ${plan.fixed}", expected - targetStore.songKeys(playlist.id))
        }
    }

    private fun simulate(rounds: suspend () -> Unit) = runBlocking {
        targetStore.onCommitted = ::checkCommitted
        playlists.forEach { playlist ->
            manager.saveConfigAndSync(playlist.id, autoSyncEnabled = true, candidates = playlist.sources.map { it.candidate }, triggerImmediateSync = false)
        }
        rounds()
        bili.close()
    }

    private fun startRound(name: String) {
        where = name
        plan.round++
        log.startRound()
    }

    private fun finishRound() = log.askedAfterRefusal().forEach { violations += BrokenRule(SyncRule.REFUSALS_END_THE_ROUND, "$where: $it") }

    private fun checkCommitted(playlistId: Long, gone: Set<String>) {
        val playlist = playlists.first { it.id == playlistId }
        removed += gone.size
        lost += (gone intersect playlist.sources.flatMapTo(HashSet()) { it.steady() }).size
        val present = targetStore.songKeys(playlistId)
        playlist.sources.forEach { source ->
            val evidence = log.evidenceOf(source.asRemote()) ?: return@forEach
            val before = playlist.possible.getValue(source.key)
            playlist.possible[source.key] = if (evidence.doubt == null) evidence.mentioned else before + evidence.mentioned
            if (expectsAdditions) report(SyncRule.NAMED_SONGS_ARE_ADDED, "${source.key} named but not added (${evidence.trail})", evidence.playable - present - playlist.removedByUser)
        }
        playlist.sources.forEach { source ->
            val reason = log.evidenceOf(source.asRemote()).let { if (it == null) "not read" else it.doubt ?: "mentioned" }
            report(SyncRule.REMOVALS_ARE_PROVEN, "$playlistId removed but may still be in ${source.key} ($reason)", gone intersect playlist.possible.getValue(source.key))
        }
        report(SyncRule.USER_SONGS_STAY, "$playlistId removed but added by the user", gone intersect playlist.ownedByUser)
    }

    private fun compareWithSources(playlist: SimulatedPlaylist) {
        val present = targetStore.songKeys(playlist.id)
        val inSources = playlist.sources.flatMapTo(HashSet()) { it.keys() }
        report(SyncRule.CATCHES_UP, "${playlist.id} left every source but was kept", present - playlist.ownedByUser - inSources)
        report(SyncRule.CATCHES_UP, "${playlist.id} in a source but missing", playlist.sources.flatMapTo(HashSet()) { it.playable() } - present - playlist.removedByUser)
        playlist.sources.forEach { playlist.possible[it.key] = it.keys() }
        // 离开过所有来源的歌再出现就是新歌，要重新加进来
        playlist.removedByUser.retainAll(inSources)
    }

    private fun report(rule: SyncRule, problem: String, songs: Set<String>) {
        if (songs.isNotEmpty()) violations += BrokenRule(rule, "$where: $problem: ${songs.sorted().take(3)}")
    }

    /** 变动可能落在同步之前、两遍之间，或者翻到一半的时候 */
    private fun changePlatforms(settled: Boolean) {
        val positions = listOf(0, 2, 3, POSITIONS_PER_PHASE, POSITIONS_PER_PHASE + 1, POSITIONS_PER_PHASE + 3)
        netease.playlists.values.forEach { it.change(settled, positions, ::editSongs) }
        bili.folders.values.forEach { it.change(settled, positions, ::editFolder) }
        bili.seasons.values.forEach { it.change(settled || random.nextInt(3) != 0, listOf(0, POSITIONS_PER_PHASE), ::editSeason) }
    }

    private fun <T> SimulatedContent<T>.change(settled: Boolean, positions: List<Int>, edit: (List<T>) -> List<T>) {
        before = after
        if (settled || random.nextInt(3) == 0) return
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
            if (entry.look == BiliLook.COLLECTION || entry.id in COLLECTION_VIDEOS || random.nextInt(20) != 0) entry
            else entry.copy(look = listOf(BiliLook.PLAYABLE, BiliLook.MARKED_INVALID, BiliLook.HIDDEN).random(random))
        }
        val collections = bili.seasons.keys.filter { random.nextInt(12) == 0 }.map { BiliEntry(it, BiliLook.COLLECTION) }
        val added = List(random.nextInt(7)) { BiliEntry(random.nextLong(1_001, 1_081)) }
        return (added + collections + kept).distinctBy { it.id }.take(55)
    }

    private fun editSeason(videos: List<Long>): List<Long> =
        (videos.filter { random.nextInt(25) != 0 } + List(random.nextInt(9)) { COLLECTION_VIDEOS.random(random) }).distinct().take(70).ifEmpty { listOf(COLLECTION_VIDEOS.first) }

    private fun actAsUser(playlist: SimulatedPlaylist) {
        val songs = targetStore.findPlaylist(playlist.id)?.songs.orEmpty().toMutableList()
        if (songs.isNotEmpty() && random.nextInt(4) == 0) {
            val key = songs.removeAt(random.nextInt(songs.size)).stableKey()
            playlist.ownedByUser -= key
            playlist.removedByUser += key
        }
        val wanted = if (random.nextBoolean()) neteaseSong(random.nextLong(1, 61)) else biliSong(random.nextLong(1_001, 1_081))
        if (random.nextInt(6) == 0 && songs.none { it.stableKey() == wanted.stableKey() }) {
            songs += wanted.copy(syncMembershipTokens = listOf(SyncCausalToken("user", ++userTokens)))
            playlist.ownedByUser += wanted.stableKey()
        }
        targetStore.setSongs(playlist.id, *songs.toTypedArray())
    }

    /** 一个请求每次都改坏同一处；大多数时候同一个来源还有一个请求每次都被拒绝，其中一半就是紧跟着的那个 */
    private fun fixedFaults(sourceKey: String): List<FaultPlan.Fixed> {
        val id = sourceKey.substringAfterLast(':')
        val netease = sourceKey.startsWith("netease")
        val requests = if (netease) listOf("PLAYLIST $id 1", "SONGS 0 1") else {
            (1..4).map { "FOLDER_PAGE $id $it" } + "FOLDER_IDS $id 1" + bili.seasons.keys.flatMap { listOf("SEASON_PAGE $it 1", "SEASON_PAGE $it 2") }
        }
        val damaged = random.nextInt(requests.size)
        val refused = if (random.nextBoolean()) damaged + 1 else random.nextInt(requests.size)
        val refusal = (if (netease) SimulatedNetease.REFUSALS else SimulatedBilibili.REFUSALS).random(random)
        return listOf(FaultPlan.Fixed("${requests[damaged]} in $sourceKey", refusal = null)) +
            listOfNotNull(requests.getOrNull(refused)).filter { refused != damaged }.map { FaultPlan.Fixed("$it in $sourceKey", refusal) }
    }

    private fun SimulatedSource.asRemote() = PlaylistSyncSource(
        playlistId = 0L, sourceKey = key, sourceType = candidate.sourceType, remoteId = candidate.remoteId, displayName = ""
    )

    private fun neteaseSource(id: Long): SimulatedSource {
        val content = netease.playlists.getValue(id)
        return SimulatedSource(
            candidate = PlaylistSyncSourceCandidate(PlaylistSyncSourceType.NETEASE_PLAYLIST, id, displayName = "NetEase $id"),
            keys = { content.after.mapTo(HashSet(), ::neteaseKey) },
            steady = { (content.before intersect content.after.toSet()).mapTo(HashSet(), ::neteaseKey) },
            playable = { content.after.filterNot(::isDelisted).mapTo(HashSet(), ::neteaseKey) }
        )
    }

    private fun biliSource(id: Long): SimulatedSource {
        val content = bili.folders.getValue(id)
        return SimulatedSource(
            candidate = PlaylistSyncSourceCandidate(PlaylistSyncSourceType.BILIBILI_FAVORITE_FOLDER, id, displayName = "Bili $id"),
            keys = { content.after.videoKeys { after } },
            steady = { content.before.videoKeys { before } intersect content.after.videoKeys { after } },
            playable = { content.after.filter { it.look == BiliLook.PLAYABLE || it.look == BiliLook.COLLECTION }.videoKeys { after } }
        )
    }

    private fun List<BiliEntry>.videoKeys(videos: SimulatedContent<Long>.() -> List<Long>): Set<String> =
        flatMap { if (it.look == BiliLook.COLLECTION) bili.seasons.getValue(it.id).videos() else listOf(it.id) }.mapTo(HashSet(), ::biliKey)
}

private fun neteaseSong(id: Long) = SongItem(
    id = id, name = "Song $id", artist = "", album = SongSourceTags.NETEASE, albumId = 0L, durationMs = 1_000L, coverUrl = null,
    channelId = "netease", audioId = id.toString()
)

private fun biliSong(id: Long): SongItem = BiliVideoItem(
    id = id, bvid = "BV$id", title = "Video $id", uploader = "UP", coverUrl = "", durationSec = 200
).toCanonicalBiliSongItem()

private val neteaseKeys = ConcurrentHashMap<Long, String>()
private val biliKeys = ConcurrentHashMap<Long, String>()

internal fun neteaseKey(id: Long): String = neteaseKeys.getOrPut(id) { neteaseSong(id).stableKey() }

internal fun biliKey(id: Long): String = biliKeys.getOrPut(id) { biliSong(id).stableKey() }
