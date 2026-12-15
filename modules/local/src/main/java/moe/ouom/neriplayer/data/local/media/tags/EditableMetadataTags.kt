package moe.ouom.neriplayer.data.local.media.tags

import moe.ouom.neriplayer.data.local.media.EDITABLE_COVER_JPEG_QUALITIES
import moe.ouom.neriplayer.data.local.media.EditableCoverMutation
import moe.ouom.neriplayer.data.local.media.FRONT_COVER_PICTURE_TYPE
import moe.ouom.neriplayer.data.local.media.LocalMediaMetadataWriteOutcome
import moe.ouom.neriplayer.data.local.media.MAX_EDITABLE_COVER_BYTES
import moe.ouom.neriplayer.data.local.media.MAX_EDITABLE_COVER_DECODE_PIXELS
import moe.ouom.neriplayer.data.local.media.MP4_SUPPORTED_COVER_MIME_TYPES
import moe.ouom.neriplayer.data.local.media.ROLELESS_COVER_PICTURE_EXTENSIONS
import moe.ouom.neriplayer.data.local.media.SAF_WRITE_READBACK_DELAYS_MS
import moe.ouom.neriplayer.data.local.media.SAF_WRITE_READBACK_RETRY_COUNT
import moe.ouom.neriplayer.data.local.media.cover.decodeEmbeddedCoverBounds
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.local.media.document.LOCAL_MEDIA_TAG
import moe.ouom.neriplayer.data.local.media.inspection.ResolvedInspectableLocalMedia
import moe.ouom.neriplayer.data.local.media.inspection.loadTagLibPropertyMap
import moe.ouom.neriplayer.data.local.media.inspection.openTagLibDescriptor
import moe.ouom.neriplayer.data.local.media.isMediaStoreCoverReference
import moe.ouom.neriplayer.data.local.media.localMediaUri
import moe.ouom.neriplayer.data.local.media.logEditableCoverReadFailure
import moe.ouom.neriplayer.data.local.media.logEditableMetadataFailure
import moe.ouom.neriplayer.data.local.media.redactCoverReference
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.ParcelFileDescriptor
import androidx.core.net.toUri
import com.kyant.taglib.Picture
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.net.URLConnection
import moe.ouom.neriplayer.common.io.readBytesLimited
import moe.ouom.neriplayer.data.network.DataHttpClients
import okhttp3.Request
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import com.kyant.taglib.PropertyMap
import com.kyant.taglib.TagLib
import java.util.Locale
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.identity.stableKey as songStableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.lyrics.embedded.NERI_ORIGINAL_LYRICS_METADATA_KEY
import moe.ouom.neriplayer.lyrics.embedded.NERI_ROMANIZED_LYRICS_METADATA_KEY
import moe.ouom.neriplayer.lyrics.embedded.mergeLyricsForExternalPlayers
import moe.ouom.neriplayer.lyrics.embedded.standardLyricsMetadataKeys
import moe.ouom.neriplayer.lyrics.embedded.translatedLyricsMetadataKeys

internal fun resolveEditableMediaExtension(song: SongItem, sourceUri: Uri): String =
    resolveEditableMediaExtension(song, sourceUri.lastPathSegment)

/** 所有外部成品音频先在完整副本上改标签，原地写只用于应用私有暂存副本 */
internal fun shouldUseTransactionalStagedWriteImpl(sourceUri: Uri): Boolean =
    shouldUseTransactionalStagedWriteImpl(sourceUri.scheme, sourceUri.path)

/** [title]、[artist] 为 null 时保留文件里原有的值（含多值和缺失），只改其余字段 */
internal fun applyEditableMetadataImpl(
    propertyMap: PropertyMap,
    title: String?,
    artist: String?,
    lyrics: String?,
    translatedLyrics: String?,
    romanizedLyrics: String? = null,
    audioExtension: String?,
    writeLyrics: Boolean = false,
    sourceStableKey: String? = null
): PropertyMap {
    val updated: PropertyMap = hashMapOf()
    propertyMap.forEach { (key, values) ->
        updated[key] = values.copyOf()
    }
    title?.let { putTagValue(updated, "TITLE", it) }
    artist?.let { putTagValue(updated, "ARTIST", it) }
    sourceStableKey
        ?.trim()
        ?.takeIf(String::isNotBlank)
        ?.let { key -> putTagValue(updated, "NERI_STABLE_KEY", key) }
    if (writeLyrics) {
        val externalLyrics = mergeLyricsForExternalPlayers(lyrics, translatedLyrics)
        standardLyricsMetadataKeys(audioExtension).forEach { key ->
            putTagValue(updated, key, externalLyrics.orEmpty())
        }
        putTagValue(updated, NERI_ORIGINAL_LYRICS_METADATA_KEY, lyrics)
        translatedLyricsMetadataKeys.forEach { key ->
            putTagValue(updated, key, translatedLyrics)
        }
        putTagValue(updated, NERI_ROMANIZED_LYRICS_METADATA_KEY, romanizedLyrics)
    }
    return updated
}

