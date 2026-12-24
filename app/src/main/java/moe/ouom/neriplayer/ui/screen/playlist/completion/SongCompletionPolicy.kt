package moe.ouom.neriplayer.ui.screen.playlist.completion

import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayCoverUrl
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.local.media.isLocalSong
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.isExternalCatalogSong
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchConfidence
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchSource
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.lyrics.parser.hasWordTimedEntries
import moe.ouom.neriplayer.lyrics.parser.parseNeteaseLyricsAuto
import moe.ouom.neriplayer.platform.completion.CompletedLyrics
import moe.ouom.neriplayer.platform.completion.SongCompletionQuery

internal fun SongItem.isVideoSong(): Boolean = playbackSourceKey() == "bili"

/** 本地文件归词图管理写进文件里；音乐服务器和模组的歌由各自的来源管 */
internal fun List<SongItem>.completable(): List<SongItem> = filter { !it.isLocalSong() && !it.isExternalCatalogSong() }

internal fun List<SongItem>.inScope(scope: SongCompletionScope): List<SongItem> = when (scope) {
    SongCompletionScope.BILIBILI -> filter(SongItem::isVideoSong)
    SongCompletionScope.ALL_ONLINE -> this
}

/** 歌单里没有 B 站歌曲时，只剩全部在线歌曲可选 */
internal fun SongCompletionOptions.fitting(songs: List<SongItem>): SongCompletionOptions =
    if (songs.none(SongItem::isVideoSong)) copy(scope = SongCompletionScope.ALL_ONLINE) else this

/** 平台自己的歌名和歌手是准的，只有视频标题需要换 */
internal fun wantedParts(song: SongItem, options: SongCompletionOptions): Set<SongCompletionPart> =
    SongCompletionPart.entries.filterTo(LinkedHashSet()) { it in options.parts && song.wants(it, options.redo) }

private fun SongItem.wants(part: SongCompletionPart, redo: Boolean): Boolean = when (part) {
    SongCompletionPart.NAMES -> isVideoSong() && (redo || customName.isMissing())
    SongCompletionPart.COVER -> wantsCover(redo)
    SongCompletionPart.LYRICS -> redo || matchedLyric.isMissing()
}

private fun String?.isMissing(): Boolean = isNullOrBlank()

/** 这些歌照现在的选项有没有事可做；没有视频时，只勾着歌名等于什么都没勾 */
internal fun SongCompletionOptions.worksOn(songs: List<SongItem>): Boolean =
    songs.isNotEmpty() && (parts - SongCompletionPart.NAMES).isNotEmpty() ||
        SongCompletionPart.NAMES in parts && songs.any(SongItem::isVideoSong)

/** 视频截图不算封面 */
private fun SongItem.wantsCover(redo: Boolean): Boolean =
    if (isVideoSong()) redo || customCoverUrl.isMissing() else customCoverUrl.isMissing() && coverUrl.isMissing()

/** 重新找时照视频原来的标题找，上次可能就是认错了 */
internal fun completionQuery(song: SongItem, redo: Boolean): SongCompletionQuery =
    if (redo && song.isVideoSong()) song.queryBy(song.originalName ?: song.name, song.originalArtist ?: song.artist)
    else song.queryBy(song.displayName(), song.displayArtist())

private fun SongItem.queryBy(title: String, artist: String) = SongCompletionQuery(title, artist, durationMs, isVideoSong())

/** 歌曲已有的歌词只有行时间时，拿去对逐字；自带逐字的不动 */
internal fun ownUntimedLyrics(song: SongItem): CompletedLyrics? {
    val lyrics = song.matchedLyric?.takeIf(String::isNotBlank) ?: return null
    val entries = parseNeteaseLyricsAuto(lyrics)
    return if (entries.isEmpty() || entries.hasWordTimedEntries()) null else song.ownLyrics(lyrics)
}

private fun SongItem.ownLyrics(lyrics: String) = CompletedLyrics(
    lyrics = lyrics,
    translatedLyrics = matchedTranslatedLyric,
    source = if (matchedLyricSource == MusicPlatform.QQ_MUSIC) EditableLyricMatchSource.QQ_MUSIC else EditableLyricMatchSource.CLOUD_MUSIC,
    sourceSongId = matchedSongId.orEmpty(),
    title = displayName(),
    artist = displayArtist(),
    coverUrl = null,
    confidence = EditableLyricMatchConfidence.HIGH,
    hasWordTiming = false,
    timelineFits = true,
    romanizedLyrics = matchedRomanizedLyric
)

/** 歌词那边也能给封面，所以曲库没有封面时，只要封面也得找 */
internal val SongCompletionItem.looksUpLyrics: Boolean
    get() = SongCompletionPart.LYRICS in wanted && !timesOwnLyrics || SongCompletionPart.COVER in wanted && track?.coverUrl == null

