package moe.ouom.neriplayer.ui.screen.playlist.completion

import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchConfidence
import moe.ouom.neriplayer.platform.completion.CompletedLyrics
import moe.ouom.neriplayer.platform.completion.CompletedTrack
import moe.ouom.neriplayer.platform.completion.SongCompletion
import moe.ouom.neriplayer.platform.completion.SongCompletionLyrics

enum class SongCompletionScope { BILIBILI, ALL_ONLINE }

/** 一首歌可以分开勾选的几部分 */
enum class SongCompletionPart { NAMES, COVER, LYRICS }

data class SongCompletionOptions(
    val scope: SongCompletionScope = SongCompletionScope.BILIBILI,
    val parts: Set<SongCompletionPart> = SongCompletionPart.entries.toSet(),
    /** 听一遍歌声，把歌词对到每个字上；要下载音频，默认不开 */
    val timeWords: Boolean = false,
    /** 已经有的也重新找，用来纠正补错的歌 */
    val redo: Boolean = false,
    /** 同时处理几首 */
    val parallelism: Int = 6
)

/** 列表只看哪一类 */
enum class SongCompletionFilter { ALL, READY, ATTENTION, REST }

/** 照着歌声对歌词的结果 */
sealed interface SongLyricTiming {
    /** 第 [index] 份歌词对上了，[lyrics] 是带逐字时间的全文 */
    data class Timed(
        val index: Int,
        val lyrics: String,
        val translation: String?,
        val romanization: String?,
        val alignedLines: Int,
        val totalLines: Int
    ) : SongLyricTiming

    /** 听过了，没有一份对得上 */
    data object NoMatch : SongLyricTiming

    /** 取不到音频，歌词没有验证过 */
    data object Unavailable : SongLyricTiming
}

enum class SongCompletionPhase {
    QUEUED,
    SEARCHING,

    /** 找到了，排队等着听歌声 */
    WAITING,
    LISTENING,

    /** 至少找到了一部分 */
    READY,

    /** 需要的都已经有了 */
    COMPLETE,
    NO_MATCH,
    SAVING,
    SAVED,
    FAILED
}

internal val SongCompletionPhase.working: Boolean
    get() = this == SongCompletionPhase.SEARCHING || this == SongCompletionPhase.LISTENING || this == SongCompletionPhase.SAVING

/** 还没有结果的 */
internal val SongCompletionPhase.pending: Boolean
    get() = working || this == SongCompletionPhase.QUEUED || this == SongCompletionPhase.WAITING

