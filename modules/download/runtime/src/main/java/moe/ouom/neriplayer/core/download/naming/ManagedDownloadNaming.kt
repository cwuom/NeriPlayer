package moe.ouom.neriplayer.core.download.naming

import moe.ouom.neriplayer.data.model.download.naming.ParsedManagedDownloadFileName

import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.SongSourceTags
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.core.download.policy.settings.normalizeDownloadFileNameTemplate as normalizeDownloadFileNameTemplatePreference

import java.io.File
import java.security.MessageDigest
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap
import moe.ouom.neriplayer.core.download.storage.audioExtensions
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.platform.youtube.media.isYouTubeMusicSong

const val DEFAULT_DOWNLOAD_FILE_NAME_TEMPLATE = "%title% - %artist% - %album% - %source%"
internal const val PREVIOUS_DEFAULT_DOWNLOAD_FILE_NAME_TEMPLATE = "%title% - %artist% [%hash%]"
internal const val PREVIOUS_SOURCE_DOWNLOAD_FILE_NAME_TEMPLATE = "%source% - %artist% - %title%"
internal const val LEGACY_DOWNLOAD_FILE_NAME_TEMPLATE = "%artist% - %title%"
internal const val MAX_MANAGED_DOWNLOAD_BASE_NAME_UTF8_BYTES = 200
internal const val MAX_MANAGED_DOWNLOAD_FILE_NAME_UTF8_BYTES = 128
private const val MAX_MANAGED_DOWNLOAD_FILE_EXTENSION_UTF8_BYTES = 16
private const val MIN_MANAGED_DOWNLOAD_BASE_NAME_CODE_POINTS = 2
private const val MANAGED_DOWNLOAD_IDENTITY_HASH_LENGTH = 12
private const val YOUTUBE_MUSIC_DOWNLOAD_SOURCE = "youtubeMusic"


private enum class ManagedDownloadTemplateField {
    TITLE,
    ARTIST,
    ALBUM,
    SOURCE,
    SONG_ID,
    AUDIO_ID,
    SUB_AUDIO_ID,
    HASH
}

private data class ManagedDownloadTemplatePattern(
    val regex: Regex,
    val fields: List<ManagedDownloadTemplateField>
)

private val managedDownloadTemplatePlaceholderMap = linkedMapOf(
    "%title%" to ManagedDownloadTemplateField.TITLE,
    "%artist%" to ManagedDownloadTemplateField.ARTIST,
    "%album%" to ManagedDownloadTemplateField.ALBUM,
    "%source%" to ManagedDownloadTemplateField.SOURCE,
    "%id%" to ManagedDownloadTemplateField.SONG_ID,
    "%audioId%" to ManagedDownloadTemplateField.AUDIO_ID,
    "%subAudioId%" to ManagedDownloadTemplateField.SUB_AUDIO_ID,
    "%hash%" to ManagedDownloadTemplateField.HASH
)

private val managedDownloadTemplatePatternCache =
    ConcurrentHashMap<String, ManagedDownloadTemplatePattern>()

private val managedDownloadTemplatePlaceholderRegex = Regex(
    managedDownloadTemplatePlaceholderMap.keys.joinToString(
        separator = "|",
        prefix = "(",
        postfix = ")"
    ) { Regex.escape(it) }
)

// 换一首歌就要拼出几十个候选文件名，现编译正则在低端机上能占掉后台一成多的时间
// 换行、制表符等控制字符也会被系统文件提供方改成下划线，不先替换的话存好的文件名永远对不上
private val managedDownloadIllegalCharacterRegex = Regex("[\\\\/:*?\"<>|\\x00-\\x1f\\x7f]")
private val managedDownloadDuplicateSuffixRegex = Regex(" \\(\\d+\\)$")

internal fun sanitizeManagedDownloadFileName(name: String): String {
    val normalized = Normalizer.normalize(name, Normalizer.Form.NFKD)
    return normalized.trim().replace(managedDownloadIllegalCharacterRegex, "_").trim().ifBlank { "audio" }
}

