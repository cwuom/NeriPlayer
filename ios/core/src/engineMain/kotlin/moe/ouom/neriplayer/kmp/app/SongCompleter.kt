package moe.ouom.neriplayer.kmp.app

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.engine.completion.CompletionRules
import moe.ouom.neriplayer.engine.curation.CurationRules
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.library.SongEdit
import moe.ouom.neriplayer.kmp.library.SongEditStore
import moe.ouom.neriplayer.kmp.library.StoredEdit
import moe.ouom.neriplayer.kmp.lyrics.LyricSource
import moe.ouom.neriplayer.kmp.lyrics.lyricSource
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.LenientJson
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.guarded
import moe.ouom.neriplayer.kmp.netease.runCatchingApi
import moe.ouom.neriplayer.kmp.playback.Subscription
import moe.ouom.neriplayer.platform.completion.CompletedLyrics
import moe.ouom.neriplayer.platform.completion.CompletedTrack
import moe.ouom.neriplayer.platform.completion.SongCompletion
import moe.ouom.neriplayer.platform.completion.SongCompletionFinder
import moe.ouom.neriplayer.platform.completion.SongCompletionQuery
import moe.ouom.neriplayer.platform.completion.SongCompletionSources
import moe.ouom.neriplayer.platform.completion.completedBy
import moe.ouom.neriplayer.ui.screen.playlist.completion.SongCompletionCoordinator
import moe.ouom.neriplayer.ui.screen.playlist.completion.SongCompletionFilter
import moe.ouom.neriplayer.ui.screen.playlist.completion.SongCompletionItem
import moe.ouom.neriplayer.ui.screen.playlist.completion.SongCompletionOptions
import moe.ouom.neriplayer.ui.screen.playlist.completion.SongCompletionPart
import moe.ouom.neriplayer.ui.screen.playlist.completion.SongCompletionPhase
import moe.ouom.neriplayer.ui.screen.playlist.completion.SongCompletionPorts
import moe.ouom.neriplayer.ui.screen.playlist.completion.SongCompletionScope
import moe.ouom.neriplayer.ui.screen.playlist.completion.SongCompletionSession
import moe.ouom.neriplayer.ui.screen.playlist.completion.SongCompletionStage
import moe.ouom.neriplayer.ui.screen.playlist.completion.SongLyricTiming

/** 曲库里找到的一首歌 */
class FoundTrack internal constructor(track: CompletedTrack) {
    val title: String = track.title
    val artist: String = track.artist
    val coverUrl: String? = track.coverUrl

    /** 名字和安卓一致：HIGH、MEDIUM、LOW */
    val confidence: String = track.confidence.name
}

/** 找到的一份歌词 */
class FoundLyric internal constructor(private val lyrics: CompletedLyrics) {
    val source: LyricSource get() = lyrics.source.lyricSource
    val title: String get() = lyrics.title
    val artist: String get() = lyrics.artist
    val confidence: String = lyrics.confidence.name
    val hasWordTiming: Boolean get() = lyrics.hasWordTiming
    val hasTranslation: Boolean get() = !lyrics.translatedLyrics.isNullOrBlank()

    /** 按另一个版本的时长找到的，时间可能要校准 */
    val isShifted: Boolean get() = !lyrics.timelineFits

    fun preview(lines: Int): List<String> = CurationRules.preview(lyrics.lyrics, lines)
}

/** 列表里的一首歌。没有变化时交出去的是同一个，界面不用重画 */
class CompletionRow internal constructor(private val item: SongCompletionItem, val song: Song) {
    val key: String = item.key
    val phase: SongCompletionPhase = item.phase

    /** 现在显示的样子 */
    val title: String = item.song.customName ?: item.song.name
    val artist: String = item.song.customArtist ?: item.song.artist
    val coverUrl: String? = item.song.customCoverUrl ?: item.song.coverUrl

    /** 找到的名字、封面；和现在一样时为空 */
    val newTitle: String? = item.newNames?.title
    val newArtist: String? = item.newNames?.artist
    val newCoverUrl: String? = item.newCoverUrl

    val tracks: List<FoundTrack> = item.tracks.map(::FoundTrack)
    val trackIndex: Int = item.trackIndex
    val lyrics: List<FoundLyric> = item.lyrics.map(::FoundLyric)
    val lyricIndex: Int = item.lyricIndex

    /** 换了一首歌，正在重新找它的歌词 */
    val isRefreshing: Boolean = item.refreshing