data class SongCompletionItem(
    val key: String,
    val song: SongItem,
    val phase: SongCompletionPhase = SongCompletionPhase.QUEUED,
    val wanted: Set<SongCompletionPart> = emptySet(),
    val tracks: List<CompletedTrack> = emptyList(),
    val trackIndex: Int = 0,
    val lyrics: List<CompletedLyrics> = emptyList(),
    val lyricIndex: Int = 0,
    val timing: SongLyricTiming? = null,
    /** [lyrics] 是歌曲已有的歌词，只等着对出逐字时间 */
    val timesOwnLyrics: Boolean = false,
    /** 对着已有的歌词听时，为了封面另外找来的那一份，它的歌词不用 */
    val coverSource: CompletedLyrics? = null,
    /** 换了一首歌，正在重新找它的歌词 */
    val refreshing: Boolean = false,
    val selected: Set<SongCompletionPart> = emptySet()
) {
    val track: CompletedTrack? get() = tracks.getOrNull(trackIndex)
    val chosenLyrics: CompletedLyrics? get() = lyrics.getOrNull(lyricIndex)
    val timed: SongLyricTiming.Timed? get() = (timing as? SongLyricTiming.Timed)?.takeIf { it.index == lyricIndex }

    /** 和现在显示的一样时不算改动 */
    val newNames: CompletedTrack?
        get() = track?.takeIf { it.title != song.displayName() || it.artist != song.displayArtist() }

    /** 能给封面的那份歌词，要确定是同一首 */
    val coverLyrics: CompletedLyrics?
        get() = (if (timesOwnLyrics) coverSource else chosenLyrics)?.takeIf { it.confidence != EditableLyricMatchConfidence.LOW }

    /** 曲库没给封面时用歌词那边的 */
    val newCoverUrl: String? get() = track?.coverUrl ?: coverLyrics?.coverUrl

    val newLyrics: SongCompletionLyrics?
        get() {
            val source = chosenLyrics ?: return null
            val words = timed ?: return if (timesOwnLyrics) null else source.asWritten()
            return SongCompletionLyrics(words.lyrics, words.translation, source.source, source.sourceSongId, words.romanization)
        }

    /** 找到了、可以勾选的部分 */
    val offered: Set<SongCompletionPart>
        get() = wanted.filterTo(LinkedHashSet()) { part ->
            when (part) {
                SongCompletionPart.NAMES -> newNames != null
                SongCompletionPart.COVER -> newCoverUrl != null
                SongCompletionPart.LYRICS -> newLyrics != null
            }
        }

    /** 这一首没有能补的，不过还有别的歌可以换着找 */
    val hasOtherTracks: Boolean get() = phase == SongCompletionPhase.NO_MATCH && tracks.size > 1

    /** 能展开来核对 */
    val reviewable: Boolean get() = phase == SongCompletionPhase.READY || hasOtherTracks

    val hasSelection: Boolean get() = selected.isNotEmpty()

    fun completion() = SongCompletion(
        title = newNames?.title.takeIf { SongCompletionPart.NAMES in selected },
        artist = newNames?.artist.takeIf { SongCompletionPart.NAMES in selected },
        coverUrl = newCoverUrl.takeIf { SongCompletionPart.COVER in selected },
        lyrics = newLyrics.takeIf { SongCompletionPart.LYRICS in selected }
    )
}

internal fun CompletedLyrics.asWritten() =
    SongCompletionLyrics(lyrics, translatedLyrics, source, sourceSongId, romanizedLyrics)

enum class SongCompletionStage { ANALYZING, REVIEW, SAVING, FINISHED }

data class SongCompletionSession(
    val id: Long,
    val options: SongCompletionOptions,
    val stage: SongCompletionStage,
    val items: List<SongCompletionItem>,
    /** 这次能不能听歌声；没装模型时勾了也不听 */
    val listens: Boolean = false,
    val cancelled: Boolean = false,
    /** 这一步里动过的歌，最近开始的在前；关掉面板再打开也照着它排 */
    val recent: List<String> = emptyList(),
    /** 用户正在看的那一类，换到下一步、关掉再打开都还在 */
    val filter: SongCompletionFilter = SongCompletionFilter.ALL
) {
    // 歌单可能有几千首，界面到处要用这些数，每次更新只数一遍
    private val phaseCounts = IntArray(SongCompletionPhase.entries.size).also { counts ->
        items.forEach { counts[it.phase.ordinal]++ }
    }
    val total: Int get() = items.size
    val selectedCount: Int = items.count { it.hasSelection }
    val savedCount: Int get() = count(SongCompletionPhase.SAVED)
    val failedCount: Int get() = count(SongCompletionPhase.FAILED)

    /** 重试时以前存好的歌还在列表里，但不算在这一轮 */
    val savedThisRound: Int = items.count { it.phase == SongCompletionPhase.SAVED && it.hasSelection }
    val analyzedCount: Int
        get() = total - count(SongCompletionPhase.QUEUED) - count(SongCompletionPhase.WAITING) - workingCount

    /** 这一刻手上正在处理的 */
    val workingCount: Int get() = SongCompletionPhase.entries.sumOf { if (it.working) count(it) else 0 }
    val busy: Boolean get() = stage == SongCompletionStage.ANALYZING || stage == SongCompletionStage.SAVING

    /** 这一步做完了多少，一共多少 */
    val doneCount: Int get() = if (stage == SongCompletionStage.SAVING) savedThisRound + failedCount else analyzedCount
    val stepTotal: Int get() = if (stage == SongCompletionStage.SAVING) selectedCount else total
    val progress: Float get() = if (stepTotal > 0) doneCount.toFloat() / stepTotal else 0f

    fun count(phase: SongCompletionPhase): Int = phaseCounts[phase.ordinal]
}
