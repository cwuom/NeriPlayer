package moe.ouom.neriplayer.data.local.playlist.artist

import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.playlist.localArtistStableKey
import moe.ouom.neriplayer.common.locale.LocalizedPlaceholders

import moe.ouom.neriplayer.data.model.playlist.LocalArtistSummary

import android.content.Context
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.SongIdentity
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.model.SongItem
import java.util.Locale

fun buildLocalArtistSummaries(
    playlists: List<LocalPlaylist>,
    context: Context
): List<LocalArtistSummary> {
    return buildLocalArtistSummariesFromSourceSongs(
        sourceSongs = distinctLocalArtistSourceSongs(
            playlists.asSequence().flatMap { playlist -> playlist.songs.asSequence() }
        ),
        unknownArtist = context.getString(CoreCommonR.string.music_unknown_artist)
    )
}

internal fun buildLocalArtistSummaries(
    songs: List<SongItem>,
    unknownArtist: String
): List<LocalArtistSummary> {
    return buildLocalArtistSummariesFromSourceSongs(
        sourceSongs = distinctLocalArtistSourceSongs(songs.asSequence()),
        unknownArtist = unknownArtist
    )
}

fun findLocalArtistSummary(
    playlists: List<LocalPlaylist>,
    artistKey: String,
    unknownArtist: String
): LocalArtistSummary? {
    if (artistKey.isBlank()) return null
    val group = collectLocalArtistGroups(playlists, setOf(artistKey), unknownArtist)[artistKey]
        ?: return null
    return LocalArtistSummary(name = group.name, songs = group.songs.toList())
}

fun resolveLocalArtistsForSong(
    song: SongItem,
    playlists: List<LocalPlaylist>,
    unknownArtist: String
): List<LocalArtistSummary> {
    if (playlists.isEmpty()) return emptyList()
    val targetKeys = localArtistNamesForSong(song, unknownArtist)
        .map(::localArtistStableKey)
        .filter(String::isNotBlank)
        .distinct()
    if (targetKeys.isEmpty()) return emptyList()
    val groups = collectLocalArtistGroups(playlists, targetKeys.toSet(), unknownArtist)
    return targetKeys.mapNotNull { key ->
        groups[key]?.let { group -> LocalArtistSummary(name = group.name, songs = group.songs.toList()) }
    }
}

private fun collectLocalArtistGroups(
    playlists: List<LocalPlaylist>,
    targetKeys: Set<String>,
    unknownArtist: String
): Map<String, MutableLocalArtistGroup> {
    val duplicateIndex = LocalArtistSongDuplicateIndex()
    val groups = linkedMapOf<String, MutableLocalArtistGroup>()
    playlists.forEach { playlist ->
        playlist.songs.forEach { song ->
            if (duplicateIndex.contains(song)) return@forEach
            duplicateIndex.add(song)
            addMatchingSongToArtistGroups(song, targetKeys, unknownArtist, groups)
        }
    }
    return groups
}

private fun addMatchingSongToArtistGroups(
    song: SongItem,
    targetKeys: Set<String>,
    unknownArtist: String,
    groups: MutableMap<String, MutableLocalArtistGroup>
) {
    localArtistNamesForSong(song, unknownArtist).forEach { artistName ->
        val key = localArtistStableKey(artistName)
        if (key in targetKeys) {
            groups.getOrPut(key) { MutableLocalArtistGroup(artistName) }.songs.add(song)
        }
    }
}

private fun buildLocalArtistSummariesFromSourceSongs(
    sourceSongs: List<SongItem>,
    unknownArtist: String
): List<LocalArtistSummary> {
    if (sourceSongs.isEmpty()) return emptyList()

    val groups = linkedMapOf<String, MutableLocalArtistGroup>()
    sourceSongs.forEach { song ->
        localArtistNamesForSong(song, unknownArtist).forEach { artistName ->
            val key = localArtistStableKey(artistName)
            groups.getOrPut(key) { MutableLocalArtistGroup(artistName) }
                .songs
                .add(song)
        }
    }

    return groups.values
        .map { group -> LocalArtistSummary(name = group.name, songs = group.songs.toList()) }
        .sortedWith(
            compareByDescending<LocalArtistSummary> { summary ->
                summary.coverSong?.addedAt ?: 0L
            }.thenBy { summary ->
                summary.name.lowercase(Locale.ROOT)
            }
        )
}

