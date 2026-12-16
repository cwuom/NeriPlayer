package moe.ouom.neriplayer.platform.playlistimport.match

import kotlin.math.abs
import kotlin.math.roundToInt
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportEntry
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportReading

/** 曲库平台（网易云、QQ 音乐）搜索结果里用来打分的字段 */
data class ImportTrackCandidate(
    val title: String,
    val artist: String,
    val album: String = "",
    val durationMs: Long = 0L
)

/** [reading] 是得分最高的那种读法，导入时按它展示歌名歌手 */
data class ImportMatchScore(
    val score: Int,
    val reading: PlaylistImportReading,
    /** 候选和这种读法的版本标记不一致，分数已经被压在 [IMPORT_VERSION_MISMATCH_CEILING] 以内 */
    val versionMismatch: Boolean = false,
    /** 要找的歌手在候选里完全没出现，分数已经被压在 [IMPORT_UNCONFIRMED_ARTIST_CEILING] 以内 */
    val artistUnconfirmed: Boolean = false
) {
    /** 再叠加别的加分时用的上限 */
    val ceiling: Int
        get() = minOf(
            if (versionMismatch) IMPORT_VERSION_MISMATCH_CEILING else 100,
            if (artistUnconfirmed) IMPORT_UNCONFIRMED_ARTIST_CEILING else 100
        )
}

private const val TITLE_WEIGHT = 62.0
private const val ARTIST_WEIGHT = 38.0
private const val TITLE_ONLY_CEILING = 80.0
private const val FREE_TEXT_FULL_SCORE = 96.0
private const val PRIMARY_READING_BONUS = 2
private const val VERSION_MISMATCH_TITLE_SIMILARITY = 0.45
private const val MIN_CONTAINMENT_RATIO = 0.6

/**
 * 给曲库候选打 0..100 分。
 *
 * 候选没写歌手，或者写的是别人，总分封顶在 [IMPORT_UNCONFIRMED_ARTIST_CEILING]。
 *
 * 歌名占大头：同名不同歌手只有 62 分，过不了自动采用的门槛，避免把翻唱当原唱；
 * 版本标记（现场、伴奏、翻唱、女声版…）不一致时歌名相似度被压到 0.45，
 * 并且加完时长、专辑分之后总分封顶在 [IMPORT_VERSION_MISMATCH_CEILING]：
 * 够不着网易云的采用线，会接着去 B 站找原曲，实在没有才作为「待确认」留给用户。
 */
fun scoreImportTrack(entry: PlaylistImportEntry, candidate: ImportTrackCandidate): ImportMatchScore {
    val adjustment = durationAdjustment(entry.durationMs, candidate.durationMs) +
        albumAdjustment(entry.album, candidate.album)
    return entry.readings.mapIndexed { index, reading ->
        val base = scoreReading(reading, candidate) + if (index == 0) PRIMARY_READING_BONUS else 0
        val mismatch = reading.wantedVersions() != importVersionMarkers(candidate.title)
        val unrated = ImportMatchScore(0, reading, mismatch, artistUnconfirmed = lacksImportArtist(reading, candidate))
        unrated.copy(score = (base + adjustment).roundToInt().coerceIn(0, unrated.ceiling))
    }.maxBy { it.score }
}

/** 「晴天 - 周杰伦 (Live)」把版本写在歌手后面，也是在点名要这个版本 */
private fun PlaylistImportReading.wantedVersions(): Set<Int> = importWantedVersionMarkers(title, artist)

private fun scoreReading(reading: PlaylistImportReading, candidate: ImportTrackCandidate): Double {
    if (reading.artist.isBlank()) return scoreTitleOnlyReading(reading.title, candidate)
    val title = importTitleSimilarity(reading.title, candidate.title, reading.wantedVersions())
    val artist = importArtistSimilarity(reading.artist, candidate.artist)
    return TITLE_WEIGHT * title + ARTIST_WEIGHT * artist
}