internal fun hasExpectedEditableMetadataImpl(
    propertyMap: PropertyMap,
    title: String?,
    artist: String?,
    lyrics: String?,
    translatedLyrics: String?,
    romanizedLyrics: String? = null,
    audioExtension: String?,
    expectedStandardLyrics: String? = mergeLyricsForExternalPlayers(lyrics, translatedLyrics),
    verifyStandardLyrics: Boolean = lyrics != null || translatedLyrics != null,
    verifyMissingLyrics: Boolean = false,
    sourceStableKey: String? = null
): Boolean {
    return (title == null || hasExpectedTagValue(propertyMap, "TITLE", title)) &&
        (artist == null || hasExpectedTagValue(propertyMap, "ARTIST", artist)) &&
        (!verifyStandardLyrics || hasExpectedStandardLyrics(
            propertyMap = propertyMap,
            audioExtension = audioExtension,
            expectedLyrics = expectedStandardLyrics
        )) &&
        hasExpectedOneOfTagValues(
            propertyMap = propertyMap,
            keys = listOf(NERI_ORIGINAL_LYRICS_METADATA_KEY),
            expectedValue = lyrics,
            verifyMissing = verifyMissingLyrics
        ) &&
        hasExpectedOneOfTagValues(
            propertyMap = propertyMap,
            keys = translatedLyricsMetadataKeys,
            expectedValue = translatedLyrics,
            verifyMissing = verifyMissingLyrics
        ) &&
        hasExpectedOneOfTagValues(
            propertyMap = propertyMap,
            keys = listOf(NERI_ROMANIZED_LYRICS_METADATA_KEY),
            expectedValue = romanizedLyrics,
            verifyMissing = verifyMissingLyrics
        ) &&
        (
            sourceStableKey.isNullOrBlank() ||
                hasExpectedOneOfTagValues(
                    propertyMap = propertyMap,
                    keys = listOf("NERI_STABLE_KEY", "NERI STABLE KEY"),
                    expectedValue = sourceStableKey
                )
            )
}

fun normalizeWritableComments(propertyMap: PropertyMap) {
    // 空 COMMENT 会触发 TagLib 清空所有 COMM，重复镜像也不能在每次编辑时累加
    val comments = propertyMap["COMMENT"] ?: return
    val nonBlankComments = comments.filter(String::isNotBlank).distinct()
    if (nonBlankComments.isEmpty()) {
        propertyMap.remove("COMMENT")
    } else {
        propertyMap["COMMENT"] = nonBlankComments.toTypedArray()
    }
}

internal fun hasExpectedPropertyMapValuesImpl(
    actual: PropertyMap,
    expected: PropertyMap,
    requiredKeys: Set<String>
): Boolean {
    fun PropertyMap.normalizedValues(key: String): List<String> = entries
        .firstOrNull { (candidate, _) -> candidate.equals(key, ignoreCase = true) }
        ?.value
        ?.map(String::trim)
        ?.filter(String::isNotBlank)
        .orEmpty()

    return requiredKeys.all { key ->
        val actualValues = actual.normalizedValues(key)
        val expectedValues = expected.normalizedValues(key)
        if (key.equals("COMMENT", ignoreCase = true)) {
            // MP3 的 COMM 与 TXXX 镜像会读出重复注释，仍须逐项保留全部不同内容
            actualValues.toSet() == expectedValues.toSet()
        } else {
            actualValues == expectedValues
        }
    }
}

