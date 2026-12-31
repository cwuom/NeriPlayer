package moe.ouom.neriplayer.platform.lyrics.repository

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import moe.ouom.neriplayer.data.model.lyrics.amll.AmllTtmlSearchResult
import moe.ouom.neriplayer.data.model.lyrics.kugou.KugouSongSearchResult
import moe.ouom.neriplayer.platform.lyrics.LyricLoadFailure
import moe.ouom.neriplayer.platform.search.api.NativeLyricSearchApi
import moe.ouom.neriplayer.platform.search.api.SearchApi
import moe.ouom.neriplayer.platform.youtube.api.client.YouTubeMusicClient
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicSearchResult
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.lyrics.parser.convertPlainLyricsToEntries
import moe.ouom.neriplayer.lyrics.parser.hasEditableLyricWordTiming
import moe.ouom.neriplayer.lyrics.parser.parseNeteaseLyricsAuto
import moe.ouom.neriplayer.lyrics.parser.toEditableLyricsText
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.data.model.music.SongSearchInfo
import moe.ouom.neriplayer.platform.lyrics.matching.editableLyricMatchDomesticSearchQueries
import moe.ouom.neriplayer.platform.lyrics.matching.editableLyricMatchResultComparator
import moe.ouom.neriplayer.platform.lyrics.matching.editableLyricMatchSearchQueries
import moe.ouom.neriplayer.platform.lyrics.matching.editableLyricMatchSourcePriority
import moe.ouom.neriplayer.platform.lyrics.matching.evaluateLyricMatchSupplementalSignals
import moe.ouom.neriplayer.platform.lyrics.matching.hasCollapsedTimedLyricTimeline
import moe.ouom.neriplayer.platform.lyrics.matching.hasLyricMatchSignal
import moe.ouom.neriplayer.platform.lyrics.matching.isExternalLyricDurationCompatible
import moe.ouom.neriplayer.platform.lyrics.matching.isLyricDetailLookupDurationAllowed
import moe.ouom.neriplayer.platform.lyrics.matching.normalizeLyricMatchText
import moe.ouom.neriplayer.platform.lyrics.matching.rankEditableLyricMatches
import moe.ouom.neriplayer.platform.lyrics.matching.sanitizeMatchedEditableLyrics
import moe.ouom.neriplayer.platform.lyrics.matching.scoreAmllSearchResult
import moe.ouom.neriplayer.platform.lyrics.matching.scoreLyricMatchArtist
import moe.ouom.neriplayer.platform.lyrics.matching.scoreLyricMatchDuration
import moe.ouom.neriplayer.platform.lyrics.matching.scoreLyricMatchKeyword
import moe.ouom.neriplayer.platform.lyrics.matching.scoreLyricMatchTitle
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricFormat
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchCandidate
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchConfidence
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchRequest
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchSource
import moe.ouom.neriplayer.data.model.lyrics.matching.RankedEditableLyricMatch

private const val TAG = "EditableLyricsMatcher"
private const val MAX_SOURCE_RESULTS = 5
private const val MAX_DETAIL_RESULTS = 4
private const val MAX_RESULTS = 20
private val matchSourceOrder = listOf(
    EditableLyricMatchSource.KUGOU,
    EditableLyricMatchSource.CLOUD_MUSIC,
    EditableLyricMatchSource.QQ_MUSIC,
    EditableLyricMatchSource.LRCLIB,
    EditableLyricMatchSource.AMLL_TTML,
    EditableLyricMatchSource.YOUTUBE_MUSIC
)

private val domesticLyricSearchLabels = setOf("kugou", "netease", "qq")