internal fun normalizeManagedDownloadAlbumName(album: String): String? {
    val normalized = album.trim()
    if (normalized.isBlank()) {
        return null
    }
    if (normalized.startsWith(SongSourceTags.NETEASE, ignoreCase = true)) {
        return normalized.substring(SongSourceTags.NETEASE.length)
            .trim()
            .takeIf(String::isNotBlank)
    }
    if (
        normalized.equals(SongSourceTags.BILIBILI, ignoreCase = true) ||
        normalized.startsWith("${SongSourceTags.BILIBILI}|", ignoreCase = true)
    ) {
        return null
    }
    // 从下载目录重建的歌曲会带“本地文件”或 local 兜底值，不能写进文件名
    if (LocalSongSupport.isPlaceholderAlbum(normalized) || normalized.equals("local", ignoreCase = true)) {
        return null
    }
    return normalized
}

private fun truncateManagedDownloadBaseName(name: String): String {
    return truncateUtf8(name, MAX_MANAGED_DOWNLOAD_BASE_NAME_UTF8_BYTES)
        .trimEnd()
        .ifBlank { "audio" }
}

internal fun boundManagedDownloadFileName(fileName: String): String {
    val sanitized = sanitizeManagedDownloadFileName(fileName)
    if (sanitized.toByteArray(Charsets.UTF_8).size <= MAX_MANAGED_DOWNLOAD_FILE_NAME_UTF8_BYTES) {
        return sanitized
    }

    val extensionStart = sanitized.lastIndexOf('.')
    val rawExtension = if (extensionStart in 1 until sanitized.lastIndex) {
        sanitized.substring(extensionStart)
    } else {
        ""
    }
    val extension = truncateUtf8(
        rawExtension,
        MAX_MANAGED_DOWNLOAD_FILE_EXTENSION_UTF8_BYTES
    )
    val baseName = sanitized.removeSuffix(rawExtension)
    val maxBaseBytes = (
        MAX_MANAGED_DOWNLOAD_FILE_NAME_UTF8_BYTES -
            extension.toByteArray(Charsets.UTF_8).size
        ).coerceAtLeast(1)
    val boundedBaseName = truncateUtf8(baseName, maxBaseBytes)
        .trimEnd()
        .ifBlank { "audio" }
    return "$boundedBaseName$extension"
}

private fun truncateUtf8(name: String, maximumBytes: Int): String {
    if (maximumBytes <= 0 || name.isEmpty()) {
        return ""
    }
    if (name.toByteArray(Charsets.UTF_8).size <= maximumBytes) {
        return name
    }
    val truncated = StringBuilder()
    var offset = 0
    var byteCount = 0
    while (offset < name.length) {
        val codePoint = name.codePointAt(offset)
        val codePointLength = Character.charCount(codePoint)
        val codePointBytes = name.substring(offset, offset + codePointLength)
            .toByteArray(Charsets.UTF_8)
            .size
        if (byteCount + codePointBytes > maximumBytes) {
            break
        }
        truncated.appendCodePoint(codePoint)
        byteCount += codePointBytes
        offset += codePointLength
    }
    return truncated.toString()
}

fun normalizeDownloadFileNameTemplate(template: String?): String? {
    return normalizeDownloadFileNameTemplatePreference(template)
}

internal fun candidateManagedDownloadFileNameTemplates(activeTemplate: String? = null): List<String> {
    return linkedSetOf<String>().apply {
        normalizeDownloadFileNameTemplate(activeTemplate)?.let(::add)
        add(DEFAULT_DOWNLOAD_FILE_NAME_TEMPLATE)
        add(PREVIOUS_DEFAULT_DOWNLOAD_FILE_NAME_TEMPLATE)
        add(PREVIOUS_SOURCE_DOWNLOAD_FILE_NAME_TEMPLATE)
        add(LEGACY_DOWNLOAD_FILE_NAME_TEMPLATE)
    }.toList()
}