internal fun shouldUseTransactionalStagedWriteImpl(
    sourceScheme: String?,
    sourcePath: String?
): Boolean {
    return sourceScheme.equals("content", ignoreCase = true) ||
        sourceScheme.equals("file", ignoreCase = true) ||
        (sourceScheme.isNullOrBlank() && sourcePath?.startsWith('/') == true)
}

internal fun retryEditableMetadataReadbackImpl(
    sourceScheme: String?,
    readBack: () -> Boolean
): Boolean {
    val attemptCount = if (sourceScheme.equals("content", ignoreCase = true)) {
        SAF_WRITE_READBACK_RETRY_COUNT
    } else {
        1
    }
    repeat(attemptCount) { attempt ->
        if (readBack()) return true
        if (attempt + 1 < attemptCount) {
            SystemClock.sleep(SAF_WRITE_READBACK_DELAYS_MS[attempt + 1])
        }
    }
    return false
}

internal fun selectEditableMetadataWriteFallback(
    current: LocalMediaMetadataWriteOutcome,
    candidate: LocalMediaMetadataWriteOutcome
): LocalMediaMetadataWriteOutcome {
    return when {
        current == LocalMediaMetadataWriteOutcome.SIDECAR_ONLY ||
            candidate == LocalMediaMetadataWriteOutcome.SIDECAR_ONLY -> {
            LocalMediaMetadataWriteOutcome.SIDECAR_ONLY
        }
        current == LocalMediaMetadataWriteOutcome.FAILED ||
            candidate == LocalMediaMetadataWriteOutcome.FAILED -> LocalMediaMetadataWriteOutcome.FAILED
        current == LocalMediaMetadataWriteOutcome.UNSUPPORTED_EMBEDDED_COVER ||
            candidate == LocalMediaMetadataWriteOutcome.UNSUPPORTED_EMBEDDED_COVER -> {
            LocalMediaMetadataWriteOutcome.UNSUPPORTED_EMBEDDED_COVER
        }
        current == LocalMediaMetadataWriteOutcome.UNSUPPORTED_OR_UNREADABLE ||
            candidate == LocalMediaMetadataWriteOutcome.UNSUPPORTED_OR_UNREADABLE -> {
            LocalMediaMetadataWriteOutcome.UNSUPPORTED_OR_UNREADABLE
        }
        else -> LocalMediaMetadataWriteOutcome.NOT_WRITABLE
    }
}

internal fun resolveEditableMediaExtension(song: SongItem, sourcePathSegment: String?): String {
    // 文件名和已解码的文档路径中的 ?/# 都是普通字符，只有原始 URI 需要去掉查询和片段
    return listOf(
        song.localFileName,
        song.localFilePath,
        sourcePathSegment,
        song.localMediaUri()?.takeIf { it.scheme.equals("file", ignoreCase = true) }?.lastPathSegment,
        song.mediaUri?.substringBefore('?')?.substringBefore('#')
    ).firstNotNullOfOrNull(::editableMediaExtensionOf) ?: "bin"
}

private val EDITABLE_MEDIA_EXTENSION = Regex("[a-z0-9]{1,10}")

private fun editableMediaExtensionOf(reference: String?): String? {
    reference ?: return null
    val extension = reference.substringAfterLast('/').substringAfterLast('.', "").lowercase(Locale.ROOT)
    return extension.takeIf { it.matches(EDITABLE_MEDIA_EXTENSION) }
}