class EditableLyricsMatcher(
    private val cloudMusicSearchApi: SearchApi,
    private val qqMusicSearchApi: SearchApi,
    private val kugouLyricsClient: KugouLyricsRepository,
    private val lrcLibClient: LrcLibLyricsRepository,
    private val amllTtmlClient: AmllLyricsRepository,
    private val youtubeMusicClient: YouTubeMusicClient
) {
    suspend fun matchLyrics(request: EditableLyricMatchRequest): List<RankedEditableLyricMatch> {
        val normalizedRequest = request.copy(
            keyword = request.keyword.trim(),
            trackName = request.trackName.trim(),
            artistName = request.artistName.trim()
        )
        if (normalizedRequest.keyword.isBlank()) {
            return emptyList()
        }
        if (normalizedRequest.sources.isEmpty()) {
            return emptyList()
        }

        // 各来源相互独立，并发请求；结果仍按 matchSourceOrder 拼接，保证排序与串行时一致。
        // 来源抛出的取消先包成 Result，全部结束后原样重抛，避免 await 的栈恢复替换异常实例
        val sourceResults = coroutineScope {
            matchSourceOrder
                .filter { it in normalizedRequest.sources }
                .map { source ->
                    async {
                        try {
                            Result.success(searchSource(source, normalizedRequest))
                        } catch (cancellation: CancellationException) {
                            Result.failure(cancellation)
                        }
                    }
                }
                .map { it.await() }
        }
        val candidates = sourceResults.flatMap { it.getOrThrow() }
        val sanitizedCandidates = candidates.map(::sanitizeEditableLyricMatchCandidate)
        val rankedMatches = rankEditableLyricMatches(normalizedRequest, sanitizedCandidates)
        val rankedKeys = rankedMatches.mapTo(HashSet()) { it.candidate.matchIdentityKey() }
        val lowConfidenceMatches = sanitizedCandidates
            .filter {
                it.lyrics.isNotBlank() &&
                    !hasCollapsedTimedLyricTimeline(it.lyrics) &&
                    hasLyricMatchSignal(normalizedRequest, it)
            }
            .filterNot { it.matchIdentityKey() in rankedKeys }
            .map { candidate ->
                val supplementalSignals = evaluateLyricMatchSupplementalSignals(normalizedRequest, candidate)
                RankedEditableLyricMatch(
                    candidate = candidate,
                    score = scoreLyricMatchTitle(normalizedRequest.trackName, candidate.title) +
                        scoreLyricMatchArtist(normalizedRequest.artistName, candidate.artist) +
                        scoreLyricMatchDuration(
                            normalizedRequest.durationMs,
                            candidate.durationMs
                        ) +
                        scoreLyricMatchKeyword(normalizedRequest.keyword, candidate) +
                        supplementalSignals.score +
                        candidate.sourceScore.coerceIn(0, 20),
                    durationDeltaMs = normalizedRequest.durationMs.takeIf { it > 0L }?.let { expected ->
                        candidate.durationMs.takeIf { it > 0L }?.let { actual ->
                            kotlin.math.abs(expected - actual)
                        }
                    },
                    confidence = EditableLyricMatchConfidence.LOW,
                    hasWordTiming = hasEditableLyricWordTiming(candidate.lyrics),
                    timelineFit = supplementalSignals.timelineFit
                )
            }
        NPLogger.d(
            TAG,
            "Editable lyric match ranked: sources=${normalizedRequest.sources.size}, candidates=${candidates.size}, " +
                "ranked=${rankedMatches.size}, lowConfidence=${lowConfidenceMatches.size}, durationMs=${normalizedRequest.durationMs}"
        )
        return (rankedMatches + lowConfidenceMatches)
            .distinctBy { result ->
                result.candidate.matchIdentityKey()
            }
            .sortedWith(
                editableLyricMatchResultComparator(
                    sourceRank = ::editableLyricMatchSourcePriority,
                    sourceFallbackRank = { it.ordinal },
                    preferWordTimed = normalizedRequest.preferWordTimed
                )
            )
            .take(MAX_RESULTS)
    }

    suspend fun matchHighConfidenceLyricsForSource(
        request: EditableLyricMatchRequest,
        source: EditableLyricMatchSource
    ): List<RankedEditableLyricMatch> {
        val normalizedRequest = request.copy(
            keyword = request.keyword.trim(),
            trackName = request.trackName.trim(),
            artistName = request.artistName.trim()
        )
        if (normalizedRequest.keyword.isBlank()) {
            return emptyList()
        }
        if (normalizedRequest.sources.isEmpty()) {
            return emptyList()
        }
        if (source !in normalizedRequest.sources) {
            return emptyList()
        }
        return rankEditableLyricMatches(
            normalizedRequest,
            searchSource(source, normalizedRequest)
                .map(::sanitizeEditableLyricMatchCandidate)
        )
            .filter { it.confidence == EditableLyricMatchConfidence.HIGH }
            .also { NPLogger.d(TAG, "High confidence lyric matches from $source: ${it.size}") }
    }

    private fun EditableLyricMatchCandidate.matchIdentityKey(): String {
        return "${source}:${normalizeLyricMatchText(title)}:${normalizeLyricMatchText(artist)}:${lyrics.hashCode()}"
    }

    private suspend fun searchSource(
        source: EditableLyricMatchSource,
        request: EditableLyricMatchRequest
    ): List<EditableLyricMatchCandidate> {
        return when (source) {
            EditableLyricMatchSource.KUGOU -> searchKugou(request)
            EditableLyricMatchSource.CLOUD_MUSIC -> searchCloudMusic(request)
            EditableLyricMatchSource.QQ_MUSIC -> searchQqMusic(request)
            EditableLyricMatchSource.AMLL_TTML -> searchAmllTtml(request)
            EditableLyricMatchSource.LRCLIB -> searchLrcLib(request)
            EditableLyricMatchSource.YOUTUBE_MUSIC -> searchYouTubeMusic(request)
        }
    }

    private suspend fun searchKugou(request: EditableLyricMatchRequest): List<EditableLyricMatchCandidate> {
        return runSourceSearch("kugou") {
            collectLyricSearchResults(
                label = "kugou",
                request = request,
                key = { it.id }
            ) { query ->
                kugouLyricsClient.searchSongs(query)
            }
                .rankKugouForDetailLookup(request)
                .mapNotNull { song ->
                    val lyricPayload = kugouLyricsClient.getBestLyricPayload(song) ?: return@mapNotNull null
                    EditableLyricMatchCandidate(
                        id = song.id,
                        source = EditableLyricMatchSource.KUGOU,
                        title = song.title,
                        artist = song.artist,
                        album = song.album,
                        durationMs = song.durationMs,
                        lyrics = lyricPayload.lyrics,
                        translatedLyrics = lyricPayload.translatedLyrics,
                        format = resolveLyricFormat(lyricPayload.lyrics),
                        sourceScore = 4
                    )
                }
        }
    }

    private suspend fun searchCloudMusic(request: EditableLyricMatchRequest): List<EditableLyricMatchCandidate> {
        return searchSearchApi(
            request = request,
            api = cloudMusicSearchApi,
            source = EditableLyricMatchSource.CLOUD_MUSIC,
            label = "netease"
        )
    }

    private suspend fun searchQqMusic(request: EditableLyricMatchRequest): List<EditableLyricMatchCandidate> {
        return searchSearchApi(
            request = request,
            api = qqMusicSearchApi,
            source = EditableLyricMatchSource.QQ_MUSIC,
            label = "qq"
        )
    }

    private suspend fun searchSearchApi(
        request: EditableLyricMatchRequest,
        api: SearchApi,
        source: EditableLyricMatchSource,
        label: String
    ): List<EditableLyricMatchCandidate> {
        return runSourceSearch(label) {
            buildList {
                collectLyricSearchResults(
                    label = label,
                    request = request,
                    key = { it.id }
                ) { query ->
                    api.search(query, page = 1)
                }
                    .rankSearchApiForDetailLookup(request)
                    .forEach { searchInfo ->
                        val details = try {
                            if (source == EditableLyricMatchSource.QQ_MUSIC && api is NativeLyricSearchApi) {
                                api.getNativeSongInfo(searchInfo.id)
                            } else {
                                api.getSongInfo(searchInfo.id)
                            }
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            NPLogger.fallback(TAG, "Editable lyric detail failed for $label: id=${searchInfo.id}", error)
                            LyricLoadFailure.note(Unit)
                            return@forEach
                        }
                        val lyric = details.lyric?.takeIf { it.isNotBlank() } ?: return@forEach
                        add(
                            EditableLyricMatchCandidate(
                                id = details.id,
                                source = source,
                                title = details.songName,
                                artist = details.singer,
                                album = details.album,
                                durationMs = parseSearchDurationMs(searchInfo),
                                lyrics = lyric,
                                translatedLyrics = details.translatedLyric,
                                format = resolveLyricFormat(lyric),
                                sourceScore = if (searchInfo.source == MusicPlatform.CLOUD_MUSIC) 4 else 3,
                                coverUrl = details.coverUrl?.takeIf { it.isNotBlank() }
                                    ?: searchInfo.coverUrl?.takeIf { it.isNotBlank() }
                            )
                        )
                    }
            }
        }
    }

    private suspend fun searchAmllTtml(request: EditableLyricMatchRequest): List<EditableLyricMatchCandidate> {
        return runSourceSearch("amll") {
            val results = collectLyricSearchResults(
                label = "amll",
                request = request,
                key = { it.file }
            ) { query ->
                amllTtmlClient.searchLyrics(
                    query = query,
                    trackName = request.trackName,
                    artistName = request.artistName
                )
            }
            results
                .sortedWith(
                    compareByDescending<AmllTtmlSearchResult> {
                        scoreAmllSearchResult(request.trackName, request.artistName, it)
                    }.thenByDescending { it.score }
                )
                .take(MAX_DETAIL_RESULTS)
                .mapNotNull { result ->
                    val lyrics = amllTtmlClient.getLyrics(result) ?: return@mapNotNull null
                    EditableLyricMatchCandidate(
                        id = result.file,
                        source = EditableLyricMatchSource.AMLL_TTML,
                        title = lyrics.title.ifBlank { result.title },
                        artist = lyrics.artists.joinToString("/").ifBlank { result.artist },
                        album = lyrics.album.ifBlank { result.albums.firstOrNull() },
                        durationMs = estimateLyricDurationMs(lyrics.lyrics),
                        lyrics = lyrics.lyrics,
                        format = EditableLyricFormat.TTML,
                        sourceScore = (result.score / 20).coerceIn(0, 10)
                    )
                }
        }
    }

    private suspend fun searchLrcLib(request: EditableLyricMatchRequest): List<EditableLyricMatchCandidate> {
        return runSourceSearch("lrclib") {
            collectLyricSearchResults(
                label = "lrclib",
                request = request,
                key = { "${it.trackName}:${it.artistName}:${it.durationSeconds}" }
            ) { query ->
                lrcLibClient.searchLyricsCandidates(query)
            }
                .take(MAX_SOURCE_RESULTS)
                .mapNotNull { result ->
                    val rawLyric = result.syncedLyrics
                        ?: result.plainLyrics?.let {
                            plainLyricsToEditableLrc(it, result.durationSeconds?.times(1_000L) ?: request.durationMs)
                        }
                        ?: return@mapNotNull null
                    EditableLyricMatchCandidate(
                        id = "${result.trackName}:${result.artistName}:${result.durationSeconds}",
                        source = EditableLyricMatchSource.LRCLIB,
                        title = result.trackName,
                        artist = result.artistName,
                        durationMs = result.durationSeconds?.times(1_000L) ?: 0L,
                        lyrics = rawLyric,
                        format = if (result.syncedLyrics.isNullOrBlank()) {
                            EditableLyricFormat.PLAIN
                        } else {
                            EditableLyricFormat.LRC
                        },
                        sourceScore = if (result.syncedLyrics.isNullOrBlank()) 1 else 4
                    )
                }
        }
    }

    private suspend fun searchYouTubeMusic(request: EditableLyricMatchRequest): List<EditableLyricMatchCandidate> {
        return runSourceSearch("youtube") {
            buildList {
                collectLyricSearchResults(
                    label = "youtube",
                    request = request,
                    key = { it.videoId }
                ) { query ->
                    youtubeMusicClient.search(query, limit = MAX_SOURCE_RESULTS)
                }
                    .rankYouTubeForDetailLookup(request)
                    .forEach { result ->
                        val lyrics = try {
                            youtubeMusicClient.getLyrics(result.videoId)?.lyrics
                                ?.takeIf { it.isNotBlank() }
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            NPLogger.fallback(TAG, "YouTube lyric detail failed: videoId=${result.videoId}", error)
                            LyricLoadFailure.note(instead = null)
                        } ?: return@forEach
                        val editableLyric = if (looksLikeTimedLyric(lyrics)) {
                            lyrics
                        } else {
                            plainLyricsToEditableLrc(
                                lyrics,
                                result.durationMs.takeIf { it > 0L } ?: request.durationMs
                            )
                        }
                        add(
                            EditableLyricMatchCandidate(
                                id = result.videoId,
                                source = EditableLyricMatchSource.YOUTUBE_MUSIC,
                                title = result.title,
                                artist = result.artist,
                                album = result.album.ifBlank { null },
                                durationMs = result.durationMs,
                                lyrics = editableLyric,
                                format = resolveLyricFormat(editableLyric),
                                sourceScore = sourceScoreForYouTubeResult(result),
                                coverUrl = result.coverUrl.takeIf { it.isNotBlank() }
                            )
                        )
                    }
            }
        }
    }

    private suspend fun runSourceSearch(
        label: String,
        block: suspend () -> List<EditableLyricMatchCandidate>
    ): List<EditableLyricMatchCandidate> {
        return try {
            block().also { NPLogger.d(TAG, "Editable lyric source $label returned ${it.size} candidates") }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            NPLogger.fallback(TAG, "Editable lyric match failed for $label", error)
            LyricLoadFailure.note(instead = emptyList())
        }
    }

    private suspend fun <T> collectLyricSearchResults(
        label: String,
        request: EditableLyricMatchRequest,
        key: (T) -> String,
        search: suspend (String) -> List<T>
    ): List<T> {
        val results = linkedMapOf<String, T>()
        val queries = if (label in domesticLyricSearchLabels) {
            editableLyricMatchDomesticSearchQueries(request)
        } else {
            editableLyricMatchSearchQueries(request)
        }
        for (query in queries) {
            val items = try {
                search(query)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                NPLogger.fallback(TAG, "Editable lyric query failed for $label: query=$query", error)
                LyricLoadFailure.note(instead = emptyList())
            }
            items.take(MAX_SOURCE_RESULTS).forEach { item ->
                val resultKey = key(item).ifBlank { "$query:${item.hashCode()}" }
                results.putIfAbsent(resultKey, item)
            }
        }
        return results.values.toList()
    }

    private fun parseSearchDurationMs(searchInfo: SongSearchInfo): Long {
        val parts = searchInfo.duration.trim().split(':')
        if (parts.size !in 2..3) return 0L
        val values = parts.map { it.toLongOrNull() ?: return 0L }
        val seconds = when (values.size) {
            2 -> values[0] * 60L + values[1]
            3 -> values[0] * 3_600L + values[1] * 60L + values[2]
            else -> 0L
        }
        return seconds.takeIf { it > 0L }?.times(1_000L) ?: 0L
    }

    private fun sourceScoreForYouTubeResult(result: YouTubeMusicSearchResult): Int {
        return if (result.durationMs > 0L) 3 else 0
    }

    private fun sanitizeEditableLyricMatchCandidate(
        candidate: EditableLyricMatchCandidate
    ): EditableLyricMatchCandidate {
        val sanitized = sanitizeMatchedEditableLyrics(
            lyrics = candidate.lyrics,
            translatedLyrics = candidate.translatedLyrics,
            title = candidate.title,
            artist = candidate.artist,
            album = candidate.album
        )
        if (sanitized.lyrics == candidate.lyrics && sanitized.translatedLyrics == candidate.translatedLyrics) {
            return candidate
        }
        return candidate.copy(
            lyrics = sanitized.lyrics,
            translatedLyrics = sanitized.translatedLyrics,
            format = resolveLyricFormat(sanitized.lyrics)
        )
    }

}

