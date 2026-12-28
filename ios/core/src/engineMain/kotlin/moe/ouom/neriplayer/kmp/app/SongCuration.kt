package moe.ouom.neriplayer.kmp.app

import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.Serializable
import moe.ouom.neriplayer.data.local.media.curation.CommittedEmbeddedCover
import moe.ouom.neriplayer.data.local.media.curation.EmbeddedCoverSizePreset
import moe.ouom.neriplayer.data.local.media.curation.LocalEmbeddedAssetState
import moe.ouom.neriplayer.data.local.media.curation.PreparedEmbeddedCover
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchRequest
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricTimelineFit
import moe.ouom.neriplayer.data.model.lyrics.matching.RankedEditableLyricMatch
import moe.ouom.neriplayer.engine.curation.CurationGroup
import moe.ouom.neriplayer.engine.curation.CurationRules
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.library.SongEdit
import moe.ouom.neriplayer.kmp.library.SongEditStore
import moe.ouom.neriplayer.kmp.lyrics.LyricSource
import moe.ouom.neriplayer.kmp.lyrics.LyricTexts
import moe.ouom.neriplayer.kmp.lyrics.LyricsRepository
import moe.ouom.neriplayer.kmp.lyrics.lyricSource
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.LenientJson
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.guarded
import moe.ouom.neriplayer.kmp.netease.runCatchingApi
import moe.ouom.neriplayer.kmp.playback.Subscription
import moe.ouom.neriplayer.ui.screen.playlist.curation.LocalCurationCoordinator
import moe.ouom.neriplayer.ui.screen.playlist.curation.LocalCurationCoverMode
import moe.ouom.neriplayer.ui.screen.playlist.curation.LocalCurationCoverProposal
import moe.ouom.neriplayer.ui.screen.playlist.curation.LocalCurationFailure
import moe.ouom.neriplayer.ui.screen.playlist.curation.LocalCurationItem
import moe.ouom.neriplayer.ui.screen.playlist.curation.LocalCurationItemPhase
import moe.ouom.neriplayer.ui.screen.playlist.curation.LocalCurationLyricMode
import moe.ouom.neriplayer.ui.screen.playlist.curation.LocalCurationLyricOrigin
import moe.ouom.neriplayer.ui.screen.playlist.curation.LocalCurationLyricProposal
import moe.ouom.neriplayer.ui.screen.playlist.curation.LocalCurationOptions
import moe.ouom.neriplayer.ui.screen.playlist.curation.LocalCurationPorts
import moe.ouom.neriplayer.ui.screen.playlist.curation.LocalCurationSession
import moe.ouom.neriplayer.ui.screen.playlist.curation.LocalCurationStage
import moe.ouom.neriplayer.ui.screen.playlist.curation.LocalCurrentLyrics

/** 音频文件里已经带着的歌词和封面各有多少字节 */
class EmbeddedAssets(val lyricBytes: Int, val coverBytes: Int, val fileBytes: Long, val fileExtension: String)

/** 按要求的尺寸准备好、随时能写进文件的封面 */
class PreparedCover(val reference: String, val bytes: Int, val width: Int, val height: Int)

/** 读写音频文件和图片的活由系统那边做，做完把结果交回来 */
interface CurationFiles {
    /** 读不了或写不进去的格式交回空 */
    fun inspect(song: Song, done: (EmbeddedAssets?) -> Unit)

    /** 放在歌曲旁边的 .lrc */
    fun sidecarLyrics(song: Song, done: (String?) -> Unit)

    /** 同一个文件夹里的 cover、folder 或 front 图片 */
    fun folderCover(song: Song, done: (String?) -> Unit)

    /** [maxEdge] 是最长边的像素数，0 表示保留原图 */
    fun prepareCover(reference: String, maxEdge: Int, done: (PreparedCover?) -> Unit)

    /** 歌词和封面一次写完；[tags] 和 [cover] 至少有一个 */
    fun write(song: Song, tags: List<FileTag>, cover: String?, done: (Boolean) -> Unit)

    fun finished(applied: Int, failed: Int)

    /** 清掉准备封面时留下的临时文件 */
    fun clear()
}

/** 找到的一份歌词 */
class CurationLyric internal constructor(internal val proposal: LocalCurationLyricProposal) {
    /** 空的表示是手上已有的 */
    val source: LyricSource? = proposal.source?.lyricSource?.takeIf { proposal.origin == LocalCurationLyricOrigin.ONLINE }
    val title: String get() = proposal.matchedTitle
    val artist: String get() = proposal.matchedArtist

