package moe.ouom.neriplayer.core.player.resolver.netease

import moe.ouom.neriplayer.data.model.bilibili.search.SearchVideoItem
import moe.ouom.neriplayer.data.model.bilibili.video.VideoBasicInfo
import moe.ouom.neriplayer.data.model.bilibili.video.VideoPage
import moe.ouom.neriplayer.data.model.playback.PlaybackUrlCandidate
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.core.player.url.inferBiliQualityKey
import moe.ouom.neriplayer.data.model.bilibili.playback.BiliAudioStreamInfo
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.BiliStoredPlaybackIds
import kotlin.math.absoluteValue

internal const val NETEASE_AUTO_SOURCE_SEARCH_LIMIT = 6
internal const val NETEASE_AUTO_SOURCE_MIN_ACCEPT_SCORE = 70
private const val NETEASE_AUTO_SOURCE_FALLBACK_LIMIT = 2
private val autoSourceCacheKeyRegex = Regex("bili-auto-(BV[A-Za-z0-9]+)-([0-9]+)-.+")
private val autoSourceCacheKeyUnsafeRegex = Regex("[^A-Za-z0-9_.-]+")
private val autoSourceNonTextRegex = Regex("[^\\p{L}\\p{N}]+")
private val autoSourceWhitespaceRegex = Regex("\\s+")

internal suspend fun selectNeteaseBiliSources(
    queries: List<String>,
    deferAlternates: Boolean = false,
    failedCandidate: String? = null,
    rankedCandidates: suspend (String) -> List<SearchVideoItem>,
    resolve: suspend (SearchVideoItem) -> SongUrlResult.Success?
): SongUrlResult.Success? {
    val visitedCandidates = mutableSetOf<String>()
    failedCandidate?.let(visitedCandidates::add)
    val fallbackLimit = if (failedCandidate == null) {
        NETEASE_AUTO_SOURCE_FALLBACK_LIMIT
    } else {
        NETEASE_AUTO_SOURCE_FALLBACK_LIMIT - 1
    }
    var primaryResult: SongUrlResult.Success? = null
    val fallbackResults = mutableListOf<PlaybackUrlCandidate>()

    for (query in queries) {
        val candidates = rankedCandidates(query)

        for (candidate in candidates) {
            val candidateKey = candidate.bvid.ifBlank { candidate.aid.toString() }
            if (!visitedCandidates.add(candidateKey)) continue

            val result = resolve(candidate)
            if (result == null) continue
            if (deferAlternates) return result.copy(deferredNeteaseAutoBiliCandidateId = candidateKey)
            if (primaryResult == null) {
                primaryResult = result
            } else {
                fallbackResults += result.toPlaybackUrlCandidate()
                if (fallbackResults.size >= fallbackLimit) {
                    return primaryResult.copy(fallbackCandidates = fallbackResults)
                }
            }
        }
    }

    primaryResult?.let { result ->
        return result.copy(fallbackCandidates = fallbackResults)
    }

    return null
}

private fun SongUrlResult.Success.toPlaybackUrlCandidate(): PlaybackUrlCandidate {
    return PlaybackUrlCandidate(
        url = url,
        candidateUrls = candidateUrls,
        mimeType = mimeType,
        expectedContentLength = expectedContentLength,
        audioInfo = audioInfo,
        representationIdentity = representationIdentity,
        cacheKeyOverride = cacheKeyOverride
    )
}

internal fun buildNeteaseAutoSourceQueries(song: SongItem): List<String> {
    val title = (song.originalName ?: song.name).trim()
    val artist = (song.originalArtist ?: song.artist).trim()
    return listOf(
        "$title $artist",
        "$artist $title",
        title
    ).map(::normalizeAutoSourceQuery)
        .filter { it.isNotBlank() }
        .distinct()
}

internal fun buildNeteaseAutoBiliCacheKey(
    bvid: String,
    cid: Long,
    selectedStream: BiliAudioStreamInfo
): String {
    val bvidPart = sanitizeNeteaseAutoBiliCacheKeyPart(bvid)
    val streamPart = selectedStream.id
        ?.let { "id-$it" }
        ?: selectedStream.qualityTag
            ?.trim()
            ?.lowercase()
            ?.takeIf { it.isNotBlank() }
            ?.let { "tag-${sanitizeNeteaseAutoBiliCacheKeyPart(it)}" }
        ?: "quality-${inferBiliQualityKey(selectedStream)}-${selectedStream.bitrateKbps}"
    return "bili-auto-$bvidPart-$cid-$streamPart"
}

