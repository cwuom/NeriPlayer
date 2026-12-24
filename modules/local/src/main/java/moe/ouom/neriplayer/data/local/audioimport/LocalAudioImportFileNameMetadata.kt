package moe.ouom.neriplayer.data.local.audioimport

import java.io.File
import java.util.Locale
import moe.ouom.neriplayer.common.locale.LocalizedPlaceholders
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.media.isNeteaseManagedSourceStableKey
import moe.ouom.neriplayer.data.local.media.normalizeLocalAlbumIdentity
import moe.ouom.neriplayer.data.local.media.repairLocalMetadataText
import moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.naming.ParsedManagedDownloadFileName

internal val quickMetadataPlaceholders = setOf(
    "<unknown>",
    "<unknown artist>",
    "<unknown album>",
    "unknown",
    "unknown artist",
    "unknown album",
    "未知",
    "未知歌手",
    "未知艺术家",
    "未知专辑"
) + LocalizedPlaceholders.unknownArtists.map { it.lowercase(Locale.ROOT) }
internal val managedDownloadSourceNames = setOf(
    "netease",
    "bilibili",
    "youtube",
    "youtube_music",
    "youtubemusic"
)

internal fun resolveParsedArtistFallback(
    currentArtist: String?,
    fallbackArtist: String,
    parsed: ParsedManagedDownloadFileName?
): String? {
    val parsedArtist = parsed?.artist?.takeIf { it.isNotBlank() } ?: return null
    val normalizedCurrentArtist = normalizeParsedMetadataValue(currentArtist)
    if (normalizedCurrentArtist.isBlank()) {
        return parsedArtist
    }
    if (normalizedCurrentArtist == normalizeParsedMetadataValue(parsed.source)) {
        return parsedArtist
    }
    return parsedArtist.takeIf {
        normalizedCurrentArtist == normalizeParsedMetadataValue(fallbackArtist)
    }
}

internal fun resolveParsedAlbumFallback(
    currentAlbum: String?,
    fallbackAlbum: String,
    parsed: ParsedManagedDownloadFileName?
): String? {
    val parsedAlbum = parsed?.album?.takeIf { it.isNotBlank() } ?: return null
    val normalizedCurrentAlbum = normalizeParsedMetadataValue(currentAlbum)
    if (normalizedCurrentAlbum.isBlank()) {
        return parsedAlbum
    }
    val replaceableAlbums = listOf(fallbackAlbum, LocalSongSupport.LOCAL_ALBUM_IDENTITY).map(::normalizeParsedMetadataValue)
    return parsedAlbum.takeIf { normalizedCurrentAlbum in replaceableAlbums }
}

internal fun normalizeParsedMetadataValue(value: String?): String {
    return value
        ?.trim()
        ?.lowercase()
        ?.replace(Regex("\\s+"), " ")
        .orEmpty()
}

internal fun firstMeaningfulMetadataValue(vararg values: String?): String? {
    return values.firstNotNullOfOrNull(::normalizeQuickImportedMetadata)
}

internal fun repairQuickIdentityFromFileName(song: SongItem): SongItem {
    val displayName = quickIdentityDisplayName(song) ?: return song
    val parsed = parseFileNameMetadata(displayName) ?: return song
    val fileBaseName = displayName.substringBeforeLast('.', displayName)
    val unknownArtist = isQuickMetadataPlaceholder(song.artist)
    val unknownAlbum = isQuickMetadataPlaceholder(song.album) || song.album == LocalSongSupport.LOCAL_ALBUM_IDENTITY
    val parsedArtist = normalizeQuickImportedMetadata(parsed.artist)
    val parsedAlbum = normalizeQuickImportedMetadata(parsed.album)
    return song.copy(
        name = repairedQuickTitle(song.name, fileBaseName, normalizeQuickImportedMetadata(parsed.title)),
        artist = replaceUnknown(unknownArtist, parsedArtist, song.artist),
        album = normalizeLocalAlbumIdentity(
            album = replaceUnknown(unknownAlbum, parsedAlbum, song.album),
            usesFallbackAlbum = unknownAlbum && parsedAlbum == null,
            stripManagedSourcePrefix = isNeteaseManagedSourceStableKey(song.sourceStableKey)
        ),
        originalArtist = replaceUnknown(unknownArtist, parsedArtist, song.originalArtist)
    )
}