    /** 名字和安卓一致：HIGH、MEDIUM、LOW */
    val confidence: String = proposal.confidence.name
    val hasWordTiming: Boolean get() = proposal.hasWordTiming
    val hasTranslation: Boolean = !proposal.translatedLyrics.isNullOrBlank()
    val fitsDuration: Boolean = proposal.timelineFit == EditableLyricTimelineFit.FITS

    fun preview(lines: Int): List<String> = CurationRules.preview(proposal.lyrics, lines)
}

class CurationCover internal constructor(proposal: LocalCurationCoverProposal) {
    val reference: String = proposal.prepared.reference
    val width: Int = proposal.prepared.width
    val height: Int = proposal.prepared.height
    val bytes: Int = proposal.prepared.byteSize
    val confidence: String = proposal.confidence.name
    val origin = proposal.origin
}

class CurationRow internal constructor(item: LocalCurationItem, val song: Song) {
    val key: String = item.key
    val phase: LocalCurationItemPhase = item.phase
    val failure: LocalCurationFailure? = item.failure
    val lyric: CurationLyric? = item.lyric?.let(::CurationLyric)
    val alternatives: List<CurationLyric> = item.lyricAlternatives.map(::CurationLyric)
    val cover: CurationCover? = item.cover?.let(::CurationCover)
    val writesLyric: Boolean = item.applyLyric && item.lyric != null
    val writesCover: Boolean = item.applyCover && item.cover != null
    private val groups = CurationRules.groups(item)

    fun belongs(group: CurationGroup): Boolean = group in groups
}

class CurationState internal constructor(session: LocalCurationSession, kept: Map<String, Boolean>, songOf: (String) -> Song?) {
    val stage: LocalCurationStage = session.stage
    val wasStopped: Boolean = session.cancelled
    val total: Int = session.total
    val analyzed: Int = session.analyzedCount
    val ready: Int = session.count(LocalCurationItemPhase.READY)
    val complete: Int = session.count(LocalCurationItemPhase.COMPLETE)
    val unmatched: Int = session.count(LocalCurationItemPhase.NO_MATCH)
    val unsupported: Int = session.count(LocalCurationItemPhase.UNSUPPORTED)
    val applied: Int = session.appliedCount
    val failed: Int = session.failedCount

    /** 歌词是用户自己后来改的，没有盖掉的有几首。封面照样写了的也算 */
    val kept: Int = session.items.count { it.phase == LocalCurationItemPhase.APPLIED && it.key in kept }

    /** 真的写了东西的有几首 */
    val written: Int = applied - session.items.count { it.phase == LocalCurationItemPhase.APPLIED && kept[it.key] == true }
    val applyTotal: Int = session.applyTotal
    val selected: Int = session.selectedCount
    val isAllSelected: Boolean
    val bytesDelta: Long

    /** 边分析边画几千行没有意义，停下来以后才给 */
    val rows: List<CurationRow>

    /** 正在处理的一首 */
    val current: Song?

    init {
        val isRunning = stage == LocalCurationStage.ANALYZING || stage == LocalCurationStage.APPLYING
        isAllSelected = !isRunning && CurationRules.isAllSelected(session.items)
        bytesDelta = if (isRunning) 0 else CurationRules.bytesDelta(session.items)
        rows = if (isRunning) emptyList() else session.items.mapNotNull { item -> songOf(item.key)?.let { CurationRow(item, it) } }
        current = if (!isRunning) null else session.items
            .firstOrNull { it.phase == LocalCurationItemPhase.ANALYZING || it.phase == LocalCurationItemPhase.APPLYING }?.let { songOf(it.key) }
    }
}

/**
 * 给一整张歌单的文件补歌词和封面。
 *
 * 流程、挑选规则和进度都是安卓的 [LocalCurationCoordinator]，这里只替它读写 iOS 上的文件
 */
