package moe.ouom.neriplayer.data.local.media.sidecar

import moe.ouom.neriplayer.data.local.media.LEGACY_DOWNLOAD_ROOT
import moe.ouom.neriplayer.data.local.media.LOCAL_METADATA_SUFFIX
import moe.ouom.neriplayer.data.local.media.NearbyLyricFiles
import moe.ouom.neriplayer.data.local.media.NearbyLyricReferences
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.local.media.document.DocumentChild
import moe.ouom.neriplayer.data.local.media.document.LOCAL_MEDIA_TAG
import moe.ouom.neriplayer.data.local.media.lyrics.LyricKind
import moe.ouom.neriplayer.common.io.isFileInsideDirectory
import moe.ouom.neriplayer.core.download.storage.naming.ManagedDownloadStorageNaming
import android.content.Context
import androidx.core.net.toUri
import java.io.File
import java.io.FileOutputStream
import java.text.Normalizer
import java.util.Locale
import moe.ouom.neriplayer.common.logging.NPLogger

internal val lyricExtensions = listOf("lrc", "txt")

internal val coverFileNames = listOf("cover", "folder", "front")

internal val imageExtensions = listOf("jpg", "jpeg", "png", "webp", "gif", "bmp")

internal fun containsExactDocumentSource(
    documentIds: Collection<String>,
    sourceDocumentId: String?
): Boolean {
    return !sourceDocumentId.isNullOrBlank() && sourceDocumentId in documentIds
}

internal fun findExactDocumentSidecarChild(
    children: Collection<DocumentChild>,
    canonicalName: String
): DocumentChild? {
    return children.asSequence()
        .filterNot(DocumentChild::isDirectory)
        .firstOrNull { child ->
            canonicalSafName(child.displayName) == canonicalSafName(canonicalName)
        }
}

internal fun findDocumentSidecarChild(
    children: Collection<DocumentChild>,
    canonicalName: String
): DocumentChild? {
    return children.asSequence()
        .filterNot(DocumentChild::isDirectory)
        .filter { child -> sidecarNameMatchesImpl(child.displayName, canonicalName) }
        .minWithOrNull(
            compareBy(
                { if (canonicalSafName(it.displayName) == canonicalSafName(canonicalName)) 0 else 1 },
                { numberedSidecarNameOrdinal(it.displayName, canonicalName) },
                DocumentChild::displayName
            )
        )
}

internal fun canonicalSafName(value: String): String {
    return Normalizer.normalize(value, Normalizer.Form.NFC).lowercase(Locale.ROOT)
}

internal fun findFirstLyricSidecar(
    searchDirectories: List<File>,
    fileNames: List<String>
): File? {
    return searchDirectories.asSequence()
        .flatMap { directory -> fileNames.asSequence().map { File(directory, it) } }
        .firstOrNull(File::isFile)
}

internal fun lyricSidecarNames(
    baseName: String,
    kind: LyricKind,
    extensions: List<String>
): List<String> {
    val prefixes = when (kind) {
        LyricKind.ORIGINAL -> listOf(baseName)
        LyricKind.TRANSLATED -> listOf("${baseName}_trans")
        LyricKind.ROMANIZED -> listOf(
            "${baseName}_roma",
            "${baseName}_romalrc",
            "${baseName}_romanized"
        )
    }
    return buildList {
        prefixes.forEach { prefix ->
            extensions.forEach { extension ->
                add("$prefix.$extension")
            }
            if ("lrc" in extensions) {
                add("$prefix.lrc.txt")
            }
        }
    }
}

internal fun copyLyricReference(
    context: Context,
    reference: String,
    target: File
) {
    if (target.exists()) return
    runCatching {
        context.contentResolver.openInputStream(reference.toUri())?.use { input ->
            target.parentFile?.mkdirs()
            FileOutputStream(target).use { output ->
                input.copyTo(output)
            }
        } ?: error("unable to open lyric sidecar: $reference")
    }.onFailure {
        NPLogger.w(LOCAL_MEDIA_TAG, "copy lyric sidecar failed for $reference: ${it.message}")
        target.delete()
    }
}

internal fun localMetadataReference(file: File?): String? {
    if (file == null) return null
    return File(
        file.parentFile ?: return null,
        file.name + LOCAL_METADATA_SUFFIX
    ).takeIf(File::isFile)?.absolutePath
}

internal fun resolveDocumentLyricReferences(
    children: Collection<DocumentChild>,
    baseName: String
): NearbyLyricReferences {
    fun find(kind: LyricKind): String? {
        val names = lyricSidecarNames(baseName, kind, lyricExtensions)
        return names.firstNotNullOfOrNull { expectedName ->
            findDocumentSidecarChild(children, expectedName)?.uri
        }
    }
    return NearbyLyricReferences(
        original = find(LyricKind.ORIGINAL),
        translated = find(LyricKind.TRANSLATED),
        romanized = find(LyricKind.ROMANIZED)
    )
}