internal fun verifyEditableMetadataReadback(
    context: Context,
    song: SongItem,
    sourceUri: Uri,
    resolved: ResolvedInspectableLocalMedia,
    metadataSnapshot: EditableMetadataSnapshot
): LocalMediaMetadataWriteOutcome {
    var failedPropertyKeys: Set<String> = emptySet()
    var coverVerified = false
    var missingWaveCover = false
    val preservedCommentKeys = metadataSnapshot.updatedProperties.keys.filter {
        it.equals("COMMENT", ignoreCase = true) || it.startsWith("COMMENT:", ignoreCase = true)
    }.toSet()
    val verified = retryEditableMetadataReadbackImpl(sourceUri.scheme) {
        missingWaveCover = false
        openTagLibDescriptor(
            context = context,
            uri = sourceUri,
            file = resolved.file
        )?.use { target ->
            val propertyMap = loadTagLibPropertyMap(target) ?: return@use false
            val requestedPropertiesMatch = if (
                metadataSnapshot.requiredEmbeddedPropertyKeys.isNotEmpty()
            ) {
                hasExpectedPropertyMapValuesImpl(
                    actual = propertyMap,
                    expected = metadataSnapshot.updatedProperties,
                    requiredKeys = metadataSnapshot.requiredEmbeddedPropertyKeys
                )
            } else {
                hasExpectedEditableMetadataImpl(
                    propertyMap = propertyMap,
                    title = song.displayName().takeIf { metadataSnapshot.writesSongInfo },
                    artist = song.displayArtist().takeIf { metadataSnapshot.writesSongInfo },
                    lyrics = if (metadataSnapshot.writesLyrics) {
                        song.matchedLyric ?: song.originalLyric
                    } else {
                        null
                    },
                    translatedLyrics = if (metadataSnapshot.writesLyrics) {
                        song.matchedTranslatedLyric ?: song.originalTranslatedLyric
                    } else {
                        null
                    },
                    romanizedLyrics = if (metadataSnapshot.writesLyrics) {
                        song.matchedRomanizedLyric ?: song.originalRomanizedLyric
                    } else {
                        null
                    },
                    audioExtension = resolved.fileExtension,
                    expectedStandardLyrics = metadataSnapshot.expectedStandardLyrics,
                    verifyStandardLyrics = metadataSnapshot.writesLyrics,
                    verifyMissingLyrics = metadataSnapshot.clearsMissingLyrics,
                    sourceStableKey = metadataSnapshot.sourceStableKey
                )
            }
            val propertiesMatch = requestedPropertiesMatch && hasExpectedPropertyMapValuesImpl(
                actual = propertyMap,
                expected = metadataSnapshot.updatedProperties,
                requiredKeys = preservedCommentKeys
            )
            val coverMatch = when (val picturePlan = metadataSnapshot.picturePlan) {
                EditableCoverWritePlan.Unchanged -> true
                EditableCoverWritePlan.Unreadable -> false
                is EditableCoverWritePlan.Update -> {
                    val pictures = runCatching {
                        TagLib.getPictures(target.dup().detachFd())
                    }.getOrElse { error ->
                        logEditableMetadataFailure("readback_cover", sourceUri, error)
                        return@use false
                    }
                    missingWaveCover = propertiesMatch && pictures.isEmpty() &&
                        picturePlan.pictures.isNotEmpty() &&
                        resolved.fileExtension?.lowercase(Locale.ROOT) in setOf("wav", "wave")
                    hasExpectedEditableCoverImpl(
                        actualPictures = pictures,
                        expectedPictures = picturePlan.pictures,
                        audioExtension = resolved.fileExtension
                    )
                }
            }
            failedPropertyKeys = if (!propertiesMatch) {
                (metadataSnapshot.requiredEmbeddedPropertyKeys + preservedCommentKeys).filterNot { key ->
                    hasExpectedPropertyMapValuesImpl(propertyMap, metadataSnapshot.updatedProperties, setOf(key))
                }.toSet()
            } else {
                emptySet()
            }
            coverVerified = coverMatch
            propertiesMatch && coverMatch
        } == true
    }
    if (!verified) {
        NPLogger.d(LOCAL_MEDIA_TAG, "metadata readback diagnostics: keys=$failedPropertyKeys, coverVerified=$coverVerified")
    }
    return when {
        verified -> LocalMediaMetadataWriteOutcome.SUCCESS
        missingWaveCover -> LocalMediaMetadataWriteOutcome.UNSUPPORTED_EMBEDDED_COVER
        else -> LocalMediaMetadataWriteOutcome.FAILED
    }
}

data class EmbeddedMetadataPropertyPlan(val properties: PropertyMap, val requiredKeys: Set<String>)

internal fun putTagValue(propertyMap: PropertyMap, key: String, value: String?) {
    val normalized = value?.trim().orEmpty()
    if (normalized.isBlank()) {
        propertyMap.remove(key)
    } else {
        propertyMap[key] = arrayOf(normalized)
    }
}

internal fun hasExpectedTagValue(
    propertyMap: PropertyMap,
    key: String,
    expectedValue: String
): Boolean {
    val normalized = expectedValue.trim()
    if (normalized.isBlank()) {
        return key !in propertyMap || propertyMap[key].isNullOrEmpty()
    }
    return propertyMap[key]?.any { value -> value.trim() == normalized } == true
}