fun renderManagedDownloadBaseName(
    title: String,
    artist: String,
    album: String,
    source: String = "",
    songId: String = "",
    audioId: String = "",
    subAudioId: String = "",
    identityHash: String = "",
    template: String? = DEFAULT_DOWNLOAD_FILE_NAME_TEMPLATE
): String {
    val effectiveTemplate = normalizeDownloadFileNameTemplate(template) ?: DEFAULT_DOWNLOAD_FILE_NAME_TEMPLATE
    val resolvedIdentityHash = identityHash
        .takeIf(String::isNotBlank)
        ?: managedDownloadIdentityHash(
            title = title,
            artist = artist,
            album = album,
            source = source,
            songId = songId,
            audioId = audioId,
            subAudioId = subAudioId
        )
    val rendered = truncateManagedDownloadBaseName(renderManagedDownloadBaseNameExact(
        title = title,
        artist = artist,
        album = album,
        source = source,
        songId = songId,
        audioId = audioId,
        subAudioId = subAudioId,
        identityHash = resolvedIdentityHash,
        template = effectiveTemplate
    ))
    if (
        rendered.hasEnoughManagedDownloadBaseNameLength() ||
        effectiveTemplate == DEFAULT_DOWNLOAD_FILE_NAME_TEMPLATE
    ) {
        return rendered
    }
    // 某些 ROM / SAF 提供方会拒绝过短文件名，这里回退到稳定的默认模板
    return truncateManagedDownloadBaseName(renderManagedDownloadBaseNameExact(
        title = title,
        artist = artist,
        album = album,
        source = source,
        songId = songId,
        audioId = audioId,
        subAudioId = subAudioId,
        identityHash = resolvedIdentityHash,
        template = DEFAULT_DOWNLOAD_FILE_NAME_TEMPLATE
    ))
}

private fun renderManagedDownloadBaseNameExact(
    title: String,
    artist: String,
    album: String,
    source: String,
    songId: String,
    audioId: String,
    subAudioId: String,
    identityHash: String,
    template: String
): String {
    val rendered = if (template == DEFAULT_DOWNLOAD_FILE_NAME_TEMPLATE) {
        // 空专辑省略整段；空作者仍保留空位，否则 "标题 - 专辑 - 来源" 会被解析成作者
        listOfNotNull(title, artist, album.takeIf(String::isNotBlank), source)
            .joinToString(" - ")
    } else {
        template
            .replace("%title%", title)
            .replace("%artist%", artist)
            .replace("%album%", album)
            .replace("%source%", source)
            .replace("%id%", songId)
            .replace("%audioId%", audioId)
            .replace("%subAudioId%", subAudioId)
            .replace("%hash%", identityHash)
    }
    return sanitizeManagedDownloadFileName(rendered)
}

private fun renderLegacyFilteredDefaultManagedDownloadBaseName(
    title: String,
    artist: String,
    album: String,
    source: String
): String {
    return sanitizeManagedDownloadFileName(
        listOf(title, artist, album, source)
            .filter(String::isNotBlank)
            .joinToString(" - ")
    )
}

fun renderManagedDownloadBaseName(
    song: SongItem,
    template: String? = DEFAULT_DOWNLOAD_FILE_NAME_TEMPLATE
): String {
    return renderManagedDownloadBaseName(
        title = song.customName ?: song.name,
        artist = song.customArtist ?: song.artist,
        album = normalizeManagedDownloadAlbumName(song.album).orEmpty(),
        source = managedDownloadSource(song),
        songId = song.id.toString(),
        audioId = song.audioId.orEmpty(),
        subAudioId = song.subAudioId.orEmpty(),
        identityHash = managedDownloadIdentityHash(song),
        template = template
    )
}

