package moe.ouom.neriplayer.data.local.playlist.artist

import moe.ouom.neriplayer.data.model.playlist.localArtistStableKey

/** 与安卓 LocalArtistSummary.kt 里的拆分规则一致；那个文件还管本地媒体归类，不能整份拿来 */
internal fun splitLocalArtistNames(
    rawArtist: String,
    unknownArtist: String
): List<String> {
    return rawArtist
        .split(LOCAL_ARTIST_TEXT_SPLIT_PATTERN)
        .flatMap(::splitSlashSeparatedLocalArtists)
        .map { artist -> artist.trim() }
        .filter { artist -> artist.isNotBlank() }
        .distinctBy { artist -> localArtistStableKey(artist) }
        .ifEmpty { listOf(unknownArtist) }
}

private fun splitSlashSeparatedLocalArtists(rawArtist: String): List<String> {
    val artist = rawArtist.trim()
    if (artist.isBlank()) return emptyList()

    val spacedParts = SPACED_SLASH_SPLIT_PATTERN.split(artist)
    if (spacedParts.size > 1) {
        return spacedParts.flatMap(::splitCompactSlashSeparatedLocalArtists)
    }

    return splitCompactSlashSeparatedLocalArtists(artist)
}

private fun splitCompactSlashSeparatedLocalArtists(rawArtist: String): List<String> {
    val artist = rawArtist.trim()
    if (artist.isBlank()) return emptyList()
    val slashParts = artist.split('/', '／')
    if (slashParts.size <= 1 || shouldKeepCompactSlashArtistName(slashParts)) {
        return listOf(artist)
    }
    return slashParts
}

private fun shouldKeepCompactSlashArtistName(parts: List<String>): Boolean {
    if (parts.size != 2) return false
    return parts.all { part -> part.trim().isShortUpperAsciiArtistToken() }
}

private fun String.isShortUpperAsciiArtistToken(): Boolean =
    SHORT_UPPER_ASCII_ARTIST_TOKEN_PATTERN.matches(trim())

private val SHORT_UPPER_ASCII_ARTIST_TOKEN_PATTERN = Regex("[A-Z0-9]{1,4}")

private val LOCAL_ARTIST_TEXT_SPLIT_PATTERN = Regex(
    pattern = """\s+(?:feat\.?|ft\.?|with|和|与)\s+|[\u0000;；、，]""",
    option = RegexOption.IGNORE_CASE
)

private val SPACED_SLASH_SPLIT_PATTERN = Regex("""\s+[/／]\s+""")