internal fun hasExpectedOneOfTagValues(
    propertyMap: PropertyMap,
    keys: List<String>,
    expectedValue: String?,
    verifyMissing: Boolean = false
): Boolean {
    val normalized = expectedValue?.trim()
    return when {
        normalized == null -> !verifyMissing || lacksAllTagValues(propertyMap, keys)
        normalized.isBlank() -> lacksAllTagValues(propertyMap, keys)
        else -> hasAnyExpectedTagValue(propertyMap, keys, normalized)
    }
}

private fun lacksAllTagValues(propertyMap: PropertyMap, keys: List<String>): Boolean {
    return keys.all { key -> propertyMap[key].isNullOrEmpty() }
}

private fun hasAnyExpectedTagValue(
    propertyMap: PropertyMap,
    keys: List<String>,
    normalized: String
): Boolean {
    return keys.any { key -> hasExpectedTagValue(propertyMap, key, normalized) }
}

internal fun hasExpectedStandardLyrics(
    propertyMap: PropertyMap,
    audioExtension: String?,
    expectedLyrics: String?
): Boolean {
    val keys = standardLyricsMetadataKeys(audioExtension)
    if (expectedLyrics.isNullOrBlank()) {
        return lacksAllTagValues(propertyMap, keys)
    }
    return hasExpectedOneOfTagValues(propertyMap, keys, expectedLyrics)
}

internal fun copyEditablePropertyMap(source: PropertyMap): PropertyMap {
    val copied: PropertyMap = hashMapOf()
    source.forEach { (key, values) -> copied[key] = values.copyOf() }
    return copied
}

internal fun editableMetadataSourceStableKey(song: SongItem): String {
    return song.sourceStableKey
        ?.trim()
        ?.takeIf(String::isNotBlank)
        ?: song.songStableKey()
}

internal fun propertyMapsEquivalent(left: PropertyMap, right: PropertyMap): Boolean {
    if (left.size != right.size) {
        return false
    }
    return left.all { (key, leftValues) ->
        right[key]?.contentEquals(leftValues) == true
    }
}

internal fun usesRolelessEditableCoverPictures(audioExtension: String?): Boolean {
    return audioExtension
        ?.trim()
        ?.lowercase(Locale.ROOT) in ROLELESS_COVER_PICTURE_EXTENSIONS
}

internal fun shouldRestoreEditablePropertiesAfterCoverWrite(
    audioExtension: String?,
    writesCover: Boolean
): Boolean {
    return writesCover &&
        usesRolelessEditableCoverPictures(audioExtension)
}

internal fun String.isRemoteCoverReference(): Boolean {
    return startsWith("http://", ignoreCase = true) ||
        startsWith("https://", ignoreCase = true)
}

internal fun hasExpectedEditableCoverImpl(
    actualPictures: Array<Picture>,
    expectedPictures: Array<Picture>,
    audioExtension: String? = null
): Boolean {
    if (usesRolelessEditableCoverPictures(audioExtension)) {
        return editableCoverPictureListsEquivalent(
            left = actualPictures,
            right = expectedPictures,
            audioExtension = audioExtension
        )
    }
    val actualFrontCover = actualPictures.firstOrNull(::isFrontCoverPicture)
    val expectedFrontCover = expectedPictures.firstOrNull(::isFrontCoverPicture)
    return when {
        expectedFrontCover == null -> actualFrontCover == null
        actualFrontCover == null -> false
        else -> actualFrontCover.data.contentEquals(expectedFrontCover.data)
    }
}

internal fun replaceEditableCoverPicturesImpl(
    existingPictures: Array<Picture>,
    replacementPicture: Picture?,
    audioExtension: String?
): Array<Picture> {
    if (usesRolelessEditableCoverPictures(audioExtension)) {
        return replacementPicture?.let { arrayOf(it) } ?: emptyArray<Picture>()
    }
    val retainedPictures = existingPictures.filterNot(::isFrontCoverPicture)
    return if (replacementPicture == null) {
        retainedPictures.toTypedArray()
    } else {
        (retainedPictures + replacementPicture).toTypedArray()
    }
}

