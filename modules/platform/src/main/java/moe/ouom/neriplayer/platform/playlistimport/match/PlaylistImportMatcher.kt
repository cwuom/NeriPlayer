package moe.ouom.neriplayer.platform.playlistimport.match

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.bilibili.search.SearchVideoItem
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.buildBiliSongAlbum
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportEntry
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportReading

/** 匹配要用到的搜索入口，抽成接口方便替换与测试 */
interface PlaylistImportSearchSources {
    suspend fun searchNetease(keyword: String): List<SongItem>
    suspend fun searchBili(keyword: String): List<SearchVideoItem>
    suspend fun loadNeteaseSongs(ids: List<Long>): List<SongItem>
    /** [page] 是多 P 视频里要的那一 P（从 1 数），null 取第一 P */
    suspend fun loadBiliVideo(bvid: String, page: Int?): SongItem?

    /** QQ 音乐只用来查歌曲信息，拿到歌名歌手后仍然去网易云和 B 站找音源 */
    suspend fun loadQQSong(mid: String): PlaylistImportEntry?
}

private const val TAG = "PlaylistImportMatcher"
private const val MATCH_PARALLELISM = 3
private const val NETEASE_DETAIL_CHUNK = 200
private const val MAX_CANDIDATES_PER_SOURCE = 6
private const val NETEASE_RETRY_DELAY_MS = 1_200L

/** 网易云连续失败这么多次就认定被限流，本轮剩下的歌直接走 B 站，不再逐首等超时 */
private const val NETEASE_FAILURE_LIMIT = 5

/**
 * 逐首匹配：先搜网易云，没有或分数不够再搜 B 站。
 *
 * [pacingMs] 是每次搜索后的停顿，匿名搜索太密会被网易云风控。
 */
