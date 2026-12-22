package moe.ouom.neriplayer.ui.screen.playlist.completion

import moe.ouom.neriplayer.common.coroutines.runCatchingNonCancellation
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchConfidence
import moe.ouom.neriplayer.platform.completion.CompletedLyrics
import moe.ouom.neriplayer.platform.completion.CompletedTrack
import moe.ouom.neriplayer.platform.completion.SongCompletion
import moe.ouom.neriplayer.platform.completion.SongCompletionQuery

/** 批量补全要用到的外部操作，测试里换成假的 */
interface SongCompletionPorts {
    /** 装好了听歌声的模型 */
    suspend fun canListen(): Boolean

    /** 带上这台设备记着的名字、封面和歌词 */
    suspend fun withSaved(songs: List<SongItem>): List<SongItem>
    suspend fun findTracks(query: SongCompletionQuery): List<CompletedTrack>
    suspend fun findLyrics(query: SongCompletionQuery, track: CompletedTrack, preferWordTimed: Boolean): List<CompletedLyrics>
    suspend fun timeLyrics(song: SongItem, candidates: List<CompletedLyrics>): SongLyricTiming

    /** 一批一起存，按顺序返回每一首有没有存好 */
    suspend fun save(songs: List<Pair<SongItem, SongCompletion>>): List<Boolean>
    fun notifyFinished(saved: Int, failed: Int)
    fun loadOptions(): SongCompletionOptions?
    fun saveOptions(options: SongCompletionOptions)
}

/** 给一首歌找齐缺的部分；出错的那一部分当成没找到，不影响别的 */
internal class SongCompletionAnalyzer(private val ports: SongCompletionPorts) {
    /** [listens] 为真时，歌曲已有的行歌词也拿出来，等 [listen] 对出逐字时间 */
    suspend fun search(item: SongCompletionItem, options: SongCompletionOptions, listens: Boolean): SongCompletionItem {
        val missing = wantedParts(item.song, options)
        val own = if (listens && SongCompletionPart.LYRICS in options.parts - missing) ownUntimedLyrics(item.song) else null
        val wanted = if (own == null) missing else missing + SongCompletionPart.LYRICS
        if (wanted.isEmpty()) return item.copy(phase = SongCompletionPhase.COMPLETE)
        val tracks = if (missing.isEmpty()) emptyList() else attempt("tracks") { ports.findTracks(completionQuery(item.song, options.redo)) }
        return item.copy(wanted = wanted, tracks = tracks, lyrics = listOfNotNull(own), timesOwnLyrics = own != null).withLyrics(options, listens)
    }

    /** 没有歌词可对的不用听，直接有结果 */
    fun needsListening(item: SongCompletionItem, listens: Boolean): Boolean =
        listens && item.phase != SongCompletionPhase.COMPLETE && item.lyrics.isNotEmpty() && SongCompletionPart.LYRICS in item.wanted

    suspend fun listen(item: SongCompletionItem, listens: Boolean): SongCompletionItem {
        if (item.phase == SongCompletionPhase.COMPLETE) return item
        if (!needsListening(item, listens)) return item.settled()
        val timing = runCatchingNonCancellation { ports.timeLyrics(item.song, item.lyrics) }
            .onFailure { NPLogger.w(TAG, "lyrics could not be timed", it) }
            .getOrDefault(SongLyricTiming.Unavailable)
        return item.copy(timing = timing, lyricIndex = (timing as? SongLyricTiming.Timed)?.index ?: 0).settled()
    }

    /** 换了一首以后重新找；已有的歌词听过一遍就够了 */
    suspend fun lyricsFor(item: SongCompletionItem, options: SongCompletionOptions, listens: Boolean): SongCompletionItem =
        item.withLyrics(options, listens).let { if (it.timesOwnLyrics) it else listen(it, listens) }

    private suspend fun SongCompletionItem.withLyrics(options: SongCompletionOptions, listens: Boolean): SongCompletionItem {
        val track = track ?: return this
        if (!looksUpLyrics) return this
        val found = attempt("lyrics") { ports.findLyrics(completionQuery(song, options.redo), track, preferWordTimed = listens) }
        return if (timesOwnLyrics) copy(coverSource = found.firstOrNull(CompletedLyrics::givesCover)) else copy(lyrics = found)
    }

    private suspend fun <T> attempt(what: String, find: suspend () -> List<T>): List<T> = runCatchingNonCancellation { find() }
        .onFailure { NPLogger.w(TAG, "$what could not be found: ${it.javaClass.simpleName}") }
        .getOrDefault(emptyList())

    private companion object {
        const val TAG = "SongCompletion"
    }
}

private fun CompletedLyrics.givesCover() = coverUrl != null && confidence != EditableLyricMatchConfidence.LOW