internal fun resolveEditableCoverMutationImpl(
    writeCover: Boolean,
    coverReference: String?
): EditableCoverMutation {
    if (!writeCover) return EditableCoverMutation.UNCHANGED
    return if (coverReference.isNullOrBlank()) {
        EditableCoverMutation.CLEAR
    } else {
        EditableCoverMutation.REPLACE
    }
}

internal fun readEditableCoverBytesImpl(context: Context, reference: String): ByteArray? {
    if (isMediaStoreCoverReference(reference)) return null
    val uri = runCatching { reference.toUri() }.getOrNull()
    if (reference.isRemoteCoverReference()) {
        return readRemoteEditableCoverBytes(reference)
    }
    val localFile = when {
        reference.startsWith("/") -> File(reference)
        else -> uri
            ?.takeIf { coverUri -> coverUri.scheme.equals("file", ignoreCase = true) }
            ?.path
            ?.let(::File)
    }
    if (localFile != null) {
        if (!localFile.isFile) {
            logEditableCoverReadFailure(
                stage = "local_missing",
                reference = reference,
                error = FileNotFoundException("cover file is missing")
            )
            return null
        }
        return runCatching {
            localFile.inputStream().use { input ->
                input.readBytesLimited(MAX_EDITABLE_COVER_BYTES).also { bytes ->
                    if (bytes.isEmpty()) {
                        throw IOException("cover bytes are empty")
                    }
                }
            }
        }.onFailure { error ->
            logEditableCoverReadFailure(
                stage = "local_read",
                reference = reference,
                error = error
            )
        }.getOrNull()
    }
    val coverUri = uri ?: run {
        logEditableCoverReadFailure(
            stage = "reference_parse",
            reference = reference,
            error = IllegalArgumentException("invalid cover reference")
        )
        return null
    }
    return runCatching {
        val stream = context.contentResolver.openInputStream(coverUri)
            ?: throw IOException("content resolver returned no input stream")
        stream.use { input ->
            input.readBytesLimited(MAX_EDITABLE_COVER_BYTES).also { bytes ->
                if (bytes.isEmpty()) {
                    throw IOException("cover bytes are empty")
                }
            }
        }
    }.onFailure { error ->
        logEditableCoverReadFailure(
            stage = "content_read",
            reference = reference,
            error = error
        )
    }.getOrNull()
}

internal fun normalizeEmbeddedCoverForContainerImpl(
    sourceBytes: ByteArray,
    sourceMimeType: String?,
    audioExtension: String?
): Pair<ByteArray, String>? {
    val normalizedMimeType = sourceMimeType?.let(::normalizeEditableCoverMimeType)
    if (
        !usesRolelessEditableCoverPictures(audioExtension) ||
            normalizedMimeType in MP4_SUPPORTED_COVER_MIME_TYPES
    ) {
        return sourceBytes to (normalizedMimeType ?: "image/jpeg")
    }
    return encodeEditableCoverAsJpeg(sourceBytes)?.let { bytes ->
        bytes to "image/jpeg"
    }
}

internal fun buildEditableCoverWritePlan(
    context: Context,
    descriptor: ParcelFileDescriptor,
    coverReference: String?,
    writeCover: Boolean,
    audioExtension: String?
): EditableCoverWritePlan {
    val reference = coverReference?.trim()?.takeIf(String::isNotBlank)
    val mutation = resolveEditableCoverMutationImpl(writeCover, reference)
    if (mutation == EditableCoverMutation.UNCHANGED) return EditableCoverWritePlan.Unchanged
    val existingPictures = runCatching {
        TagLib.getPictures(descriptor.dup().detachFd())
    }.getOrElse { error ->
        NPLogger.w(
            LOCAL_MEDIA_TAG,
            "本地封面读取失败: stage=cover_read, error=" +
                "${error.javaClass.simpleName}: ${error.message}",
            error
        )
        return EditableCoverWritePlan.Unreadable
    }
    if (mutation == EditableCoverMutation.CLEAR) {
        val updatedPictures = replaceEditableCoverPicturesImpl(
            existingPictures = existingPictures,
            replacementPicture = null,
            audioExtension = audioExtension
        )
        return if (
            editableCoverPictureListsEquivalent(
                left = existingPictures,
                right = updatedPictures,
                audioExtension = audioExtension
            )
        ) {
            EditableCoverWritePlan.Unchanged
        } else {
            EditableCoverWritePlan.Update(
                pictures = updatedPictures,
                originalPictures = existingPictures
            )
        }
    }
    require(mutation == EditableCoverMutation.REPLACE)
    val replacementReference = requireNotNull(reference)
    val replacementPicture = createEditableCoverPicture(
        context = context,
        reference = replacementReference,
        audioExtension = audioExtension
    )
        ?: run {
            NPLogger.w(
                LOCAL_MEDIA_TAG,
                "本地封面引用不可读，保留现有嵌入元信息等待重试: " +
                    "stage=cover_read, ref=${redactCoverReference(replacementReference)}"
            )
            // 未能读取请求写入的封面不能当作未修改，否则嵌入回读会误报成功
            return EditableCoverWritePlan.Unreadable
        }
    val updatedPictures = replaceEditableCoverPicturesImpl(
        existingPictures = existingPictures,
        replacementPicture = replacementPicture,
        audioExtension = audioExtension
    )
    if (
        editableCoverPictureListsEquivalent(
            left = existingPictures,
            right = updatedPictures,
            audioExtension = audioExtension
        )
    ) {
        return EditableCoverWritePlan.Unchanged
    }
    return EditableCoverWritePlan.Update(
        pictures = updatedPictures,
        originalPictures = existingPictures
    )
}