private fun distinctLocalArtistSourceSongs(songs: Sequence<SongItem>): List<SongItem> {
    val duplicateIndex = LocalArtistSongDuplicateIndex()
    return buildList {
        songs.forEach { song ->
            if (duplicateIndex.contains(song)) return@forEach
            duplicateIndex.add(song)
            add(song)
        }
    }
}

private class LocalArtistSongDuplicateIndex {
    private val identities = HashSet<SongIdentity>()
    private val localKeys = HashSet<String>()
    private val localMetadataKeys = HashSet<String>()
    private val remoteMetadataKeys = HashSet<String>()

    fun add(song: SongItem) {
        identities += song.identity()
        localKeys += LocalSongSupport.localDuplicateKeys(
            song = song,
            includeMetadataFallback = true
        )

        val metadataKeys = localArtistMetadataDuplicateKeys(song)
        if (LocalSongSupport.isLocalSong(song, null)) {
            localMetadataKeys += metadataKeys
        } else {
            remoteMetadataKeys += metadataKeys
        }
    }

    fun contains(song: SongItem): Boolean {
        if (song.identity() in identities) return true

        val songLocalKeys = LocalSongSupport.localDuplicateKeys(
            song = song,
            includeMetadataFallback = true
        )
        if (songLocalKeys.any(localKeys::contains)) return true

        val metadataKeys = localArtistMetadataDuplicateKeys(song)
        if (LocalSongSupport.isLocalSong(song, null)) {
            return metadataKeys.any(localMetadataKeys::contains) ||
                metadataKeys.any(remoteMetadataKeys::contains)
        }
        return metadataKeys.any(localMetadataKeys::contains)
    }
}

private fun localArtistMetadataDuplicateKeys(song: SongItem): Set<String> {
    if (song.durationMs <= 0L) return emptySet()
    val title = localArtistDuplicateText(song.originalName, song.displayName())
    val artist = localArtistDuplicateText(song.originalArtist, song.displayArtist())
    if (title.isBlank() || artist.isBlank()) {
        return emptySet()
    }
    return setOf("meta:$title|$artist|${song.durationMs}")
}

private fun localArtistDuplicateText(original: String?, display: String): String =
    normalizeLocalArtistDuplicateText(original?.takeIf(String::isNotBlank) ?: display)

private fun normalizeLocalArtistDuplicateText(value: String): String {
    return value
        .trim()
        .lowercase(Locale.ROOT)
        .replace(LOCAL_ARTIST_DUPLICATE_WHITESPACE_PATTERN, " ")
}

internal fun splitLocalArtistNames(
    rawArtist: String,
    unknownArtist: String
): List<String> {
    return rawArtist
        .split(LOCAL_ARTIST_TEXT_SPLIT_PATTERN)
        .flatMap(::splitSlashSeparatedLocalArtists)
        .map { artist -> artist.trim() }
        .filter { artist -> artist.isNotBlank() }
        // 换过语言的曲库里会有几种写法的“未知艺术家”，归成一个
        .map { artist -> if (LocalizedPlaceholders.isUnknownArtist(artist)) unknownArtist else artist }
        .distinctBy { artist -> localArtistStableKey(artist) }
        .ifEmpty { listOf(unknownArtist) }
}

private fun localArtistNamesForSong(
    song: SongItem,
    unknownArtist: String
): List<String> {
    song.customArtist?.takeIf { it.isNotBlank() }?.let { customArtist ->
        return splitLocalArtistNames(customArtist, unknownArtist)
    }

    val structuredArtists = song.neteaseArtists.orEmpty()
        .map { artist -> artist.name.trim() }
        .filter { artist -> artist.isNotBlank() }
        .distinctBy { artist -> localArtistStableKey(artist) }
    if (structuredArtists.isNotEmpty()) {
        return structuredArtists
    }

    return splitLocalArtistNames(song.displayArtist(), unknownArtist)
}

private class MutableLocalArtistGroup(
    val name: String,
    val songs: MutableList<SongItem> = mutableListOf()
)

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
private val LOCAL_ARTIST_DUPLICATE_WHITESPACE_PATTERN = Regex("\\s+")