internal fun findManagedSidecarDirectory(
    children: Collection<DocumentChild>,
    desiredName: String
): DocumentChild? {
    return children
        .asSequence()
        .filter(DocumentChild::isDirectory)
        .filter { child -> isManagedSidecarDirectoryNameImpl(child.displayName, desiredName) }
        .minWithOrNull(
            compareBy(
                { if (canonicalSafName(it.displayName) == canonicalSafName(desiredName)) 0 else 1 },
                { it.displayName.substringAfter("(", "").removeSuffix(")").toIntOrNull() ?: Int.MAX_VALUE }
            )
        )
}

internal fun findExactManagedSidecarDirectory(
    children: Collection<DocumentChild>,
    desiredName: String
): DocumentChild? {
    return children.asSequence()
        .filter(DocumentChild::isDirectory)
        .filter { child ->
            canonicalSafName(child.displayName) == canonicalSafName(desiredName)
        }
        .minByOrNull(DocumentChild::displayName)
}

internal fun localCoverSidecarNames(
    baseName: String,
    extension: String,
    stableIdentityKey: String?
): List<String> {
    return listOfNotNull(
        localCoverSidecarNameImpl(baseName, extension, stableIdentityKey),
        "$baseName.$extension".takeUnless {
            stableIdentityKey.isNullOrBlank()
        }
    ).distinct()
}

internal fun managedCoverSidecarNames(
    baseName: String,
    extensions: Collection<String>,
    stableIdentityKey: String?
): Set<String> {
    val normalizedKey = stableIdentityKey?.trim()?.takeIf(String::isNotBlank)
        ?: return emptySet()
    return extensions.mapTo(linkedSetOf()) { extension ->
        localCoverSidecarNameImpl(
            baseName = baseName,
            extension = extension,
            stableIdentityKey = normalizedKey
        )
    }
}

internal fun coverSidecarNameMatches(
    actualName: String,
    baseName: String,
    extension: String
): Boolean {
    val plainName = "$baseName.$extension"
    if (sidecarNameMatchesImpl(actualName, plainName)) return true
    val canonical = removeProviderNumberedSidecarSuffix(actualName)
    val suffix = ".$extension"
    if (!canonical.endsWith(suffix, ignoreCase = true)) return false
    val stem = canonical.substring(0, canonical.length - suffix.length)
    val prefix = "$baseName-"
    val hash = stem.removePrefix(prefix)
    return stem.startsWith(prefix) &&
        hash.isNotEmpty() &&
        (hash.length <= 8 || hash.length == 32) &&
        hash.all { it in "0123456789abcdefABCDEF" }
}

internal fun numberedSidecarNameMatches(actualName: String, canonicalName: String): Boolean {
    return numberedSidecarNameOrdinalOrNull(actualName, canonicalName) != null
}

internal fun numberedSidecarNameOrdinal(actualName: String, canonicalName: String): Int {
    return numberedSidecarNameOrdinalOrNull(actualName, canonicalName) ?: Int.MAX_VALUE
}

internal fun numberedSidecarNameOrdinalOrNull(actualName: String, canonicalName: String): Int? {
    val normalizedActualName = Normalizer.normalize(actualName, Normalizer.Form.NFC)
    val normalizedCanonicalName = Normalizer.normalize(canonicalName, Normalizer.Form.NFC)
    parseNumberedSidecarNameOrdinal(
        actualName = normalizedActualName,
        prefix = "$normalizedCanonicalName (",
        suffix = ""
    )?.let { return it }
    val extensionIndex = normalizedCanonicalName.lastIndexOf('.')
    if (extensionIndex <= 0 || extensionIndex == normalizedCanonicalName.lastIndex) return null
    return parseNumberedSidecarNameOrdinal(
        actualName = normalizedActualName,
        prefix = normalizedCanonicalName.substring(0, extensionIndex) + " (",
        suffix = normalizedCanonicalName.substring(extensionIndex)
    )
}

internal fun parseNumberedSidecarNameOrdinal(
    actualName: String,
    prefix: String,
    suffix: String
): Int? {
    if (
        !actualName.startsWith(prefix, ignoreCase = true) ||
            !actualName.endsWith(suffix, ignoreCase = true)
    ) {
        return null
    }
    val numberEnd = actualName.length - suffix.length
    if (numberEnd <= prefix.length || actualName[numberEnd - 1] != ')') return null
    return actualName.substring(prefix.length, numberEnd - 1).toIntOrNull()
}