internal fun isFrontCoverPicture(picture: Picture): Boolean {
    return picture.pictureType.equals(FRONT_COVER_PICTURE_TYPE, ignoreCase = true)
}

internal fun editableCoverPictureListsEquivalent(
    left: Array<Picture>,
    right: Array<Picture>,
    audioExtension: String?
): Boolean {
    if (left.size != right.size) return false
    val rolelessPictureContainer = usesRolelessEditableCoverPictures(audioExtension)
    return left.indices.all { index ->
        val actual = left[index]
        val expected = right[index]
        actual.data.contentEquals(expected.data) && (
            rolelessPictureContainer ||
                actual.description == expected.description &&
                actual.pictureType.equals(expected.pictureType, ignoreCase = true) &&
                actual.mimeType.equals(expected.mimeType, ignoreCase = true)
            )
    }
}

internal fun readRemoteEditableCoverBytes(reference: String): ByteArray? {
    val request = Request.Builder()
        .url(reference)
        .header("Accept", "image/*")
        .build()
    return runCatching {
        DataHttpClients.shared.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                NPLogger.w(LOCAL_MEDIA_TAG, "download editable cover failed: HTTP ${response.code}")
                return@use null
            }
            val body = response.body
            if (body.contentLength() > MAX_EDITABLE_COVER_BYTES) {
                NPLogger.w(LOCAL_MEDIA_TAG, "download editable cover exceeds size limit")
                return@use null
            }
            body.byteStream().use { input ->
                input.readBytesLimited(MAX_EDITABLE_COVER_BYTES)
            }.takeIf(ByteArray::isNotEmpty)
        }
    }.onFailure { error ->
        NPLogger.w(LOCAL_MEDIA_TAG, "download editable cover failed: ${error.message}")
    }.getOrNull()
}

internal fun createEditableCoverPicture(
    context: Context,
    reference: String,
    audioExtension: String?
): Picture? {
    val sourceBytes = readEditableCoverBytesImpl(context, reference) ?: return null
    val sourceMimeType = resolveEditableCoverMimeType(context, reference, sourceBytes)
    val encodedCover = normalizeEmbeddedCoverForContainerImpl(
        sourceBytes = sourceBytes,
        sourceMimeType = sourceMimeType,
        audioExtension = audioExtension
    )
    val finalCover = encodedCover ?: return null
    return Picture(
        data = finalCover.first,
        description = "",
        pictureType = FRONT_COVER_PICTURE_TYPE,
        mimeType = finalCover.second
    )
}

internal fun encodeEditableCoverAsJpeg(sourceBytes: ByteArray): ByteArray? {
    val bounds = decodeEmbeddedCoverBounds(sourceBytes) ?: return null
    val options = BitmapFactory.Options().apply {
        inSampleSize = editableCoverDecodeSampleSize(bounds.outWidth, bounds.outHeight)
    }
    val bitmap = BitmapFactory.decodeByteArray(sourceBytes, 0, sourceBytes.size, options)
        ?: return null
    return try {
        ByteArrayOutputStream().use { output ->
            EDITABLE_COVER_JPEG_QUALITIES.forEach { quality ->
                output.reset()
                if (bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)) {
                    val encoded = output.toByteArray()
                    if (encoded.isNotEmpty() && encoded.size <= MAX_EDITABLE_COVER_BYTES) {
                        return@use encoded
                    }
                }
            }
            null
        }
    } finally {
        bitmap.recycle()
    }
}