internal fun parseManagedDownloadBaseName(
    baseName: String,
    template: String? = DEFAULT_DOWNLOAD_FILE_NAME_TEMPLATE
): ParsedManagedDownloadFileName? {
    val normalizedBaseName = baseName.trim().takeIf { it.isNotEmpty() } ?: return null
    val effectiveTemplate = normalizeDownloadFileNameTemplate(template) ?: DEFAULT_DOWNLOAD_FILE_NAME_TEMPLATE
    val pattern = buildManagedDownloadTemplatePattern(effectiveTemplate) ?: return null
    val match = pattern.regex.matchEntire(normalizedBaseName)
        ?: return parseDefaultManagedDownloadBaseNameWithoutAlbum(
            baseName = normalizedBaseName,
            template = effectiveTemplate
        )

    fun fieldValue(field: ManagedDownloadTemplateField): String? {
        val groupIndex = pattern.fields.indexOf(field)
        if (groupIndex < 0) {
            return null
        }
        return match.groupValues[groupIndex + 1]
            .trim()
            .takeIf { it.isNotBlank() }
    }

    return ParsedManagedDownloadFileName(
        title = fieldValue(ManagedDownloadTemplateField.TITLE),
        artist = fieldValue(ManagedDownloadTemplateField.ARTIST),
        album = fieldValue(ManagedDownloadTemplateField.ALBUM)
            ?.let(::normalizeManagedDownloadAlbumName),
        source = fieldValue(ManagedDownloadTemplateField.SOURCE),
        songId = fieldValue(ManagedDownloadTemplateField.SONG_ID),
        audioId = fieldValue(ManagedDownloadTemplateField.AUDIO_ID),
        subAudioId = fieldValue(ManagedDownloadTemplateField.SUB_AUDIO_ID)
    )
}

internal fun candidateManagedDownloadBaseNames(
    song: SongItem,
    activeTemplate: String? = null
): List<String> {
    val baseNames = linkedSetOf<String>()
    val effectiveTemplate = normalizeDownloadFileNameTemplate(activeTemplate)
    val identityHash = managedDownloadIdentityHash(song)
    val originalName = song.originalName?.takeIf { it.isNotBlank() } ?: song.name
    val originalArtist = song.originalArtist?.takeIf { it.isNotBlank() } ?: song.artist
    candidateManagedDownloadFileNameTemplates(effectiveTemplate).forEach { template ->
        managedDownloadSourceCandidates(song).forEach { source ->
            managedDownloadAlbumNameCandidates(song.album).forEach { album ->
                baseNames.addRenderedManagedDownloadBaseNames(
                    title = song.customName ?: song.name,
                    artist = song.customArtist ?: song.artist,
                    album = album,
                    source = source,
                    songId = song.id.toString(),
                    audioId = song.audioId.orEmpty(),
                    subAudioId = song.subAudioId.orEmpty(),
                    identityHash = identityHash,
                    template = template
                )
                baseNames.addRenderedManagedDownloadBaseNames(
                    title = song.name,
                    artist = song.artist,
                    album = album,
                    source = source,
                    songId = song.id.toString(),
                    audioId = song.audioId.orEmpty(),
                    subAudioId = song.subAudioId.orEmpty(),
                    identityHash = identityHash,
                    template = template
                )
                baseNames.addRenderedManagedDownloadBaseNames(
                    title = originalName,
                    artist = originalArtist,
                    album = album,
                    source = source,
                    songId = song.id.toString(),
                    audioId = song.audioId.orEmpty(),
                    subAudioId = song.subAudioId.orEmpty(),
                    identityHash = identityHash,
                    template = template
                )
            }
        }
    }

    // Keep matching historical downloads created before custom templates were introduced.
    baseNames.addHistoricalManagedDownloadBaseName(
        sanitizeManagedDownloadFileName(
            "${song.customArtist ?: song.artist} - ${song.customName ?: song.name}"
        )
    )
    baseNames.addHistoricalManagedDownloadBaseName(
        sanitizeManagedDownloadFileName("${song.artist} - ${song.name}")
    )
    baseNames.addHistoricalManagedDownloadBaseName(
        sanitizeManagedDownloadFileName("$originalArtist - $originalName")
    )
    appendLocalFileDerivedBaseNames(baseNames, song)

    return baseNames.toList()
}