/** 有把握的部分直接勾上，其余留给用户核对 */
internal fun SongCompletionItem.confidentParts(): Set<SongCompletionPart> = offered.filterTo(LinkedHashSet()) { isConfident(it) }

private fun SongCompletionItem.isConfident(part: SongCompletionPart): Boolean = when (part) {
    SongCompletionPart.NAMES -> sameSong
    SongCompletionPart.COVER -> sameSong && hasConfidentCover
    SongCompletionPart.LYRICS -> hasConfidentLyrics()
}

private val SongCompletionItem.sameSong: Boolean get() = track?.confidence == EditableLyricMatchConfidence.HIGH

private val SongCompletionItem.hasConfidentCover: Boolean
    get() = track?.coverUrl != null || coverLyrics?.confidence == EditableLyricMatchConfidence.HIGH

/** 和歌声对上了就是最可靠的证据；听过却对不上的，来源再像也不要 */
private fun SongCompletionItem.hasConfidentLyrics(): Boolean = when {
    timed != null -> true
    timing is SongLyricTiming.NoMatch -> false
    else -> sameSong && chosenLyrics?.fits == true
}

private val CompletedLyrics.fits: Boolean get() = timelineFits && confidence == EditableLyricMatchConfidence.HIGH

/** 几部分里最没把握的那一个 */
internal fun SongCompletionItem.shownConfidence(): EditableLyricMatchConfidence = minOf(orSure(track?.confidence), orSure(lyricsConfidence()))

/** 歌词和歌声对上过就不用再看它 */
private fun SongCompletionItem.lyricsConfidence(): EditableLyricMatchConfidence? =
    if (SongCompletionPart.LYRICS in offered && timed == null) chosenLyrics?.confidence else null

private fun orSure(confidence: EditableLyricMatchConfidence?): EditableLyricMatchConfidence = confidence ?: EditableLyricMatchConfidence.HIGH

/** 找完以后落到哪一步 */
internal fun SongCompletionItem.settled(): SongCompletionItem = copy(
    phase = if (offered.isEmpty()) SongCompletionPhase.NO_MATCH else SongCompletionPhase.READY,
    selected = confidentParts(),
    refreshing = false
)

/** 换了一首以后，有能补的就算找到了 */
internal fun SongCompletionItem.readyIfOffered(): SongCompletionItem =
    if (offered.isEmpty()) this else copy(phase = SongCompletionPhase.READY)

/** 中途停下：已经找到的照样可以核对，只是没有听过；别的回到没开始的样子 */
internal fun SongCompletionItem.interrupted(): SongCompletionItem = when (phase) {
    SongCompletionPhase.SEARCHING -> copy(phase = SongCompletionPhase.QUEUED)
    SongCompletionPhase.WAITING, SongCompletionPhase.LISTENING ->
        settled().takeIf { it.phase == SongCompletionPhase.READY } ?: copy(phase = SongCompletionPhase.QUEUED)
    else -> this
}

/** 处理过程中的排列：手上的几首在最上面，做完的往下沉，还没轮到的留在最后 */
internal fun SongCompletionSession.liveItems(): List<SongCompletionItem> {
    val byKey = items.associateBy { it.key }
    val (working, rested) = recent.mapNotNull(byKey::get).partition { it.phase.working }
    val moved = recent.toHashSet()
    return working + rested + items.filter { it.key !in moved }
}

/** 这一类里现在有哪些歌；处理过程中也能看，有了结果才归类 */
internal fun SongCompletionSession.itemsIn(filter: SongCompletionFilter): List<SongCompletionItem> =
    (if (busy) liveItems() else items).filter { lists(it, filter) }

internal fun SongCompletionSession.countIn(filter: SongCompletionFilter): Int = items.count { lists(it, filter) }

private fun SongCompletionSession.lists(item: SongCompletionItem, filter: SongCompletionFilter): Boolean =
    item.matches(filter) && (filter == SongCompletionFilter.ALL || !busy || !item.phase.pending)

internal fun SongCompletionItem.matches(filter: SongCompletionFilter): Boolean = when (filter) {
    SongCompletionFilter.ALL -> true
    SongCompletionFilter.READY -> phase == SongCompletionPhase.READY
    SongCompletionFilter.ATTENTION -> hasOtherTracks || phase == SongCompletionPhase.READY && confidentParts() != offered
    SongCompletionFilter.REST -> !reviewable
}

internal fun SongItem.shownCover(): String? = displayCoverUrl() ?: coverUrl

/** 最多五张，再多就叠得看不清了 */
internal fun List<SongCompletionItem>.finishedCovers(): List<String> = asSequence()
    .filter { it.phase == SongCompletionPhase.SAVED }
    .mapNotNull { item -> item.newCoverUrl?.takeIf { SongCompletionPart.COVER in item.selected } ?: item.song.shownCover() }
    .filter(String::isNotBlank)
    .distinct()
    .take(5)
    .toList()