    /** 这一首没有能补的，不过可以换一首再找 */
    val hasOtherTracks: Boolean = item.hasOtherTracks

    /** 能展开来核对 */
    val isReviewable: Boolean = item.reviewable
    val hasSelection: Boolean = item.hasSelection
    val isAllSelected: Boolean = item.selected.containsAll(item.offered)
    val needsCheck: Boolean = CompletionRules.needsCheck(item)
    val confidence: String = CompletionRules.confidence(item).name
    private val offered = item.offered

    fun wants(part: SongCompletionPart): Boolean = part in item.wanted
    fun offers(part: SongCompletionPart): Boolean = part in offered
    fun saves(part: SongCompletionPart): Boolean = part in item.selected
}

class CompletionState internal constructor(session: SongCompletionSession, row: (SongCompletionItem) -> CompletionRow?) {
    val stage: SongCompletionStage = session.stage
    val isBusy: Boolean = session.busy
    val wasStopped: Boolean = session.cancelled
    val filter: SongCompletionFilter = session.filter
    val parallelism: Int = session.options.parallelism

    /** 这一步做完了多少，一共多少 */
    val done: Int = session.doneCount
    val total: Int = session.stepTotal
    val progress: Float = session.progress
    val found: Int = session.count(SongCompletionPhase.READY)
    val complete: Int = session.count(SongCompletionPhase.COMPLETE)
    val unmatched: Int = session.count(SongCompletionPhase.NO_MATCH)
    val selected: Int = session.selectedCount
    val saved: Int = session.savedCount
    val failed: Int = session.failedCount
    val isAllSelected: Boolean = CompletionRules.isAllSelected(session)

    /** 正在看的这一类；保存和做完以后只列这次要存的 */
    val rows: List<CompletionRow> = when (stage) {
        SongCompletionStage.ANALYZING, SongCompletionStage.REVIEW -> CompletionRules.items(session, session.filter)
        SongCompletionStage.SAVING -> CompletionRules.items(session, SongCompletionFilter.ALL).filter { it.hasSelection }
        SongCompletionStage.FINISHED -> session.items.filter { it.phase == SongCompletionPhase.FAILED || it.phase == SongCompletionPhase.SAVED }
    }.mapNotNull(row)

    /** 做完以后摆出来的几张封面 */
    val covers: List<String> = if (stage == SongCompletionStage.FINISHED) CompletionRules.finishedCovers(session.items) else emptyList()

    private val counts = SongCompletionFilter.entries.associateWith { CompletionRules.count(session, it) }

    fun count(filter: SongCompletionFilter): Int = counts.getValue(filter)
}

/** 一张列表里能补全的在线歌曲，开始之前照着它显示有哪些可选 */
class CompletionSongs internal constructor(internal val songs: List<Song>) {
    internal val items: List<SongItem> = CompletionRules.online(songs.map { it.toItem(null) })
    val total: Int = items.size
    val videos: Int = items.count(CompletionRules::isVideo)

    fun fitting(options: SongCompletionOptions): SongCompletionOptions = CompletionRules.fitting(options, items)

    /** 照这些选项会处理几首 */
    fun count(options: SongCompletionOptions): Int = CompletionRules.chosen(options, items).size
    fun canStart(options: SongCompletionOptions): Boolean = CompletionRules.worksOn(options, items)
}

/**
 * 给一整张列表的在线歌曲补上歌名、歌手、封面和歌词，只改应用里保存的信息。
 *
 * 找歌、挑选、分批保存和进度都是安卓的 [SongCompletionCoordinator]，这里只替它读写 iOS 的曲库
 */