private fun MutableSet<String>.addRenderedManagedDownloadBaseNames(
    title: String,
    artist: String,
    album: String,
    source: String,
    songId: String,
    audioId: String,
    subAudioId: String,
    identityHash: String,
    template: String?
) {
    val normalizedTemplate = normalizeDownloadFileNameTemplate(template)
    val effectiveTemplate = normalizedTemplate ?: DEFAULT_DOWNLOAD_FILE_NAME_TEMPLATE
    val renderedExact = renderManagedDownloadBaseNameExact(
        title = title,
        artist = artist,
        album = album,
        source = source,
        songId = songId,
        audioId = audioId,
        subAudioId = subAudioId,
        identityHash = identityHash,
        template = effectiveTemplate
    )
    val truncatedRendered = truncateManagedDownloadBaseName(renderedExact)
    add(truncatedRendered)
    addFinalFileBoundedBaseNames(truncatedRendered)
    if (effectiveTemplate == DEFAULT_DOWNLOAD_FILE_NAME_TEMPLATE) {
        addHistoricalManagedDownloadBaseName(
            truncateManagedDownloadBaseName(
                renderLegacyFilteredDefaultManagedDownloadBaseName(
                    title = title,
                    artist = artist,
                    album = album,
                    source = source
                )
            )
        )
        // #396 起到这里之前的版本给空专辑也留了空位
        addHistoricalManagedDownloadBaseName(
            truncateManagedDownloadBaseName(
                sanitizeManagedDownloadFileName(listOf(title, artist, album, source).joinToString(" - "))
            )
        )
    }
    if (
        normalizedTemplate != null &&
        normalizedTemplate != DEFAULT_DOWNLOAD_FILE_NAME_TEMPLATE
    ) {
        add(renderedExact)
        addFinalFileBoundedBaseNames(renderedExact)
    }
}

private fun MutableSet<String>.addHistoricalManagedDownloadBaseName(baseName: String) {
    add(baseName)
    addFinalFileBoundedBaseNames(baseName)
}

private fun MutableSet<String>.addFinalFileBoundedBaseNames(baseName: String) {
    audioExtensions.forEach { extension ->
        add(
            boundManagedDownloadFileName("$baseName.$extension")
                .substringBeforeLast('.', missingDelimiterValue = baseName)
        )
    }
}

private fun managedDownloadAlbumNameCandidates(album: String): List<String> {
    return linkedSetOf(
        normalizeManagedDownloadAlbumName(album).orEmpty(),
        album
    ).toList()
}

internal fun candidateManagedDownloadBaseNames(fileNameWithoutExtension: String): List<String> {
    val names = linkedSetOf(fileNameWithoutExtension)
    val base = fileNameWithoutExtension.replace(managedDownloadDuplicateSuffixRegex, "")
    if (base != fileNameWithoutExtension) {
        names += base
    }
    return names.toList()
}

internal fun managedDownloadIdentityHash(song: SongItem): String {
    return sha256Prefix(song.stableKey())
}

private fun managedDownloadIdentityHash(
    title: String,
    artist: String,
    album: String,
    source: String,
    songId: String,
    audioId: String,
    subAudioId: String
): String {
    return sha256Prefix(
        listOf(title, artist, album, source, songId, audioId, subAudioId).joinToString("\u0000")
    )
}

private fun sha256Prefix(value: String): String {
    return MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString(separator = "") { byte ->
            (byte.toInt() and 0xff).toString(16).padStart(2, '0')
        }
        .take(MANAGED_DOWNLOAD_IDENTITY_HASH_LENGTH)
}

private fun managedDownloadSource(song: SongItem): String {
    return when {
        isYouTubeMusicSong(song) -> YOUTUBE_MUSIC_DOWNLOAD_SOURCE
        song.album.startsWith("bili", ignoreCase = true) -> "bilibili"
        else -> song.channelId?.takeIf { it.isNotBlank() } ?: "netease"
    }
}