private fun List<SongSearchInfo>.rankSearchApiForDetailLookup(
    request: EditableLyricMatchRequest
): List<SongSearchInfo> {
    return asSequence()
        .filter { searchInfo ->
            isLyricDetailLookupDurationAllowed(
                expectedDurationMs = request.durationMs,
                candidateDurationMs = parseDurationMs(searchInfo.duration)
            )
        }
        .sortedWith(
            compareByDescending<SongSearchInfo> {
                val candidateDurationMs = parseDurationMs(it.duration)
                request.durationMs > 0L && candidateDurationMs > 0L &&
                    isExternalLyricDurationCompatible(request.durationMs, candidateDurationMs)
            }
                .thenByDescending { scoreLyricMatchTitle(request.trackName, it.songName) }
                .thenByDescending { scoreLyricMatchArtist(request.artistName, it.singer) }
                .thenByDescending { scoreLyricMatchDuration(request.durationMs, parseDurationMs(it.duration)) }
        )
        .take(MAX_DETAIL_RESULTS)
        .toList()
}

private fun List<KugouSongSearchResult>.rankKugouForDetailLookup(
    request: EditableLyricMatchRequest
): List<KugouSongSearchResult> {
    return asSequence()
        .filter { song ->
            isLyricDetailLookupDurationAllowed(
                expectedDurationMs = request.durationMs,
                candidateDurationMs = song.durationMs
            )
        }
        .sortedWith(
            compareByDescending<KugouSongSearchResult> {
                request.durationMs > 0L && it.durationMs > 0L &&
                    isExternalLyricDurationCompatible(request.durationMs, it.durationMs)
            }
                .thenByDescending { scoreLyricMatchTitle(request.trackName, it.title) }
                .thenByDescending { scoreLyricMatchArtist(request.artistName, it.artist) }
                .thenByDescending { scoreLyricMatchDuration(request.durationMs, it.durationMs) }
        )
        .take(MAX_DETAIL_RESULTS)
        .toList()
}