class SongCompleter internal constructor(
    private val scope: CoroutineScope,
    private val library: LibraryStore,
    private val edits: SongEditStore,
    sources: SongCompletionSources,
    private val prefersWordTimed: () -> Boolean,
    /** 正在播放的队列里也有的歌，马上换成改过的样子 */
    private val updatePlaying: suspend (List<Song>) -> Unit
) {
    private val finder = SongCompletionFinder(sources)
    private var songs: Map<String, Song> = emptyMap()
    private var stored: SongCompletionOptions? = null
    private var onFinish: ((Int, Int) -> Unit)? = null
    private var onLyrics: ((Set<String>) -> Unit)? = null

    private val ports = object : SongCompletionPorts {
        // iOS 上只有正在播放的歌才会听歌声；补上的歌词播放时照样会对出逐字时间
        override suspend fun canListen(): Boolean = false
        override suspend fun timeLyrics(song: SongItem, candidates: List<CompletedLyrics>): SongLyricTiming = SongLyricTiming.Unavailable

        override suspend fun withSaved(songs: List<SongItem>): List<SongItem> {
            val saved = edits.stored(songs.map { it.songKey })
            return songs.map { item -> saved[item.songKey]?.let { item.original().toItem(it) } ?: item }
        }

        override suspend fun findTracks(query: SongCompletionQuery): List<CompletedTrack> = finder.findTracks(query)

        override suspend fun findLyrics(query: SongCompletionQuery, track: CompletedTrack, preferWordTimed: Boolean): List<CompletedLyrics> =
            finder.findLyrics(query, track, preferWordTimed || prefersWordTimed())

        override suspend fun save(songs: List<Pair<SongItem, SongCompletion>>): List<Boolean> {
            val completions = songs.associate { (item, completion) -> item.songKey to completion }
            val updated = edits.saveAll(songs.map { (item, _) -> item.original() }) { song, before -> completions.getValue(song.key).appliedTo(song, before) }
            updatePlaying(updated)
            val rewritten = completions.filterValues { it.lyrics != null }.keys
            if (rewritten.isNotEmpty()) scope.launch { onLyrics?.invoke(rewritten) }
            return songs.map { true }
        }

        override fun notifyFinished(saved: Int, failed: Int) {
            if (saved > 0 || failed > 0) scope.launch { onFinish?.invoke(saved, failed) }
        }

        override fun loadOptions(): SongCompletionOptions? = stored

        override fun saveOptions(options: SongCompletionOptions) {
            // 重新找只管这一次，记下来下次会把手动改过的也换掉
            stored = options.copy(redo = false)
            scope.launch { runCatchingApi { library.setValue(OPTIONS, LenientJson.encodeToString(SavedOptions.serializer(), SavedOptions(options))) } }
        }
    }

    private val coordinator = SongCompletionCoordinator(ports, CoroutineScope(scope.coroutineContext + Dispatchers.Default))

    /** [onLyrics] 收到换了歌词的歌的标识，正在放的那首要重新读；[onFinish] 收到成功和失败的首数 */
    fun attach(onLyrics: (Set<String>) -> Unit, onFinish: (Int, Int) -> Unit) {
        this.onLyrics = onLyrics
        this.onFinish = onFinish
    }

    /** 电台的名字是台名，找来的只会是碰巧同名的歌 */
    fun sort(songs: List<Song>): CompletionSongs = CompletionSongs(songs.filterNot { it.isStation })

    /** 上次选的，没有选过时是默认的 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun options(): SongCompletionOptions = guarded {
        if (stored == null) {
            stored = library.value(OPTIONS)
                ?.let { runCatching { LenientJson.decodeFromString(SavedOptions.serializer(), it) }.getOrNull() }?.toOptions()
        }
        coordinator.lastOptions()
    }

    /** 已经有一批在跑，或者没有要做的事时返回 false */
    fun start(songs: CompletionSongs, options: SongCompletionOptions): Boolean {
        if (coordinator.session.value?.busy == true || !songs.canStart(options)) return false
        this.songs = songs.songs.associateBy { it.key }
        return coordinator.start(songs.items, options)
    }

    fun observe(onChange: (CompletionState?) -> Unit): Subscription = Subscription(scope.launch {
        val rows = Rows()
        coordinator.session
            .map { session -> if (session == null) null.also { rows.clear() } else CompletionState(session, rows::of) }
            .flowOn(Dispatchers.Default)
            .conflate()
            .collect { state ->
                onChange(state)
                // 几首歌同时在处理，进度不用每变一次都重画；歌多时列表排起来更费时间
                if (state?.isBusy == true) delay(if (state.rows.size > LONG_LIST) SLOW_REDRAW_MS else REDRAW_MS)
            }
    })

    /** 没有变化的歌给出去的还是上次那一个 */
    private inner class Rows {
        private val shown = HashMap<String, Pair<SongCompletionItem, CompletionRow>>()

        fun of(item: SongCompletionItem): CompletionRow? {
            shown[item.key]?.let { (known, row) -> if (known === item) return row }
            return songs[item.song.songKey]?.let { CompletionRow(item, it) }?.also { shown[item.key] = item to it }
        }

        fun clear() = shown.clear()
    }

    fun show(filter: SongCompletionFilter) = coordinator.show(filter)

    /** 匹配途中也能改，马上生效 */
    fun setParallelism(songs: Int) = coordinator.setParallelism(songs)
    fun select(key: String, isOn: Boolean) = coordinator.setSelected(key, isOn)
    fun select(key: String, part: SongCompletionPart, isOn: Boolean) = coordinator.setSelected(key, part, isOn)
    fun selectAll(isOn: Boolean) = coordinator.setAllSelected(isOn)
    fun chooseTrack(key: String, index: Int) = coordinator.chooseTrack(key, index)
    fun chooseLyric(key: String, index: Int) = coordinator.chooseLyrics(key, index)
    fun save(): Boolean = coordinator.save()
    fun retryFailed(): Boolean = coordinator.retryFailed()

    /** 找歌时停下会留着已经找到的，保存时等手上这一批存完 */
    fun stop() = coordinator.cancel()
    fun dismiss() = coordinator.dismiss()

    private fun SongItem.original(): Song = songs.getValue(songKey)

    private companion object {
        const val OPTIONS = "completion_options"
        const val REDRAW_MS = 120L
        const val SLOW_REDRAW_MS = 400L
        const val LONG_LIST = 300
    }
}