/** 没写歌手的一行可能是「歌名 歌手」连写，按候选的歌名把它拆开再比歌手 */
private fun scoreTitleOnlyReading(text: String, candidate: ImportTrackCandidate): Double {
    val titleOnly = TITLE_ONLY_CEILING * importTitleSimilarity(text, candidate.title)
    val query = normalizeImportText(text).compact()
    val candidateTitle = importTitleCore(candidate.title).compact()
    if (candidateTitle.length < 2 || query.length <= candidateTitle.length || !query.contains(candidateTitle)) {
        return titleOnly
    }
    if (importVersionMarkers(text) != importVersionMarkers(candidate.title)) return titleOnly
    val remainder = query.replaceFirst(candidateTitle, "")
    val artists = splitImportArtists(candidate.artist).map { it.compact() }.filter { it.length >= 2 }
    val artistExplainsRemainder = artists.any { remainder.contains(it) || (remainder.length >= 2 && it.contains(remainder)) }
    return if (artistExplainsRemainder) maxOf(titleOnly, FREE_TEXT_FULL_SCORE) else titleOnly
}

internal fun importTitleSimilarity(
    expected: String,
    candidate: String,
    wantedVersions: Set<Int> = importVersionMarkers(expected)
): Double {
    val expectedFull = normalizeImportText(expected).compact()
    val candidateFull = normalizeImportText(candidate).compact()
    if (expectedFull.isEmpty() || candidateFull.isEmpty()) return 0.0
    if (expectedFull == candidateFull) return 1.0
    val sameVersion = wantedVersions == importVersionMarkers(candidate)
    val expectedCore = importTitleCore(expected).compact()
    val candidateCore = importTitleCore(candidate).compact()
    if (expectedCore == candidateCore) return if (sameVersion) 0.97 else VERSION_MISMATCH_TITLE_SIMILARITY
    val shorter = minOf(expectedCore.length, candidateCore.length)
    val longer = maxOf(expectedCore.length, candidateCore.length)
    val ratio = shorter.toDouble() / longer
    val contained = shorter >= 2 && ratio >= MIN_CONTAINMENT_RATIO &&
        (expectedCore.contains(candidateCore) || candidateCore.contains(expectedCore))
    val similarity = if (contained) 0.5 + 0.35 * ratio else bigramSimilarity(expectedCore, candidateCore) * 0.8
    return if (sameVersion) similarity else similarity * 0.8
}

internal fun importArtistSimilarity(expected: String, candidate: String): Double {
    val expectedArtists = splitImportArtists(expected)
    val candidateArtists = splitImportArtists(candidate)
    if (expectedArtists.isEmpty()) return 0.0
    if (candidateArtists.isEmpty()) return 0.3
    val matched = expectedArtists.count { artist -> candidateArtists.any { isSameImportArtist(artist, it) } }
    return when {
        matched == expectedArtists.size -> 1.0
        matched > 0 && candidateArtists.any { isSameImportArtist(expectedArtists.first(), it) } -> 0.9
        matched > 0 -> 0.75
        else -> 0.0
    }
}

/**
 * 写明了歌手，候选里却一个都对不上。没署名的多是私人上传的翻录，署了别人的多是翻唱，
 * 歌名、时长、专辑再像也不能直接采用。
 */
private fun lacksImportArtist(reading: PlaylistImportReading, candidate: ImportTrackCandidate): Boolean {
    val expected = splitImportArtists(reading.artist)
    val actual = splitImportArtists(candidate.artist)
    return expected.isNotEmpty() && expected.none { artist -> actual.any { isSameImportArtist(artist, it) } }
}

/** 「周杰伦」与「周杰伦 Jay Chou」算同一个人；两个字以下不做包含判断 */
private fun isSameImportArtist(left: String, right: String): Boolean {
    val a = left.compact()
    val b = right.compact()
    if (a == b) return true
    val shorter = minOf(a.length, b.length)
    if (shorter >= 2 && (a.contains(b) || b.contains(a))) return true
    return shorter >= 4 && bigramSimilarity(a, b) >= 0.8
}

private fun durationAdjustment(expectedMs: Long, candidateMs: Long): Double {
    if (expectedMs <= 0L || candidateMs <= 0L) return 0.0
    val deltaMs = abs(expectedMs - candidateMs)
    return when {
        deltaMs <= 3_000L -> 4.0
        deltaMs <= 8_000L -> 2.0
        deltaMs <= 15_000L -> 0.0
        deltaMs <= 30_000L -> -6.0
        else -> -14.0
    }
}

private fun albumAdjustment(expected: String, candidate: String): Double {
    val expectedAlbum = normalizeImportText(expected)
    if (expectedAlbum.isEmpty()) return 0.0
    return if (expectedAlbum == normalizeImportText(candidate)) 3.0 else 0.0
}