class PlaylistImportMatcher(
    private val sources: PlaylistImportSearchSources,
    private val pacingMs: Long = 160L
) {
    private val neteaseFailures = AtomicInteger(0)

    suspend fun match(
        entries: List<PlaylistImportEntry>,
        onResult: suspend (index: Int, result: ImportMatchResult) -> Unit
    ) = coroutineScope {
        neteaseFailures.set(0)
        val directSongs = loadDirectNeteaseSongs(entries)
        val gate = Semaphore(MATCH_PARALLELISM)
        entries.mapIndexed { index, entry ->
            launch { gate.withPermit { onResult(index, matchEntry(entry, directSongs)) } }
        }.joinAll()
    }

    suspend fun matchEntry(
        rawEntry: PlaylistImportEntry,
        directSongs: Map<Long, SongItem> = emptyMap()
    ): ImportMatchResult {
        directCandidate(rawEntry, directSongs)?.let { return ImportMatchResult(rawEntry, it, listOf(it)) }
        val entry = rawEntry.qqSongMid
            ?.let { mid -> guarded("qq song") { sources.loadQQSong(mid) } }
            ?.copy(raw = rawEntry.raw)
            ?: rawEntry
        if (entry.title.isBlank()) return ImportMatchResult(entry, best = null)
        val netease = searchNeteaseCandidates(entry)
        val bestNetease = netease?.firstOrNull()
        if (bestNetease != null && bestNetease.score >= IMPORT_NETEASE_ACCEPT_SCORE) {
            return ImportMatchResult(entry, bestNetease, netease.orEmpty())
        }
        val bili = searchBiliCandidates(entry)
        val best = pickBestCandidate(bestNetease, bili?.firstOrNull())
        val others = (netease.orEmpty() + bili.orEmpty()).filter { it !== best }.sortedByDescending { it.score }
        return ImportMatchResult(
            entry = entry,
            best = best,
            candidates = listOfNotNull(best) + others,
            neteaseUnavailable = netease == null,
            biliUnavailable = bili == null
        )
    }

    private suspend fun loadDirectNeteaseSongs(entries: List<PlaylistImportEntry>): Map<Long, SongItem> {
        val ids = entries.mapNotNull { it.neteaseSongId }.distinct()
        return ids.chunked(NETEASE_DETAIL_CHUNK).flatMap { chunk ->
            guarded("netease detail") { sources.loadNeteaseSongs(chunk) }.orEmpty()
        }.associateBy { it.id }
    }

    private suspend fun directCandidate(
        entry: PlaylistImportEntry,
        directSongs: Map<Long, SongItem>
    ): ImportMatchCandidate? {
        val netease = entry.neteaseSongId?.let(directSongs::get)
        val song = entry.resolvedSong
            ?: netease
            ?: entry.biliBvid?.let { bvid -> guarded("bili video") { sources.loadBiliVideo(bvid, entry.biliPage) } }
        return song?.let {
            ImportMatchCandidate(
                song = it,
                source = if (it.isNeteaseSource()) ImportMatchSource.NETEASE else ImportMatchSource.BILIBILI,
                score = 100,
                reading = PlaylistImportReading(it.name, it.artist),
                direct = true
            )
        }
    }

    /** 返回 null 表示网易云这次没搜成，空列表表示搜到了但没有像样的结果 */
    private suspend fun searchNeteaseCandidates(entry: PlaylistImportEntry): List<ImportMatchCandidate>? {
        val first = searchNetease(entry.query) ?: return null
        val ranked = rankNeteaseCandidates(entry, first)
        val fallbackQuery = importFallbackQuery(entry)
        if (fallbackQuery == null || (ranked.firstOrNull()?.score ?: 0) >= IMPORT_NETEASE_ACCEPT_SCORE) {
            return ranked
        }
        val second = searchNetease(fallbackQuery) ?: return ranked
        return rankNeteaseCandidates(entry, first + second)
    }

    private suspend fun searchNetease(keyword: String): List<SongItem>? {
        if (neteaseFailures.get() >= NETEASE_FAILURE_LIMIT) return null
        repeat(2) { attempt ->
            val songs = guarded("netease search") { sources.searchNetease(keyword) }
            if (songs != null) {
                neteaseFailures.set(0)
                delay(pacingMs)
                return songs
            }
            if (attempt == 0) delay(NETEASE_RETRY_DELAY_MS.coerceAtMost(pacingMs * 8))
        }
        neteaseFailures.incrementAndGet()
        return null
    }

    private fun rankNeteaseCandidates(entry: PlaylistImportEntry, songs: List<SongItem>): List<ImportMatchCandidate> {
        return songs.distinctBy { it.id }.mapIndexed { index, song ->
            val match = scoreImportTrack(entry, ImportTrackCandidate(song.name, song.artist, song.album, song.durationMs))
            // 搜索结果靠前的更可能是原唱热门版本，同分时优先
            val rankBonus = (2 - index).coerceAtLeast(0)
            val score = (match.score + rankBonus).coerceAtMost(match.ceiling)
            ImportMatchCandidate(song, ImportMatchSource.NETEASE, score, match.reading)
        }.keepBest()
    }

    private suspend fun searchBiliCandidates(entry: PlaylistImportEntry): List<ImportMatchCandidate>? {
        val videos = guarded("bili search") {
            sources.searchBili(entry.query).ifEmpty {
                if (entry.artist.isBlank()) emptyList() else sources.searchBili(entry.title)
            }
        } ?: return null
        delay(pacingMs)
        return videos.distinctBy { it.aid }.map { video ->
            val match = scoreImportBiliVideo(entry, video)
            ImportMatchCandidate(video.toImportSongItem(), ImportMatchSource.BILIBILI, match.score, match.reading)
        }.keepBest()
    }

    /** 分数很低的也留着，没匹配上的歌还能让用户自己从里面挑 */
    private fun List<ImportMatchCandidate>.keepBest(): List<ImportMatchCandidate> {
        return sortedByDescending { it.score }.take(MAX_CANDIDATES_PER_SOURCE)
    }

    private suspend fun <T> guarded(label: String, block: suspend () -> T): T? {
        return try {
            block()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            NPLogger.w(TAG, "$label failed: ${error.javaClass.simpleName} ${error.message}")
            null
        }
    }
}

/** B 站够格就用 B 站，否则退回分数偏低的网易云候选，两边都不像才算没匹配上 */
internal fun pickBestCandidate(
    netease: ImportMatchCandidate?,
    bili: ImportMatchCandidate?
): ImportMatchCandidate? {
    return when {
        bili != null && bili.score >= IMPORT_BILI_ACCEPT_SCORE -> bili
        netease != null && netease.score >= IMPORT_MIN_CANDIDATE_SCORE -> netease
        else -> bili?.takeIf { it.score >= IMPORT_MIN_CANDIDATE_SCORE }
    }
}

/** 第一次搜不到时去掉歌名里的括号和多余歌手再搜一次；和原关键词一样就不必重搜 */
internal fun importFallbackQuery(entry: PlaylistImportEntry): String? {
    val title = importTitleCore(entry.title)
    val artist = splitImportArtists(entry.artist).firstOrNull().orEmpty()
    val query = listOf(title, artist).filter { it.isNotBlank() }.joinToString(" ")
    return query.takeIf { it.isNotBlank() && normalizeImportText(it) != normalizeImportText(entry.query) }
}

internal fun SearchVideoItem.toImportSongItem(): SongItem = SongItem(
    id = aid,
    name = titlePlain,
    artist = author,
    album = buildBiliSongAlbum(bvid = bvid),
    albumId = 0L,
    durationMs = durationSec * 1_000L,
    coverUrl = coverUrl,
    channelId = "bilibili",
    audioId = aid.toString()
)