private fun List<YouTubeMusicSearchResult>.rankYouTubeForDetailLookup(
    request: EditableLyricMatchRequest
): List<YouTubeMusicSearchResult> {
    return sortedWith(
        compareByDescending<YouTubeMusicSearchResult> { scoreLyricMatchTitle(request.trackName, it.title) }
            .thenByDescending { scoreLyricMatchArtist(request.artistName, it.artist) }
            .thenByDescending { scoreLyricMatchDuration(request.durationMs, it.durationMs) }
    ).take(2)
}

private fun resolveLyricFormat(rawLyric: String): EditableLyricFormat {
    return when {
        rawLyric.contains(Regex("""<\s*tt(?:\s|>)""", RegexOption.IGNORE_CASE)) -> EditableLyricFormat.TTML
        rawLyric.contains(Regex("""\[\d{1,19},\s*\d{1,19}]""")) -> EditableLyricFormat.YRC
        looksLikeTimedLyric(rawLyric) -> EditableLyricFormat.LRC
        else -> EditableLyricFormat.PLAIN
    }
}

private fun parseDurationMs(value: String): Long {
    val parts = value.trim().split(':')
    if (parts.size !in 2..3) return 0L
    val values = parts.map { it.toLongOrNull() ?: return 0L }
    val seconds = when (values.size) {
        2 -> values[0] * 60L + values[1]
        3 -> values[0] * 3_600L + values[1] * 60L + values[2]
        else -> 0L
    }
    return seconds.takeIf { it > 0L }?.times(1_000L) ?: 0L
}

private fun looksLikeTimedLyric(rawLyric: String): Boolean {
    return rawLyric.contains(Regex("""\[\d{1,3}:\d{2}(?:[.:]\d{1,3})?]"""))
}

private fun plainLyricsToEditableLrc(plainLyrics: String, durationMs: Long): String {
    return convertPlainLyricsToEntries(plainLyrics, durationMs).toEditableLyricsText()
        .ifBlank { plainLyrics }
}

private fun estimateLyricDurationMs(rawLyric: String): Long {
    return runCatching {
        parseNeteaseLyricsAuto(rawLyric).estimatedDurationMs()
    }.getOrDefault(0L)
}

private fun List<LyricEntry>.estimatedDurationMs(): Long {
    return maxOfOrNull { maxOf(it.startTimeMs, it.endTimeMs) } ?: 0L
}