internal fun removeProviderNumberedSidecarSuffix(actualName: String): String {
    val extensionIndex = actualName.lastIndexOf('.')
    if (extensionIndex > 0 && extensionIndex < actualName.lastIndex) {
        val stem = actualName.substring(0, extensionIndex)
        val markerIndex = stem.lastIndexOf(" (")
        if (
            markerIndex >= 0 &&
                stem.endsWith(")") &&
                stem.substring(markerIndex + 2, stem.length - 1).toIntOrNull() != null
        ) {
            return actualName.substring(0, markerIndex) + actualName.substring(extensionIndex)
        }
    }
    val markerIndex = actualName.lastIndexOf(" (")
    return if (
        markerIndex >= 0 &&
            actualName.endsWith(")") &&
            actualName.substring(markerIndex + 2, actualName.length - 1).toIntOrNull() != null
    ) {
        actualName.substring(0, markerIndex)
    } else {
        actualName
    }
}

internal fun findNearbyLyricFilesImpl(
    file: File?,
    extensions: List<String> = lyricExtensions
): NearbyLyricFiles {
    val actualFile = file ?: return NearbyLyricFiles(null, null, null)
    val parent = actualFile.parentFile ?: return NearbyLyricFiles(null, null, null)
    val baseName = actualFile.nameWithoutExtension
    val legacyDownloadRoot = File(LEGACY_DOWNLOAD_ROOT)
    val isLegacyDownload = runCatching {
        isFileInsideDirectory(actualFile, legacyDownloadRoot)
    }.getOrDefault(false)
    val searchDirectories = buildList {
        if (isLegacyDownload) {
            add(File(legacyDownloadRoot, "Lyrics"))
        }
        add(File(parent, "Lyrics"))
        add(parent)
    }
        .filter(File::isDirectory)
        .distinctBy { it.absolutePath }

    return NearbyLyricFiles(
        original = findFirstLyricSidecar(
            searchDirectories = searchDirectories,
            fileNames = lyricSidecarNames(
                baseName = baseName,
                kind = LyricKind.ORIGINAL,
                extensions = extensions
            )
        ),
        translated = findFirstLyricSidecar(
            searchDirectories = searchDirectories,
            fileNames = lyricSidecarNames(
                baseName = baseName,
                kind = LyricKind.TRANSLATED,
                extensions = extensions
            )
        ),
        romanized = findFirstLyricSidecar(
            searchDirectories = searchDirectories,
            fileNames = lyricSidecarNames(
                baseName = baseName,
                kind = LyricKind.ROMANIZED,
                extensions = extensions
            )
        ),
        lookupComplete = parent.canRead() && parent.canExecute() &&
            searchDirectories.all { it.canRead() && it.canExecute() }
    )
}

internal fun matchesDocumentPathParentImpl(
    path: List<String>,
    parentDocumentId: String,
    sourceDocumentId: String?,
    displayName: String,
    actualDisplayName: String?
): Boolean {
    if (
        actualDisplayName != null &&
        !actualDisplayName.equals(displayName, ignoreCase = true)
    ) {
        return false
    }
    return !sourceDocumentId.isNullOrBlank() &&
        path.dropLast(1).lastOrNull() == parentDocumentId &&
        path.lastOrNull() == sourceDocumentId
}

internal fun isManagedSidecarDirectoryNameImpl(actualName: String, desiredName: String): Boolean {
    if (canonicalSafName(actualName) == canonicalSafName(desiredName)) return true
    val normalizedActual = Normalizer.normalize(actualName, Normalizer.Form.NFC)
    val normalizedDesired = Normalizer.normalize(desiredName, Normalizer.Form.NFC)
    val prefix = "$normalizedDesired ("
    if (!normalizedActual.startsWith(prefix, ignoreCase = true) ||
        !normalizedActual.endsWith(")")
    ) {
        return false
    }
    return normalizedActual.substring(prefix.length, normalizedActual.length - 1)
        .toIntOrNull() != null
}

internal fun localCoverSidecarNameImpl(
    baseName: String,
    extension: String,
    stableIdentityKey: String?
): String {
    val normalizedKey = stableIdentityKey?.trim()?.takeIf(String::isNotBlank)
        ?: return "$baseName.$extension"
    val suffix = ManagedDownloadStorageNaming.coverStableKeySuffix(normalizedKey)
    return "$baseName-$suffix.$extension"
}

internal fun sidecarNameMatchesImpl(actualName: String, canonicalName: String): Boolean {
    if (
        canonicalSafName(actualName) == canonicalSafName(canonicalName) ||
        numberedSidecarNameMatches(actualName, canonicalName)
    ) {
        return true
    }
    // 部分 DocumentsProvider 会为非 txt 文本 MIME 自动补 .txt
    if (
        !canonicalName.endsWith(".txt", ignoreCase = true) &&
        actualName.endsWith(".txt", ignoreCase = true)
    ) {
        val providerNameWithoutTextExtension = actualName.dropLast(".txt".length)
        val matches = canonicalSafName(providerNameWithoutTextExtension) ==
            canonicalSafName(canonicalName) ||
            numberedSidecarNameMatches(providerNameWithoutTextExtension, canonicalName)
        return matches
    }
    return false
}