/** 歌名、歌手和专辑都只来自文件名；「歌名 - 歌手」会被拆反，读到标签之前不能当真 */
internal fun isIdentityGuessedFromFileName(song: SongItem): Boolean {
    val displayName = quickIdentityDisplayName(song) ?: return false
    val parsed = parseFileNameMetadata(displayName)
    val guessedTitle = parsed?.title ?: displayName.substringBeforeLast('.', displayName)
    return isMissingOrGuessed(song.name, guessedTitle) &&
        isMissingOrGuessed(song.artist, parsed?.artist) &&
        (song.album == LocalSongSupport.LOCAL_ALBUM_IDENTITY || isMissingOrGuessed(song.album, parsed?.album))
}

private fun isMissingOrGuessed(value: String, guess: String?): Boolean =
    isMissingQuickMetadata(value) || normalizeParsedMetadataValue(value) == normalizeParsedMetadataValue(guess)

/** 目录扫描还没读标签时，不让文件名猜测盖掉系统媒体库 [indexed] 已经读到的标签 */
internal fun SongItem.withIndexedIdentityOverGuess(indexed: SongItem): SongItem {
    if (!isIdentityGuessedFromFileName(this)) return this
    return copy(
        name = indexed.name,
        artist = indexed.artist,
        album = indexed.album,
        originalName = indexed.originalName,
        originalArtist = indexed.originalArtist
    )
}

private fun quickIdentityDisplayName(song: SongItem): String? {
    return listOfNotNull(
        song.localFileName,
        song.localFilePath?.substringAfterLast(File.separatorChar),
        song.mediaUri?.substringAfterLast('/')
    ).firstOrNull(String::isNotBlank)
}

private fun repairedQuickTitle(name: String, fileBaseName: String, parsedTitle: String?): String {
    val keepsName = !name.trim().equals(fileBaseName.trim(), ignoreCase = true) && isReadableQuickImportedTitle(name)
    return if (keepsName) name else parsedTitle ?: name
}

private fun <T> replaceUnknown(unknown: Boolean, parsed: T?, current: T): T = if (unknown) parsed ?: current else current

internal fun isReadableScannedTitle(title: String?): Boolean {
    val trimmed = title?.trim().orEmpty()
    if (trimmed.isBlank()) return false
    if (trimmed.startsWith("content://", ignoreCase = true)) return false
    if (trimmed.startsWith("file://", ignoreCase = true)) return false
    if (isQuickMetadataPlaceholder(trimmed)) return false
    return true
}

internal fun isReadableQuickImportedTitle(title: String?): Boolean {
    val trimmed = title?.trim().orEmpty()
    if (trimmed.isBlank()) return false
    if (trimmed.startsWith("content://", ignoreCase = true)) return false
    if (trimmed.startsWith("file://", ignoreCase = true)) return false
    if (isQuickMetadataPlaceholder(trimmed)) return false
    return true
}

internal fun normalizeQuickImportedMetadata(value: String?): String? {
    val trimmed = value?.trim()?.let(::repairLocalMetadataText).orEmpty()
    if (trimmed.isBlank() || isQuickMetadataPlaceholder(trimmed)) return null
    return trimmed
}

internal fun isQuickMetadataPlaceholder(value: String): Boolean {
    return value.trim().lowercase(Locale.ROOT) in quickMetadataPlaceholders
}

internal fun parseFileNameMetadata(displayName: String): ParsedManagedDownloadFileName? {
    val baseName = displayName
        .substringBeforeLast('.', displayName)
        .trim()
        .takeIf { it.isNotEmpty() }
        ?: return null
    return parseWithDownloadFileNameTemplates(baseName) ?: parseCommonManagedDownloadFileName(baseName)
}

private fun parseWithDownloadFileNameTemplates(baseName: String): ParsedManagedDownloadFileName? {
    val downloads = LocalMediaHostAccess.downloads
    return downloads.candidateFileNameTemplates(downloads.currentDownloadFileNameTemplate())
        .asSequence()
        .mapNotNull { template -> downloads.parseBaseName(baseName, template) }
        .firstOrNull(::hasParsedIdentity)
}