/** 取能把解码像素数压到 [maxPixels] 以内的最小 2 的幂采样率，普通尺寸的封面保持原分辨率 */
internal fun editableCoverDecodeSampleSize(
    width: Int,
    height: Int,
    maxPixels: Long = MAX_EDITABLE_COVER_DECODE_PIXELS
): Int {
    val budget = maxPixels.coerceAtLeast(1L)
    var sampleSize = 1
    while ((width.toLong() / sampleSize) * (height.toLong() / sampleSize) > budget) {
        sampleSize *= 2
    }
    return sampleSize
}

internal fun resolveEditableCoverMimeType(
    context: Context,
    reference: String,
    bytes: ByteArray
): String {
    val uri = reference.toUri()
    return normalizeEditableCoverMimeType(
        detectEditableCoverMimeType(bytes)
            ?: declaredCoverMimeType(context, uri)
            ?: imageMimeTypeOrNull(URLConnection.guessContentTypeFromName(uri.lastPathSegment ?: reference))
            ?: "image/jpeg"
    )
}

private fun declaredCoverMimeType(context: Context, uri: Uri): String? {
    val declared = runCatching { context.contentResolver.getType(uri) }.getOrNull()
    return imageMimeTypeOrNull(declared?.substringBefore(';')?.trim())
}

private fun imageMimeTypeOrNull(mimeType: String?): String? {
    return mimeType?.takeIf { it.startsWith("image/", ignoreCase = true) }
}

private val EDITABLE_COVER_MIME_TYPE_ALIASES = mapOf(
    "image/jpg" to "image/jpeg",
    "image/pjpeg" to "image/jpeg",
    "image/x-ms-bmp" to "image/bmp"
)

internal fun normalizeEditableCoverMimeType(mimeType: String): String {
    val lowercase = mimeType.lowercase(Locale.ROOT)
    return EDITABLE_COVER_MIME_TYPE_ALIASES[lowercase] ?: lowercase
}

internal fun coverExtensionForMimeType(mimeType: String): String {
    return when (normalizeEditableCoverMimeType(mimeType)) {
        "image/png" -> "png"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        "image/bmp" -> "bmp"
        else -> "jpg"
    }
}

private class CoverSignature(
    val mimeType: String,
    val minimumSize: Int,
    val magicByOffset: Map<Int, ByteArray>
) {
    fun matches(bytes: ByteArray): Boolean {
        return bytes.size >= minimumSize && magicByOffset.all { (offset, magic) -> bytes.hasMagicAt(offset, magic) }
    }
}

private fun ByteArray.hasMagicAt(offset: Int, magic: ByteArray): Boolean {
    return magic.indices.all { index -> this[offset + index] == magic[index] }
}

private fun magicBytes(vararg values: Int) = ByteArray(values.size) { index -> values[index].toByte() }

private fun asciiMagic(value: String) = value.toByteArray(Charsets.US_ASCII)

private val EDITABLE_COVER_SIGNATURES = listOf(
    CoverSignature("image/jpeg", 3, mapOf(0 to magicBytes(0xFF, 0xD8, 0xFF))),
    CoverSignature("image/png", 8, mapOf(0 to magicBytes(0x89, 0x50, 0x4E, 0x47))),
    CoverSignature("image/gif", 6, mapOf(0 to asciiMagic("GIF87a"))),
    CoverSignature("image/gif", 6, mapOf(0 to asciiMagic("GIF89a"))),
    CoverSignature("image/bmp", 2, mapOf(0 to asciiMagic("BM"))),
    CoverSignature("image/webp", 12, mapOf(0 to asciiMagic("RIFF"), 8 to asciiMagic("WEBP")))
)

internal fun detectEditableCoverMimeType(bytes: ByteArray): String? {
    return EDITABLE_COVER_SIGNATURES.firstOrNull { it.matches(bytes) }?.mimeType
}