/** iOS 认歌只用平台自己的标识，放在地址那一格里带着走 */
private val SongItem.songKey: String get() = mediaUri.orEmpty()

internal fun Song.toItem(stored: StoredEdit?) = SongItem(
    id = 0, name = stored?.title ?: title, artist = stored?.artist ?: artist, album = album, albumId = 0, durationMs = durationMs,
    coverUrl = if (stored == null) coverUrl else stored.coverUrl, mediaUri = key,
    channelId = when (platform) {
        Platform.NETEASE -> ListenTogetherChannels.NETEASE
        Platform.BILIBILI -> ListenTogetherChannels.BILIBILI
        Platform.YOUTUBE -> ListenTogetherChannels.YOUTUBE_MUSIC
        Platform.SUBSONIC -> ServerSongRef.CHANNEL
        Platform.MOD -> ModSongRef.CHANNEL
        Platform.LOCAL -> ListenTogetherChannels.LOCAL
    },
    customName = stored?.edit?.title, customArtist = stored?.edit?.artist, customCoverUrl = stored?.edit?.coverUrl,
    matchedLyric = stored?.edit?.lyric, matchedTranslatedLyric = stored?.edit?.translation, matchedRomanizedLyric = stored?.edit?.romanization,
    matchedLyricSource = MusicPlatform.entries.firstOrNull { it.name == stored?.edit?.lyricSource }, matchedSongId = stored?.edit?.lyricSongId,
    userLyricOffsetMs = stored?.edit?.lyricOffsetMs ?: 0L
)

/** 改哪些、怎么改由安卓的 [completedBy] 决定，这里只换成 iOS 存的样子；没选歌词时原来的一个字都不动 */
private fun SongCompletion.appliedTo(song: Song, before: StoredEdit?): SongEdit {
    // 歌词的版本号由曲库在写的时候给
    val after = song.toItem(before).completedBy(this, lyricRevision = 0L)
    val described = (before?.edit ?: SongEdit()).copy(title = after.customName, artist = after.customArtist, coverUrl = after.customCoverUrl)
    val found = lyrics ?: return described
    return described.copy(
        lyric = after.matchedLyric, translation = after.matchedTranslatedLyric, romanization = after.matchedRomanizedLyric,
        lyricOffsetMs = after.userLyricOffsetMs, lyricSource = after.matchedLyricSource?.name, lyricSongId = after.matchedSongId,
        lyricOrigin = found.source.lyricSource.name
    )
}

/** 存枚举的名字，以后增减选项时旧的读不出来就用默认的 */
@Serializable
private data class SavedOptions(val scope: String = "", val parts: List<String>? = null, val parallelism: Int = CompletionRules.defaults.parallelism) {
    constructor(options: SongCompletionOptions) : this(options.scope.name, options.parts.map { it.name }, options.parallelism)

    fun toOptions(): SongCompletionOptions {
        val defaults = CompletionRules.defaults
        return SongCompletionOptions(
            scope = SongCompletionScope.entries.firstOrNull { it.name == scope } ?: defaults.scope,
            parts = parts?.let { names -> SongCompletionPart.entries.filterTo(LinkedHashSet()) { it.name in names } } ?: defaults.parts,
            parallelism = CompletionRules.parallelism(parallelism)
        )
    }
}