/** 换源后实际在放的视频，从 [buildNeteaseAutoBiliCacheKey] 给出的键里读回来；别的键返回 null */
internal fun neteaseAutoBiliIdsOrNull(cacheKey: String): BiliStoredPlaybackIds? {
    val (bvid, cid) = autoSourceCacheKeyRegex.matchEntire(cacheKey)?.destructured ?: return null
    return cid.toLongOrNull()?.let { BiliStoredPlaybackIds(bvid, it) }
}

private fun sanitizeNeteaseAutoBiliCacheKeyPart(value: String): String {
    return autoSourceCacheKeyUnsafeRegex
        .replace(value.trim(), "_")
        .trim('_')
        .ifBlank { "unknown" }
}

internal data class BiliAutoSourcePageMatch(
    val page: VideoPage,
    val score: Int
)

internal fun selectNeteaseAutoBiliPage(
    song: SongItem,
    candidate: SearchVideoItem,
    videoInfo: VideoBasicInfo
): BiliAutoSourcePageMatch? {
    val candidateScore = scoreNeteaseAutoBiliCandidate(song, candidate)
    return videoInfo.pages
        .filter { it.cid > 0L }
        .map { page ->
            val pageScore = scoreNeteaseAutoBiliText(
                song = song,
                title = "${page.part} ${videoInfo.title}",
                author = videoInfo.ownerName,
                durationSec = page.durationSec
            )
            BiliAutoSourcePageMatch(
                page = page,
                score = candidateScore + pageScore
            )
        }
        .maxByOrNull { it.score }
}

internal fun scoreNeteaseAutoBiliCandidate(
    song: SongItem,
    candidate: SearchVideoItem
): Int {
    return scoreNeteaseAutoBiliText(
        song = song,
        title = candidate.titlePlain,
        author = candidate.author,
        durationSec = candidate.durationSec
    )
}

internal fun scoreNeteaseAutoBiliText(
    song: SongItem,
    title: String,
    author: String,
    durationSec: Int
): Int {
    val songTitle = song.originalName ?: song.name
    val songArtist = song.originalArtist ?: song.artist
    val normalizedTitle = normalizeAutoSourceText(title)
    val normalizedAuthor = normalizeAutoSourceText(author)
    val titleHit = containsAutoSourceText(normalizedTitle, songTitle)
    val artistHit = containsAutoSourceText(normalizedTitle, songArtist) ||
        containsAutoSourceText(normalizedAuthor, songArtist)

    var score = 0
    if (titleHit) {
        score += 55
    } else {
        score += tokenOverlapScore(normalizedTitle, songTitle)
    }
    if (songArtist.isNotBlank() && artistHit) {
        score += 25
    }
    score += durationSimilarityScore(song.durationMs, durationSec)
    return score
}

internal fun durationFilterForBiliSearch(durationMs: Long): Int {
    val durationSec = (durationMs / 1000L).toInt()
    return when {
        durationSec <= 0 -> 0
        durationSec < 10 * 60 -> 1
        durationSec < 30 * 60 -> 2
        durationSec < 60 * 60 -> 3
        else -> 4
    }
}

private fun durationSimilarityScore(originalDurationMs: Long, candidateDurationSec: Int): Int {
    if (originalDurationMs <= 0L || candidateDurationSec <= 0) return 0

    val candidateDurationMs = candidateDurationSec * 1000L
    val diffMs = (candidateDurationMs - originalDurationMs).absoluteValue
    return when {
        diffMs <= 8_000L -> 30
        diffMs <= 20_000L -> 22
        diffMs <= 45_000L -> 12
        candidateDurationMs > originalDurationMs * 2 -> -15
        else -> 0
    }
}

private fun containsAutoSourceText(normalizedText: String, rawNeedle: String): Boolean {
    val needle = compactAutoSourceText(rawNeedle)
    if (needle.length < 2) return false
    return normalizedText.replace(" ", "").contains(needle)
}

private fun tokenOverlapScore(normalizedText: String, rawNeedle: String): Int {
    val tokens = normalizeAutoSourceText(rawNeedle)
        .split(' ')
        .filter { it.length >= 2 }
    if (tokens.isEmpty()) return 0

    val hits = tokens.count { normalizedText.contains(it) }
    return when {
        hits == tokens.size -> 35
        hits > 0 -> 18
        else -> 0
    }
}

private fun normalizeAutoSourceQuery(value: String): String {
    return autoSourceWhitespaceRegex
        .replace(value.trim(), " ")
        .trim()
}

private fun normalizeAutoSourceText(value: String): String {
    return autoSourceWhitespaceRegex
        .replace(autoSourceNonTextRegex.replace(value.lowercase(), " "), " ")
        .trim()
}

private fun compactAutoSourceText(value: String): String {
    return normalizeAutoSourceText(value).replace(" ", "")
}