private fun managedDownloadSourceCandidates(song: SongItem): List<String> {
    return linkedSetOf(
        managedDownloadSource(song),
        legacyManagedDownloadSource(song)
    ).toList()
}

private fun legacyManagedDownloadSource(song: SongItem): String {
    return song.channelId
        ?.takeIf { it.isNotBlank() }
        ?: when {
            song.album.startsWith("bili", ignoreCase = true) -> "bilibili"
            song.mediaUri?.contains("youtube", ignoreCase = true) == true -> "youtube_music"
            else -> "netease"
        }
}

private fun appendLocalFileDerivedBaseNames(
    baseNames: MutableSet<String>,
    song: SongItem
) {
    buildSet {
        song.localFileName
            ?.takeIf(String::isNotBlank)
            ?.let(::add)
        song.localFilePath
            ?.takeIf(String::isNotBlank)
            ?.let(::extractManagedLocalFileName)
            ?.let(::add)
        song.mediaUri
            ?.takeIf(String::isNotBlank)
            ?.let(::extractManagedLocalFileName)
            ?.let(::add)
    }.forEach { rawFileName ->
        val normalizedName = rawFileName
            .substringAfterLast('/')
            .substringAfterLast(File.separatorChar)
            .takeIf(String::isNotBlank)
            ?: return@forEach
        val baseName = normalizedName.substringBeforeLast('.', normalizedName)
        candidateManagedDownloadBaseNames(baseName).forEach(baseNames::add)
    }
}

private fun extractManagedLocalFileName(location: String): String? {
    val normalized = location
        .substringBefore('?')
        .substringBefore('#')
    if (normalized.isBlank()) return null
    return normalized.substringAfterLast('/')
        .substringAfterLast(File.separatorChar)
        .takeIf(String::isNotBlank)
}

private fun String.hasEnoughManagedDownloadBaseNameLength(): Boolean {
    return codePointCount(0, length) >= MIN_MANAGED_DOWNLOAD_BASE_NAME_CODE_POINTS
}

private fun parseDefaultManagedDownloadBaseNameWithoutAlbum(
    baseName: String,
    template: String
): ParsedManagedDownloadFileName? {
    if (template != DEFAULT_DOWNLOAD_FILE_NAME_TEMPLATE) {
        return null
    }
    val fields = baseName.split(" - ")
    if (fields.size != 3) {
        return null
    }
    return ParsedManagedDownloadFileName(
        title = fields[0].trim().takeIf(String::isNotBlank),
        artist = fields[1].trim().takeIf(String::isNotBlank),
        source = fields[2].trim().takeIf(String::isNotBlank)
    )
}

private fun buildManagedDownloadTemplatePattern(template: String): ManagedDownloadTemplatePattern? {
    managedDownloadTemplatePatternCache[template]?.let { return it }
    val matches = managedDownloadTemplatePlaceholderRegex.findAll(template).toList()
    if (matches.isEmpty()) {
        return null
    }

    val fields = mutableListOf<ManagedDownloadTemplateField>()
    val pattern = StringBuilder("^")
    var cursor = 0
    var previousWasPlaceholder = false

    matches.forEach { match ->
        val literal = template.substring(cursor, match.range.first)
        if (literal.isEmpty() && previousWasPlaceholder) {
            return null
        }
        pattern.append(Regex.escape(literal))

        val field = managedDownloadTemplatePlaceholderMap[match.value] ?: return null
        if (field in fields) {
            return null
        }
        fields += field
        pattern.append("(.*?)")
        cursor = match.range.last + 1
        previousWasPlaceholder = true
    }

    pattern.append(Regex.escape(template.substring(cursor)))
    pattern.append("$")
    val compiledPattern = ManagedDownloadTemplatePattern(
        regex = Regex(pattern.toString()),
        fields = fields.toList()
    )
    return managedDownloadTemplatePatternCache.putIfAbsent(template, compiledPattern)
        ?: compiledPattern
}