class SongCuration internal constructor(
    private val scope: CoroutineScope,
    private val library: LibraryStore,
    private val lyrics: LyricsRepository,
    private val edits: SongEditStore,
    private val refresh: () -> Unit,
    private val playingKey: () -> String?
) {
    private var files: CurationFiles? = null
    private var songs: Map<String, Song> = emptyMap()
    private var stored: LocalCurationOptions? = null

    /** [lyricRevision] 是分析那时歌词改到第几版。写之前变了，就是用户自己刚改过 */
    private class Seen(val lyricRevision: Long, val isMp4: Boolean)

    private val seen = ConcurrentHashMap<String, Seen>()

    /** 用户自己刚改过歌词、没有盖掉的。值是这首歌别的也没有写 */
    private val kept = ConcurrentHashMap<String, Boolean>()

    private val ports = object : LocalCurationPorts {
        override fun songKey(song: SongItem): String = song.mediaUri.orEmpty()
        override fun currentSongKey(): String? = playingKey()
        override suspend fun preferWordTimedLyrics(): Boolean = lyrics.preferences.prefersWordTimed

        override suspend fun inspect(song: SongItem): LocalEmbeddedAssetState? {
            val revision = edits.lyricRevision(songKey(song))
            val found = ask<EmbeddedAssets?>(null) { inspect(song.original(), it) } ?: return null
            seen[songKey(song)] = Seen(revision, found.fileExtension.lowercase() in MP4)
            return LocalEmbeddedAssetState(found.lyricBytes, found.coverBytes, found.fileBytes, found.fileExtension)
        }

        override suspend fun currentLyrics(song: SongItem): LocalCurrentLyrics? {
            val sidecar = ask<String?>(null) { sidecarLyrics(song.original(), it) }
            val texts = lyrics.saved(song.original(), sidecar)?.takeIf { it.lyric.isNotBlank() } ?: return null
            return LocalCurrentLyrics(texts.lyric, texts.translation.ifBlank { null }, texts.romanization.ifBlank { null })
        }

        override suspend fun folderCover(song: SongItem): String? = ask(null) { folderCover(song.original(), it) }

        override suspend fun matchLyrics(request: EditableLyricMatchRequest): List<RankedEditableLyricMatch> = lyrics.match(request)

        override suspend fun prepareCover(reference: String, preset: EmbeddedCoverSizePreset): PreparedEmbeddedCover? =
            ask<PreparedCover?>(null) { prepareCover(reference, preset.maxEdgePx ?: 0, it) }
                ?.let { PreparedEmbeddedCover(it.reference, it.bytes, it.width, it.height) }

        // 封面直接写进音频文件，重新扫描时会从文件里再取出来，不用另存一份
        override suspend fun commitCover(prepared: PreparedEmbeddedCover) = CommittedEmbeddedCover(prepared.reference, newlyCreated = false)
        override suspend fun discardCovers(references: Collection<String>) = Unit

        override suspend fun apply(song: SongItem, lyric: LocalCurationLyricProposal?, coverReference: String?): LocalCurationFailure? {
            val key = songKey(song)
            val seen = seen[key]
            // 等着确认的时候用户自己存了歌词，以他的为准
            if (lyric != null && edits.lyricRevision(key) != (seen?.lyricRevision ?: 0L)) {
                kept[key] = coverReference == null
                return if (coverReference == null) null else apply(song, null, coverReference)
            }
            val target = song.original()
            val tags = lyric?.let {
                allLyricTags(LyricTexts(it.lyrics, it.translatedLyrics.orEmpty(), it.romanizedLyrics.orEmpty()), isMp4 = seen?.isMp4 == true)
            }.orEmpty()
            if (!ask(false) { write(target, tags, coverReference, it) }) {
                return when {
                    lyric != null && coverReference != null -> LocalCurationFailure.FILE_WRITE
                    lyric != null -> LocalCurationFailure.LYRICS_WRITE
                    else -> LocalCurationFailure.COVER_WRITE
                }
            }
            if (lyric?.origin == LocalCurationLyricOrigin.ONLINE) remember(target, lyric, seen?.lyricRevision ?: 0L)
            return null
        }

        override suspend fun resetSessionCaches() { files?.clear() }
        override fun notifyFinished(applied: Int, failed: Int) {
            if (applied > 0) refresh()
            files?.finished(applied - kept.values.count { it }, failed)
        }
        override fun loadOptions(): LocalCurationOptions? = stored

        override fun saveOptions(options: LocalCurationOptions) {
            stored = options
            // 没存上也不要紧，下次从默认的开始
            scope.launch { runCatchingApi { library.setValue(OPTIONS, LenientJson.encodeToString(StoredOptions.serializer(), StoredOptions(options))) } }
        }
    }

    private val coordinator = LocalCurationCoordinator(ports, CoroutineScope(scope.coroutineContext + Dispatchers.Default))

    fun attach(files: CurationFiles) { this.files = files }

    val isBusy: Boolean get() = coordinator.isBusy

    /** 上次选的，没有选过时是默认的 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun options(): LocalCurationOptions = guarded {
        if (stored == null) {
            stored = library.value(OPTIONS)
                ?.let { runCatching { LenientJson.decodeFromString(StoredOptions.serializer(), it) }.getOrNull() }?.toOptions()
        }
        coordinator.lastOptions()
    }

    /** 已经有一批在跑，或者没有要做的事时返回 false */
    fun start(songs: List<Song>, options: LocalCurationOptions): Boolean {
        if (coordinator.isBusy) return false
        this.songs = songs.associateBy { it.key }
        seen.clear()
        kept.clear()
        return coordinator.start(songs.map { it.toItem() }, options)
    }

    fun observe(onChange: (CurationState?) -> Unit): Subscription = Subscription(scope.launch {
        coordinator.session
            .map { session -> session?.let { CurationState(it, kept, songs::get) } }
            .flowOn(Dispatchers.Default)
            .conflate()
            .collect { state ->
                onChange(state)
                // 几首歌同时在处理，进度不用每变一次都重画
                if (coordinator.isBusy) delay(REDRAW_MS)
            }
    })

    fun setWritesLyric(key: String, isOn: Boolean) = coordinator.setLyricSelected(key, isOn)
    fun setWritesCover(key: String, isOn: Boolean) = coordinator.setCoverSelected(key, isOn)
    fun choose(key: String, alternative: Int) = coordinator.chooseLyricAlternative(key, alternative)
    fun selectAll(isOn: Boolean) = coordinator.setAllSelected(isOn)
    fun apply(): Boolean = coordinator.apply()
    fun retryFailed(): Boolean = coordinator.retryFailed()

    /** 分析时停下来可以先处理已经分析完的，写入时等手上几首写完 */
    fun stop() = coordinator.cancel()
    fun dismiss() = coordinator.dismiss()

    /** 旁边的 .lrc 比文件里的优先，所以在线找来的同时记成这首歌自己的歌词，和手动换歌词一样 */
    internal suspend fun remember(song: Song, lyric: LocalCurationLyricProposal, revision: Long) {
        val source = lyric.source?.lyricSource?.syncName
        runCatchingApi {
            edits.saveAll(listOf(song), isQuiet = true) { _, before ->
                // 写文件的工夫别的设备上改的歌词同步过来了，以新的为准
                if (before != null && before.lyricRevision != revision) before.edit else (before?.edit ?: SongEdit()).copy(
                    lyric = lyric.lyrics, translation = lyric.translatedLyrics.orEmpty(), romanization = lyric.romanizedLyrics?.ifBlank { null },
                    lyricSource = source, lyricSongId = lyric.candidateId?.takeIf { source != null }, lyricOrigin = lyric.source?.lyricSource?.name
                )
            }
        }
    }

    private suspend fun <T> ask(missing: T, call: CurationFiles.((T) -> Unit) -> Unit): T {
        val files = files ?: return missing
        return suspendCancellableCoroutine { next -> files.call { if (next.isActive) next.resume(it) } }
    }

    private fun SongItem.original(): Song = songs.getValue(mediaUri.orEmpty())

    private fun Song.toItem() = SongItem(
        id = 0, name = title, artist = artist, album = album, albumId = 0, durationMs = durationMs, coverUrl = coverUrl, mediaUri = key
    )

    private companion object {
        val MP4 = setOf("m4a", "mp4")
        const val OPTIONS = "curation_options"
        const val REDRAW_MS = 120L
    }
}

/** 存枚举的名字，以后增减选项时旧的读不出来就用默认的 */
@Serializable
private data class StoredOptions(
    val lyrics: String = "",
    val covers: String = "",
    val size: String = "",
    val folder: Boolean = true,
    val online: Boolean = true,
    val searching: Int = CurationRules.defaults.searchParallelism,
    val writing: Int = CurationRules.defaults.writeParallelism
) {
    constructor(options: LocalCurationOptions) : this(
        options.lyricMode.name, options.coverMode.name, options.coverSize.name, options.useFolderCover, options.useOnlineCover,
        options.searchParallelism, options.writeParallelism
    )

    fun toOptions(): LocalCurationOptions {
        val defaults = CurationRules.defaults
        return LocalCurationOptions(
            lyricMode = LocalCurationLyricMode.entries.firstOrNull { it.name == lyrics } ?: defaults.lyricMode,
            coverMode = LocalCurationCoverMode.entries.firstOrNull { it.name == covers } ?: defaults.coverMode,
            coverSize = EmbeddedCoverSizePreset.entries.firstOrNull { it.name == size } ?: defaults.coverSize,
            useFolderCover = folder, useOnlineCover = online, searchParallelism = searching, writeParallelism = writing
        )
    }
}
