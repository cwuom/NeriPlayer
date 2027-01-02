package moe.ouom.neriplayer.kmp.app

import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import moe.ouom.neriplayer.data.roaming.RoamingCatalog
import moe.ouom.neriplayer.data.roaming.RoamingChoice
import moe.ouom.neriplayer.data.roaming.RoamingFeeling
import moe.ouom.neriplayer.data.roaming.RoamingKind
import moe.ouom.neriplayer.data.roaming.RoamingScene
import moe.ouom.neriplayer.kmp.library.NamedSongs
import moe.ouom.neriplayer.kmp.library.RoamingLibrary
import moe.ouom.neriplayer.kmp.library.RoamingSource
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.LenientJson
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.guarded
import moe.ouom.neriplayer.kmp.netease.runCatchingApi
import moe.ouom.neriplayer.kmp.playback.PlayerController
import moe.ouom.neriplayer.kmp.playback.Subscription

/**
 * 一次本地漫游的选择，哪一项为空就是不限。都是存盘用的名字，不认得的当作没选。
 *
 * @property feeling 见 [LocalRoaming.feelings]
 * @property scene 见 [LocalRoaming.scenes]
 * @property kinds 符合其中任意一种就算
 * @property sources 从哪些歌单里漫游，空着是所有分析过的歌
 */
@Serializable
data class RoamingPick(val feeling: String? = null, val scene: String? = null, val kinds: Set<String> = emptySet(), val sources: Set<String> = emptySet()) {
    internal val choice: RoamingChoice get() = RoamingChoice(
        feeling = RoamingFeeling.entries.firstOrNull { it.name == feeling },
        scene = RoamingScene.entries.firstOrNull { it.name == scene },
        kinds = RoamingKind.of(kinds), sources = sources
    )

    /** 照卡片上的先后排，写名字时用 */
    val sortedKinds: List<String> get() = choice.kinds.sortedWith(RoamingKind.Order).map { it.key }
}

private val RoamingChoice.pick get() = RoamingPick(feeling?.name, scene?.name, kinds.mapTo(LinkedHashSet()) { it.key }, sources)

/** 一种心情，[mood] 是代表它的情绪，名字和颜色都用它的 */
data class RoamingFeelingOption(val name: String, val mood: String)

/** 按一种心情、一个场景或一类歌自动凑成的歌单 */
data class RoamingAlbum(val pick: RoamingPick, val songCount: Int, val coverUrl: String?)

/**
 * 漫游页要显示的。
 *
 * @property required 分析过多少首才能漫游，够了 [isReady] 就是 true
 * @property isTooSmall 全分析完也不够，只能多选几个歌单
 * @property matches 符合现在这次选择的有几首
 * @property kinds 能选的类型。选过、但在这个范围里凑不成歌单的排在最前
 */
data class RoamingOverview(
    val analyzed: Int, val total: Int, val required: Int, val isReady: Boolean, val isTooSmall: Boolean, val matches: Int,
    val kinds: List<String>, val albums: List<RoamingAlbum>
)

/** [running] 为空表示没在漫游。[pick] 是卡片上选着的。放到最后一首、剩下的又都在「不喜欢」名单里时，[shortages] 加一 */
data class LocalRoamingState(val pick: RoamingPick = RoamingPick(), val running: RoamingPick? = null, val isStarting: Boolean = false, val shortages: Int = 0)