private fun hasParsedIdentity(parsed: ParsedManagedDownloadFileName): Boolean {
    return listOf(parsed.title, parsed.artist, parsed.album).any { !it.isNullOrBlank() }
}

internal fun parseCommonManagedDownloadFileName(
    baseName: String
): ParsedManagedDownloadFileName? {
    val fields = managedFileNameFields(baseName) ?: return null
    val sourceFirst = isManagedDownloadSourceName(fields.first())
    val sourceLast = isManagedDownloadSourceName(fields.last())
    return when {
        sourceFirst -> ParsedManagedDownloadFileName(
            source = fields.first(),
            artist = fields[1],
            title = fields.drop(2).joinToString(" - ")
        )
        sourceLast -> parseSourceLastFileName(fields)
        else -> parseManagedAlbumFileName(fields)
    }
}

private fun managedFileNameFields(baseName: String): List<String>? {
    val fields = baseName.split(" - ").map(String::trim)
    return fields.takeIf { it.size >= 3 && it.none(String::isBlank) }
}

private fun isManagedDownloadSourceName(field: String): Boolean {
    return field.lowercase(Locale.ROOT) in managedDownloadSourceNames
}

private fun parseSourceLastFileName(fields: List<String>): ParsedManagedDownloadFileName {
    if (fields.size == 3) {
        return ParsedManagedDownloadFileName(title = fields[0], artist = fields[1], source = fields[2])
    }
    return ParsedManagedDownloadFileName(
        title = fields.dropLast(3).joinToString(" - "),
        artist = fields[fields.lastIndex - 2],
        album = fields[fields.lastIndex - 1],
        source = fields.last()
    )
}

private fun parseManagedAlbumFileName(fields: List<String>): ParsedManagedDownloadFileName? {
    if (fields.size != 3 || !fields[2].equals(MANAGED_DOWNLOAD_ALBUM, ignoreCase = true)) return null
    return ParsedManagedDownloadFileName(title = fields[0], artist = fields[1], album = fields[2])
}

private const val MANAGED_DOWNLOAD_ALBUM = "neriplayer-download"

internal fun resolveParsedTitleFallback(
    currentTitle: String?,
    fallbackTitle: String,
    fileTitle: String,
    parsed: ParsedManagedDownloadFileName?
): String? {
    val parsedTitle = parsed?.title?.takeIf(::isReadableScannedTitle) ?: return null
    val normalizedCurrentTitle = normalizeParsedMetadataValue(currentTitle)
    if (normalizedCurrentTitle.isBlank()) {
        return parsedTitle
    }
    val replaceableTitles = replaceableParsedTitles(listOf(fileTitle, fallbackTitle) + joinedParsedTitles(parsed))
    return parsedTitle.takeIf { normalizedCurrentTitle in replaceableTitles }
}

private fun joinedParsedTitles(parsed: ParsedManagedDownloadFileName): List<String> {
    return listOf(
        listOfNotNull(parsed.artist, parsed.title),
        listOfNotNull(parsed.source, parsed.artist, parsed.title),
        listOfNotNull(parsed.album, parsed.title)
    ).filter { parts -> parts.size >= 2 }.map { parts -> parts.joinToString(" - ") }
}

private fun replaceableParsedTitles(titles: List<String>): Set<String> {
    return titles.map(::normalizeParsedMetadataValue).filter(String::isNotBlank).toSet()
}

internal fun needsLocalIdentityMetadataProbe(song: SongItem): Boolean {
    return isMissingQuickMetadata(song.artist) ||
        titleNeedsIdentityProbe(song) ||
        isMissingQuickMetadata(song.album) ||
        song.album == LocalSongSupport.LOCAL_ALBUM_IDENTITY
}

private fun isMissingQuickMetadata(value: String): Boolean = value.isBlank() || isQuickMetadataPlaceholder(value)

private fun titleNeedsIdentityProbe(song: SongItem): Boolean {
    val fileName = song.localFileName?.substringBeforeLast('.')?.trim().orEmpty()
    return isMissingQuickMetadata(song.name) ||
        fileName.isNotBlank() && song.name.trim().equals(fileName, ignoreCase = true)
}
