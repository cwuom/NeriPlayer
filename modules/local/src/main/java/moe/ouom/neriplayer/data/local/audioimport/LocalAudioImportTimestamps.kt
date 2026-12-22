package moe.ouom.neriplayer.data.local.audioimport

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale
import moe.ouom.neriplayer.data.model.SongItem

internal const val CREATION_TIME_FUTURE_TOLERANCE_MS = 24L * 60L * 60L * 1_000L

fun resolveMediaStoreSourceAddedAt(
    dateAddedSeconds: Long?,
    dateModifiedSeconds: Long?
): Long {
    return dateAddedSeconds.toEpochMillisOrNull()
        ?: dateModifiedSeconds.toEpochMillisOrNull()
        ?: 0L
}

internal fun resolveScannedSourceAddedAt(
    preferredTimestampMs: Long?,
    fallbackTimestampMs: Long?
): Long {
    return preferredTimestampMs?.takeIf { it > 0L }
        ?: fallbackTimestampMs?.takeIf { it > 0L }
        ?: 0L
}

fun resolveFilesystemCreationTime(file: File): Long? {
    return resolveFilesystemCreationObservation(file)?.timestampMs
}

internal data class FilesystemCreationObservation(
    val timestampMs: Long,
    val confidence: String
)

fun resolveFilesystemCreationConfidence(
    creationTimeMs: Long,
    lastModifiedTimeMs: Long
): String {
    return if (creationTimeMs == lastModifiedTimeMs) "INFERRED" else "EXACT"
}

internal fun resolveFilesystemCreationObservation(file: File): FilesystemCreationObservation? {
    return runCatching {
        val attributes = Files.readAttributes(
            file.toPath(),
            BasicFileAttributes::class.java,
            LinkOption.NOFOLLOW_LINKS
        )
        val creationTimeMs = attributes.creationTime().toMillis()
        val lastModifiedTimeMs = attributes.lastModifiedTime().toMillis()
        val latestAllowed = System.currentTimeMillis() + CREATION_TIME_FUTURE_TOLERANCE_MS
        if (creationTimeMs <= 0L || creationTimeMs > latestAllowed) {
            return@runCatching null
        }
        FilesystemCreationObservation(
            timestampMs = creationTimeMs,
            confidence = resolveFilesystemCreationConfidence(
                creationTimeMs = creationTimeMs,
                lastModifiedTimeMs = lastModifiedTimeMs
            )
        )
    }.getOrNull()
}

internal fun validSongTimestamp(timestamp: Long?): Long {
    return timestamp?.takeIf { it > 0L } ?: Long.MIN_VALUE
}

internal fun songSourceTimestamp(song: SongItem): Long {
    return validSongTimestamp(song.logicalCreatedAtMs ?: song.addedAt)
}

private val SONG_CREATION_CONFIDENCE_RANKS = mapOf(
    "EXACT" to 3,
    "PROVIDER_REPORTED" to 2,
    "INFERRED" to 1
)

private val MODIFICATION_TIMESTAMP_SOURCES = setOf(
    "SAF_LAST_MODIFIED",
    "MTIME",
    "MTIME_FALLBACK",
    "MEDIASTORE_DATE_MODIFIED"
)

private val NON_CREATION_TIMESTAMP_SOURCES = MODIFICATION_TIMESTAMP_SOURCES + "MEDIASTORE_DATE_ADDED"

internal fun songCreationConfidence(song: SongItem): Int {
    return SONG_CREATION_CONFIDENCE_RANKS[song.createdAtConfidence?.uppercase(Locale.ROOT)] ?: 0
}

private fun normalizedTimestampSource(source: String?): String = source?.trim()?.uppercase(Locale.ROOT).orEmpty()

internal fun isNonCreationTimestampSource(source: String?): Boolean =
    normalizedTimestampSource(source) in NON_CREATION_TIMESTAMP_SOURCES

fun hasStableSongCreationEvidence(song: SongItem): Boolean {
    if (isNonCreationTimestampSource(song.createdAtSource)) {
        return false
    }
    if (song.logicalCreatedAtMs?.let { validSongTimestamp(it) != Long.MIN_VALUE } == true) {
        return true
    }
    if (songCreationConfidence(song) >= 2) {
        return true
    }
    // 旧版本没有可信度字段，只能把已有 addedAt 当作旧数据回退时间
    // 显式 UNKNOWN 或 INFERRED 的记录不能借此伪造创建时间
    return song.createdAtConfidence == null &&
        validSongTimestamp(song.addedAt) != Long.MIN_VALUE
}

// 旧数据保留已有时间作回退，同时间只用稳定来源身份排序，不能用迁移后改变的 URI
fun localSongSourceModificationComparator(): Comparator<SongItem> =
    compareByDescending<SongItem> { song ->
        validSongTimestamp(song.sourceModifiedAtMs).takeUnless { it == Long.MIN_VALUE }
            ?: song.addedAt.takeIf {
                isModificationTimestampSource(song.createdAtSource) && it > 0L
            }
            ?: songSourceTimestamp(song).takeIf { hasStableSongCreationEvidence(song) }
            ?: Long.MIN_VALUE
    }
        .thenBy { it.sourceStableKey.orEmpty() }

internal fun isModificationTimestampSource(source: String?): Boolean =
    normalizedTimestampSource(source) in MODIFICATION_TIMESTAMP_SOURCES

/** 已加入本地歌单的歌曲优先按加入时间，同一批次再看来源创建时间 */
fun localSongNewestFirstComparator(): Comparator<SongItem> {
    return compareByDescending<SongItem> { song ->
        validSongTimestamp(song.membershipAddedAtMs)
    }
        .thenByDescending(::songSourceTimestamp)
        .thenByDescending { song ->
            songCreationConfidence(song)
        }
        .thenBy { it.sourceStableKey.orEmpty() }
        .thenBy { it.mediaUri.orEmpty() }
        .thenBy { it.localFileName.orEmpty() }
}

internal fun Long?.toEpochMillisOrNull(): Long? {
    val seconds = this?.takeIf { it > 0L } ?: return null
    val latestAllowedSeconds =
        (System.currentTimeMillis() / 1_000L) + (CREATION_TIME_FUTURE_TOLERANCE_MS / 1_000L)
    if (seconds > latestAllowedSeconds || seconds > Long.MAX_VALUE / 1_000L) {
        return null
    }
    return seconds * 1_000L
}

internal fun Long?.toValidTimestampMsOrNull(): Long? {
    val timestamp = this?.takeIf { it > 0L } ?: return null
    val latestAllowed = System.currentTimeMillis() + CREATION_TIME_FUTURE_TOLERANCE_MS
    return timestamp.takeIf { it <= latestAllowed }
}