/** 本地漫游：从分析过的歌里挑，一直放到没有新的为止。不用登录，和平台的私人漫游互不影响 */
class LocalRoaming internal constructor(
    private val scope: CoroutineScope,
    player: PlayerController,
    dislikes: PlaybackDislikes,
    private val library: RoamingLibrary,
    load: suspend () -> String?,
    private val save: suspend (String) -> Unit,
    private val savePlaylists: suspend (List<NamedSongs>) -> List<String>
) {
    private val pick = MutableStateFlow(RoamingPick())
    private val shortages = MutableStateFlow(0)
    private val station = SongStation<RoamingChoice>(scope, player, dislikes, { shortages.update { it + 1 } }, batchSize = BATCH) { choice, queue -> songs(choice, queue) }

    /** 每改一次选择加一。用户可能在读出上次的选择之前就改了 */
    private var changes = 0

    /** 心情和场景照这里的先后排 */
    val feelings: List<RoamingFeelingOption> = RoamingFeeling.entries.map { RoamingFeelingOption(it.name, it.face.storageKey) }
    val scenes: List<String> = RoamingScene.entries.map { it.name }

    /** 至少要有这么多首 */
    val leastSongs: Int get() = RoamingCatalog.MIN_TRACKS

    init {
        scope.launch {
            val stored = runCatchingApi { load()?.let { LenientJson.decodeFromString(RoamingPick.serializer(), it) } } ?: return@launch
            if (changes == 0) pick.value = stored.choice.pick
        }
    }

    fun observe(onChange: (LocalRoamingState) -> Unit): Subscription = Subscription(scope.launch {
        combine(pick, station.state, shortages) { pick, state, count -> LocalRoamingState(pick, state.mode?.pick, state.isStarting, count) }.collect { onChange(it) }
    })

    /** 曲库、分析结果和选择变了都会再给一次。读不出来时不给 */
    fun observeOverview(onChange: (RoamingOverview) -> Unit): Subscription = Subscription(scope.launch {
        pick.map { it.sources }.distinctUntilChanged().collectLatest { sources ->
            combine(library.catalog(sources), pick) { catalog, pick -> catalog?.let { overview(it, pick.choice) } }.flowOn(Dispatchers.Default)
                .collect { if (it != null) onChange(it) }
        }
    })

    /** 每个歌单分析过几首 */
    fun observeSources(onChange: (List<RoamingSource>) -> Unit): Subscription =
        Subscription(scope.launch { library.coverage.collect { if (it != null) onChange(it) } })

    /** 一个自动歌单里的歌，最贴近的在前 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun albumSongs(album: RoamingPick): List<Song> = guarded { withContext(Dispatchers.Default) { catalog(album.sources).mix(album.choice).songs } }

    /** 几个自动歌单合在一起，都有的歌只留一次。[albums] 的范围是同一个 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun songsIn(albums: List<RoamingPick>): List<Song> = guarded {
        val first = albums.firstOrNull() ?: return@guarded emptyList()
        withContext(Dispatchers.Default) {
            val catalog = catalog(first.sources)
            albums.flatMapTo(LinkedHashSet()) { catalog.mix(it.choice).songs }.toList()
        }
    }

    /** 一次存成几张本地歌单，[names] 和 [albums] 一一对应。返回最后用的名字；有一张存不下就都不存 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun saveAlbums(albums: List<RoamingPick>, names: List<String>): List<String> = guarded {
        val first = albums.firstOrNull() ?: return@guarded emptyList()
        savePlaylists(withContext(Dispatchers.Default) {
            val catalog = catalog(first.sources)
            albums.zip(names) { album, name -> NamedSongs(name, catalog.mix(album.choice).songs) }
        })
    }

    /** 给了 [album] 时只在那个自动歌单里漫游，卡片上选着的不变 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun start(album: RoamingPick? = null) = guarded { station.start((album ?: pick.value).choice) }

    fun stop() = station.stop()

    /**
     * 记下来；正在漫游时跟着换歌，没有合适的就报错，原来的接着放。
     *
     * 类型可以连着点好几个，等点完再换，不然每点一下都换一首
     */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun choose(next: RoamingPick) = guarded {
        withContext(scope.coroutineContext[ContinuationInterceptor]!!) {
            val before = pick.value
            if (next == before) return@withContext
            val mine = ++changes
            pick.value = next
            scope.launch { runCatchingApi { save(LenientJson.encodeToString(RoamingPick.serializer(), next)) } }
            val running = station.state.value.mode ?: return@withContext
            if (before.copy(kinds = next.kinds) == next) {
                delay(KINDS_SETTLE_MS)
                // 等的时候可能又改了、结束了漫游；又点回原样也不用换
                if (mine != changes || station.state.value.mode != running || next.choice == running) return@withContext
            }
            station.start(next.choice)
        }
    }

    /** 队列里已经有的不给：漫游过的歌单又被整个拿来播放时，队列仍算电台的，不能再接一遍 */
    private suspend fun songs(choice: RoamingChoice, queue: List<Song>): List<Song> = withContext(Dispatchers.Default) {
        val queued = queue.mapTo(HashSet()) { it.key }
        catalog(choice.sources).shuffled(choice).filterNot { it.key in queued }
    }

    private suspend fun catalog(sources: Set<String>): RoamingCatalog<Song> =
        library.current(sources) ?: throw NeriException(ErrorKind.STORAGE, "the library could not be read")

    private fun overview(catalog: RoamingCatalog<Song>, choice: RoamingChoice): RoamingOverview {
        val kinds = (choice.kinds - catalog.kinds.toSet()).sortedWith(RoamingKind.Order) + catalog.kinds
        return RoamingOverview(
            analyzed = catalog.tracks.size, total = catalog.total, required = catalog.required, isReady = catalog.ready, isTooSmall = catalog.tooSmall,
            matches = if (catalog.ready) catalog.countOf(choice) else 0, kinds = kinds.map { it.key },
            albums = if (!catalog.ready) emptyList() else catalog.mixes.map { mix ->
                RoamingAlbum(mix.choice.copy(sources = choice.sources).pick, mix.size, catalog.coverOf(mix.choice))
            }
        )
    }

    private companion object {
        /** 后面看得到接下来是什么，改主意时队列里也不会剩一长串 */
        const val BATCH = 10
        const val KINDS_SETTLE_MS = 900L
    }
}
