package moe.ouom.neriplayer.ui.screen.playlist.completion

import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.local.media.isLocalSong
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchConfidence
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchSource
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.data.model.server.isServerSong
import moe.ouom.neriplayer.lyrics.parser.parseNeteaseLyricsAuto
import moe.ouom.neriplayer.platform.completion.CompletedLyrics
import moe.ouom.neriplayer.platform.completion.SongCompletionQuery

internal fun SongItem.isVideoSong(): Boolean = playbackSourceKey() == "bili"

/** 本地文件归词图管理写进文件里；音乐服务器的信息由服务器管 */
internal fun List<SongItem>.completable(): List<SongItem> = filter { !it.isLocalSong() && !it.isServerSong() }

internal fun List<SongItem>.inScope(scope: SongCompletionScope): List<SongItem> = when (scope) {
    SongCompletionScope.BILIBILI -> filter(SongItem::isVideoSong)
    SongCompletionScope.ALL_ONLINE -> this
}

/** 平台自己的歌名和歌手是准的，只有视频标题需要换 */
internal fun wantedParts(song: SongItem, options: SongCompletionOptions): Set<SongCompletionPart> =
    SongCompletionPart.entries.filterTo(LinkedHashSet()) { part ->
        part in options.parts && when (part) {
            SongCompletionPart.NAMES -> song.isVideoSong() && (options.redo || song.customName.isNullOrBlank())
            SongCompletionPart.COVER -> song.wantsCover(options.redo)
            SongCompletionPart.LYRICS -> options.redo || song.matchedLyric.isNullOrBlank()
        }
    }

/** 视频截图不算封面 */
private fun SongItem.wantsCover(redo: Boolean): Boolean = when {
    isVideoSong() -> redo || customCoverUrl.isNullOrBlank()
    else -> customCoverUrl.isNullOrBlank() && coverUrl.isNullOrBlank()
}

/** 重新找时照视频原来的标题找，上次可能就是认错了 */
internal fun completionQuery(song: SongItem, redo: Boolean): SongCompletionQuery {
    val fromVideo = redo && song.isVideoSong()
    return SongCompletionQuery(
        title = if (fromVideo) song.originalName ?: song.name else song.displayName(),
        artist = if (fromVideo) song.originalArtist ?: song.artist else song.displayArtist(),
        durationMs = song.durationMs,
        isVideo = song.isVideoSong()
    )
}

/** 歌曲已有的歌词只有行时间时，拿去对逐字；自带逐字的不动 */
internal fun ownUntimedLyrics(song: SongItem): CompletedLyrics? {
    val lyrics = song.matchedLyric?.takeIf(String::isNotBlank) ?: return null
    val entries = parseNeteaseLyricsAuto(lyrics)
    if (entries.isEmpty() || entries.any { !it.words.isNullOrEmpty() }) return null
    val fromQQ = song.matchedLyricSource == MusicPlatform.QQ_MUSIC
    return CompletedLyrics(
        lyrics = lyrics,
        translatedLyrics = song.matchedTranslatedLyric,
        source = if (fromQQ) EditableLyricMatchSource.QQ_MUSIC else EditableLyricMatchSource.CLOUD_MUSIC,
        sourceSongId = song.matchedSongId.orEmpty(),
        title = song.displayName(),
        artist = song.displayArtist(),
        coverUrl = null,
        confidence = EditableLyricMatchConfidence.HIGH,
        hasWordTiming = false,
        timelineFits = true,
        romanizedLyrics = song.matchedRomanizedLyric
    )
}

/** 有把握的部分直接勾上，其余留给用户核对 */
internal fun SongCompletionItem.confidentParts(): Set<SongCompletionPart> {
    val sameSong = track?.confidence == EditableLyricMatchConfidence.HIGH
    return offered.filterTo(LinkedHashSet()) { part ->
        when (part) {
            SongCompletionPart.NAMES -> sameSong
            SongCompletionPart.COVER -> sameSong && (track?.coverUrl != null || chosenLyrics?.confidence == EditableLyricMatchConfidence.HIGH)
            SongCompletionPart.LYRICS -> hasConfidentLyrics(sameSong)
        }
    }
}

/** 和歌声对上了就是最可靠的证据；听过却对不上的，来源再像也不要 */
private fun SongCompletionItem.hasConfidentLyrics(sameSong: Boolean): Boolean = when {
    timed != null -> true
    timing is SongLyricTiming.NoMatch -> false
    else -> sameSong && chosenLyrics?.let { it.timelineFits && it.confidence == EditableLyricMatchConfidence.HIGH } == true
}

/** 找完以后落到哪一步 */
internal fun SongCompletionItem.settled(): SongCompletionItem = copy(
    phase = if (offered.isEmpty()) SongCompletionPhase.NO_MATCH else SongCompletionPhase.READY,
    selected = confidentParts(),
    refreshing = false
)

/** 中途停下：已经找到的照样可以核对，只是没有听过；别的回到没开始的样子 */
internal fun SongCompletionItem.interrupted(): SongCompletionItem = when (phase) {
    SongCompletionPhase.SEARCHING -> copy(phase = SongCompletionPhase.QUEUED)
    SongCompletionPhase.WAITING, SongCompletionPhase.LISTENING ->
        settled().takeIf { it.phase == SongCompletionPhase.READY } ?: copy(phase = SongCompletionPhase.QUEUED)
    else -> this
}

/**
 * 进度页只露出最近在处理的几首：新开始的排在最上面，做完的往下沉，放不下时最早做完的先离开
 *
 * [previous] 是上一次的排列，还在的歌保持原来的先后，看着才像一条连续的队伍
 */
internal fun feedAfter(previous: List<String>, items: List<SongCompletionItem>, limit: Int): List<String> {
    val phases = items.associate { it.key to it.phase }
    val staying = previous.filter { it in phases }
    val known = staying.toSet()
    val entering = items.filter { it.phase.working && it.key !in known }.map { it.key }.asReversed()
    val feed = (entering + staying).toMutableList()
    while (feed.size > limit) {
        val oldestIdle = feed.indexOfLast { phases[it]?.working != true }
        feed.removeAt(if (oldestIdle >= 0) oldestIdle else feed.lastIndex)
    }
    return feed
}

internal enum class SongCompletionFilter { ALL, READY, ATTENTION, REST }

internal fun SongCompletionItem.matches(filter: SongCompletionFilter): Boolean = when (filter) {
    SongCompletionFilter.ALL -> true
    SongCompletionFilter.READY -> phase == SongCompletionPhase.READY
    SongCompletionFilter.ATTENTION -> phase == SongCompletionPhase.READY && confidentParts() != offered
    SongCompletionFilter.REST -> phase != SongCompletionPhase.READY
}
