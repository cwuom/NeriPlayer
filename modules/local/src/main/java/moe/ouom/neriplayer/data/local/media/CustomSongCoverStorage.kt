package moe.ouom.neriplayer.data.local.media

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 */

import moe.ouom.neriplayer.data.local.media.cover.embeddedCoverCacheSampleSizeImpl
import moe.ouom.neriplayer.data.identity.stableKey
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import moe.ouom.neriplayer.network.http.awaitResponse
import moe.ouom.neriplayer.data.network.DataHttpClients
import moe.ouom.neriplayer.core.download.storage.metadata.MAX_SOURCE_COVER_BYTES
import moe.ouom.neriplayer.core.download.storage.metadata.isCoverPixelBudgetWithin
import moe.ouom.neriplayer.data.sync.CoverUrlMapper
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.common.io.readBytesLimited
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.common.logging.logFallback
import okhttp3.Request
import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.net.URLConnection
import java.util.Locale
import java.util.UUID
import okhttp3.OkHttpClient

object CustomSongCoverStorage {
    private const val DIRECTORY_NAME = "custom_song_covers"
    private const val BACKUP_DIRECTORY_NAME = "bak"
    private const val MAX_COVER_BYTES = MAX_SOURCE_COVER_BYTES
    private const val TAG = "CustomSongCover"

    internal var remoteCoverHttpClientProvider: () -> OkHttpClient = {
        DataHttpClients.shared
    }
    internal var remoteCoverImageValidator: (ByteArray) -> Boolean = { bytes ->
        isSafeCoverImage(bytes)
    }
    internal var remoteCoverMappingSink: ((String, String) -> Unit)? = null

    suspend fun importFromUri(
        context: Context,
        song: SongItem,
        sourceUri: Uri
    ): Uri? {
        var written: File? = null
        return try {
            withContext(Dispatchers.IO) { copyPickedCover(context, song, sourceUri) { target -> written = target } }
        } catch (cancelled: CancellationException) {
            // 写完才发现已经没人等结果，这份文件的地址不会再交给任何人
            written?.delete()
            throw cancelled
        }
    }

    private fun copyPickedCover(
        context: Context,
        song: SongItem,
        sourceUri: Uri,
        onTargetChosen: (File) -> Unit
    ): Uri? {
        val mimeType = context.contentResolver.getType(sourceUri)
        if (mimeType != null && !mimeType.startsWith("image/", ignoreCase = true)) {
            NPLogger.w(TAG, "Picked cover is not an image: song=${song.id}, mime=$mimeType")
            return null
        }

        val bytes = runCatching {
            context.contentResolver.openInputStream(sourceUri)?.use { input ->
                input.readBytesLimited(MAX_COVER_BYTES)
            }
        }.logFailure(TAG) { "Failed to read the picked cover: song=${song.id}, limit=$MAX_COVER_BYTES" }
            .getOrNull()?.takeIf { it.isNotEmpty() } ?: return null
        if (!remoteCoverImageValidator(bytes)) {
            NPLogger.w(TAG, "Picked cover cannot be decoded or is too large: song=${song.id}, bytes=${bytes.size}, mime=$mimeType")
            return null
        }

        val directory = File(context.filesDir, DIRECTORY_NAME)
        if (!directory.exists() && !directory.mkdirs()) {
            return null
        }

        val target = File(
            directory,
            "${song.id}_${System.currentTimeMillis()}_${UUID.randomUUID()}.${resolveExtension(context, sourceUri)}"
        )
        onTargetChosen(target)
        runCatching {
            target.outputStream().use { output -> output.write(bytes) }
        }.logFailure(TAG) { "Failed to save the picked cover: song=${song.id}" }.getOrNull() ?: run {
            target.delete()
            return null
        }
        return Uri.fromFile(target)
    }

    /**
     * keeps the cover that was present before a local tag is replaced
     * app-private copies survive embedded-cover cache invalidation and rescans
     */
    suspend fun persistOriginalCover(
        context: Context,
        song: SongItem,
        reference: String?
    ): String? = withContext(Dispatchers.IO) {
        val normalizedReference = reference
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?.takeUnless(::isMediaStoreCoverReference)
            ?: return@withContext null
        if (isRemoteReference(normalizedReference)) {
            return@withContext normalizedReference
        }

        val sourceUri = runCatching { normalizedReference.toUri() }.getOrNull()
        val sourceFile = resolveLocalFileReference(normalizedReference, sourceUri)
        val directory = File(context.filesDir, BACKUP_DIRECTORY_NAME)
        val persistentDirectory = runCatching { directory.canonicalFile }.getOrNull()
        if (sourceFile?.isDirectory == true) {
            if (persistentDirectory == null || !isInsideDirectory(sourceFile, persistentDirectory)) {
                return@withContext null
            }
            return@withContext findStoredOriginalCover(directory, song)
                ?.toURI()
                ?.toString()
        }
        if (sourceFile?.isFile == true && persistentDirectory != null &&
            isInsideDirectory(sourceFile, persistentDirectory)
        ) {
            return@withContext sourceFile.toURI().toString()
        }

        val declaredMimeType = sourceUri
            ?.takeIf { it.scheme.equals("content", ignoreCase = true) }
            ?.let { uri -> runCatching { context.contentResolver.getType(uri) }.getOrNull() }
        if (declaredMimeType != null &&
            !declaredMimeType.startsWith("image/", ignoreCase = true)
        ) {
            return@withContext normalizedReference
        }

        val contentUri = sourceUri?.takeIf {
            it.scheme.equals("content", ignoreCase = true)
        }
        val bytes = runCatching {
            when {
                sourceFile?.isFile == true -> sourceFile.inputStream().use { input ->
                    input.readBytesLimited(MAX_COVER_BYTES)
                }

                contentUri != null -> {
                    context.contentResolver.openInputStream(contentUri)?.use { input ->
                        input.readBytesLimited(MAX_COVER_BYTES)
                    }
                }

                else -> null
            }
        }.logFallback(TAG) { "Original cover cannot be copied, keeping the reference: song=${song.id}" }
            .getOrNull()?.takeIf { it.isNotEmpty() }
            ?: return@withContext normalizedReference

        if (!directory.exists() && !directory.mkdirs()) {
            return@withContext normalizedReference
        }

        val extension = resolveExtension(
            context = context,
            uri = sourceUri,
            fallbackName = sourceFile?.name ?: normalizedReference
        )
        val target = File(directory, originalCoverFileName(song, extension))
        if (target.isFile && target.length() > 0L) {
            return@withContext target.toURI().toString()
        }

        val temporary = File(
            directory,
            ".${target.name}.${UUID.randomUUID()}.tmp"
        )
        try {
            temporary.outputStream().use { output ->
                output.write(bytes)
                output.fd.sync()
            }
            if (!temporary.renameTo(target) && !target.isFile) {
                return@withContext normalizedReference
            }
            if (target.isFile && target.length() > 0L) {
                target.toURI().toString()
            } else {
                normalizedReference
            }
        } catch (error: Exception) {
            NPLogger.fallback(TAG, "Failed to back up the original cover, keeping the reference: song=${song.id}", error)
            normalizedReference
        } finally {
            if (temporary.exists()) {
                temporary.delete()
            }
        }
    }

    /**
     * downloads a remote cover only for an explicit user-selected replacement
     */
    suspend fun persistManuallySelectedRemoteCover(
        context: Context,
        sourceUrl: String?
    ): String? = withContext(Dispatchers.IO) {
        val normalizedSourceUrl = sourceUrl
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: return@withContext null
        if (!isRemoteReference(normalizedSourceUrl)) {
            return@withContext normalizedSourceUrl
        }
        persistRemoteCover(
            context = context,
            sourceUrl = normalizedSourceUrl
        )?.also { localReference ->
            val mappingSink = remoteCoverMappingSink
            if (mappingSink != null) {
                mappingSink(localReference, normalizedSourceUrl)
            } else {
                CoverUrlMapper.getInstance(context).saveCoverMapping(
                    localUrl = localReference,
                    networkUrl = normalizedSourceUrl
                )
            }
        }
    }

    suspend fun resolveLegacyOriginalCoverReference(
        context: Context,
        song: SongItem,
        references: Iterable<String?>
    ): String? {
        for (reference in references) {
            val normalizedReference = reference
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: continue
            if (!isDirectoryReference(normalizedReference)) continue

            val resolved = persistOriginalCover(
                context = context,
                song = song,
                reference = normalizedReference
            ) ?: continue
            if (!isDirectoryReference(resolved)) return resolved
        }
        return null
    }

    internal fun originalCoverFileName(song: SongItem, extension: String): String {
        val normalizedExtension = extension
            .trim()
            .lowercase(Locale.ROOT)
            .filter { it.isLetterOrDigit() }
            .take(8)
            .ifBlank { "jpg" }
        return "${sha256(song.stableKey())}.$normalizedExtension"
    }

    internal fun remoteCoverFileName(contentHash: String, extension: String): String {
        val normalizedExtension = extension
            .trim()
            .lowercase(Locale.ROOT)
            .filter { it.isLetterOrDigit() }
            .take(8)
            .ifBlank { "jpg" }
        return "$contentHash.$normalizedExtension"
    }

    internal fun isSafeCoverImage(bytes: ByteArray): Boolean {
        if (bytes.isEmpty() || bytes.size.toLong() > MAX_COVER_BYTES) return false
        val bounds = runCatching {
            BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { options ->
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            }
        }.getOrNull() ?: return false
        if (!isCoverPixelBudgetWithin(bounds.outWidth, bounds.outHeight)) return false
        return runCatching {
            val options = BitmapFactory.Options().apply {
                inSampleSize = embeddedCoverCacheSampleSizeImpl(
                    width = bounds.outWidth,
                    height = bounds.outHeight,
                    targetDimension = COVER_VALIDATION_TARGET_DIMENSION_PX
                )
                inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.let { bitmap ->
                bitmap.recycle()
                true
            } == true
        }.getOrDefault(false)
    }

    fun isRemoteReference(reference: String): Boolean {
        return reference.startsWith("http://", ignoreCase = true) ||
            reference.startsWith("https://", ignoreCase = true)
    }

    private const val COVER_VALIDATION_TARGET_DIMENSION_PX = 1_024

    fun isDirectoryReference(reference: String?): Boolean {
        val normalized = reference?.trim()?.takeIf { it.isNotBlank() } ?: return false
        val uri = runCatching { normalized.toUri() }.getOrNull()
        return resolveLocalFileReference(normalized, uri)?.isDirectory == true
    }

    private fun resolveLocalFileReference(reference: String, uri: Uri?): File? {
        return when {
            reference.startsWith("/", ignoreCase = false) -> File(reference)
            uri != null && uri.scheme.equals("file", ignoreCase = true) -> {
                uri.path?.let(::File)
            }
            reference.startsWith("file:", ignoreCase = true) -> {
                runCatching { File(URI(reference)) }.getOrNull()
            }
            else -> null
        }
    }

    private fun isInsideDirectory(file: File, directory: File): Boolean {
        val filePath = runCatching { file.canonicalPath }.getOrNull() ?: return false
        val directoryPath = runCatching { directory.canonicalPath }.getOrNull() ?: return false
        return filePath == directoryPath || filePath.startsWith("$directoryPath${File.separator}")
    }

    private fun findStoredOriginalCover(directory: File, song: SongItem): File? {
        val filePrefix = sha256(song.stableKey())
        return runCatching {
            directory.listFiles()
                ?.asSequence()
                ?.filter { file ->
                    file.isFile &&
                        file.length() > 0L &&
                        file.name.substringBeforeLast('.', file.name) == filePrefix
                }
                ?.maxByOrNull(File::lastModified)
        }.getOrNull()
    }

    private suspend fun persistRemoteCover(
        context: Context,
        sourceUrl: String
    ): String? {
        val request = runCatching {
            Request.Builder()
                .url(sourceUrl)
                .header("Accept", "image/*")
                .build()
        }.getOrNull() ?: return null
        val bytes = try {
            remoteCoverHttpClientProvider().newCall(request).awaitResponse { response ->
                if (!response.isSuccessful) return@awaitResponse null
                val contentType = response.header("Content-Type")
                    ?.substringBefore(';')
                    ?.trim()
                    ?.lowercase(Locale.ROOT)
                if (contentType != null && !contentType.startsWith("image/")) {
                    return@awaitResponse null
                }
                val body = response.body
                val contentLength = body.contentLength()
                if (contentLength > MAX_COVER_BYTES) return@awaitResponse null
                body.byteStream().use { input ->
                    input.readBytesLimited(MAX_COVER_BYTES)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            NPLogger.w(TAG, "Failed to download the cover: host=${request.url.host}", error)
            null
        }?.takeIf { it.isNotEmpty() } ?: return null
        currentCoroutineContext().ensureActive()
        if (!remoteCoverImageValidator(bytes)) {
            NPLogger.w(TAG, "Downloaded cover cannot be decoded or is too large: host=${request.url.host}, bytes=${bytes.size}")
            return null
        }
        currentCoroutineContext().ensureActive()
        // 网络封面先保存为应用内输入, 最终本体由音频旁的 Covers 侧载承载
        return persistCoverBytes(
            context = context,
            bytes = bytes,
            extension = request.url.pathSegments.last().substringAfterLast('.', "")
        )
    }

    /**
     * 保存已经压缩好的待嵌入封面；按内容寻址，同专辑多首歌共用一份文件
     */
    suspend fun persistPreparedCover(
        context: Context,
        bytes: ByteArray,
        extension: String = "jpg"
    ): String? = withContext(Dispatchers.IO) {
        if (!remoteCoverImageValidator(bytes)) return@withContext null
        persistCoverBytes(context, bytes, extension)
    }

    /** 同内容的封面已经保存过时返回其引用，提交时不会新建文件 */
    suspend fun findPreparedCover(
        context: Context,
        bytes: ByteArray,
        extension: String = "jpg"
    ): String? = withContext(Dispatchers.IO) {
        findStoredCover(File(context.filesDir, DIRECTORY_NAME), bytes, extension)?.toURI()?.toString()
    }

    /** 删除自定义封面目录中的文件；目录外的引用一律忽略 */
    suspend fun deletePreparedCover(context: Context, reference: String): Boolean = withContext(Dispatchers.IO) {
        val file = resolveLocalFileReference(reference, runCatching { reference.toUri() }.getOrNull())
            ?.takeIf { it.isFile && isInsideDirectory(it, File(context.filesDir, DIRECTORY_NAME)) }
            ?: return@withContext false
        file.delete()
    }

    private fun findStoredCover(directory: File, bytes: ByteArray, extension: String): File? {
        val contentHash = sha256(bytes)
        val target = File(directory, remoteCoverFileName(contentHash, extension))
        if (target.isFile && target.length() == bytes.size.toLong()) return target
        return directory.listFiles()?.firstOrNull { file ->
            file.isFile && file.length() > 0L && file.name.substringBeforeLast('.') == contentHash
        }
    }

    private fun persistCoverBytes(
        context: Context,
        bytes: ByteArray,
        extension: String
    ): String? {
        val directory = File(context.filesDir, DIRECTORY_NAME)
        if (!directory.exists() && !directory.mkdirs()) return null
        findStoredCover(directory, bytes, extension)?.let { return it.toURI().toString() }
        val target = File(directory, remoteCoverFileName(sha256(bytes), extension))

        val temporary = File(directory, ".${target.name}.${UUID.randomUUID()}.tmp")
        return try {
            temporary.outputStream().use { output ->
                output.write(bytes)
                output.fd.sync()
            }
            if (!temporary.renameTo(target) && !target.isFile) {
                null
            } else {
                target.takeIf { file -> file.isFile && file.length() > 0L }
                    ?.toURI()
                    ?.toString()
            }
        } catch (error: Exception) {
            NPLogger.w(TAG, "Failed to store a cover file: bytes=${bytes.size}", error)
            null
        } finally {
            if (temporary.exists()) temporary.delete()
        }
    }

    private fun resolveExtension(
        context: Context,
        uri: Uri?,
        fallbackName: String
    ): String {
        val displayName = uri?.let { sourceUri ->
            runCatching {
                context.contentResolver.query(
                    sourceUri,
                    arrayOf(OpenableColumns.DISPLAY_NAME),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
                }
            }.getOrNull()
        }
        val fileName = displayName
            ?: uri?.lastPathSegment
            ?: fallbackName
        val fromName = fileName.substringAfterLast('.', "")
            .lowercase(Locale.ROOT)
            .filter { it.isLetterOrDigit() }
            .take(8)
            .takeIf { it.isNotBlank() }
        if (fromName != null) {
            return fromName
        }

        val fromMimeType = uri?.let { sourceUri ->
            runCatching { context.contentResolver.getType(sourceUri) }.getOrNull()
        }?.substringAfter('/', "")
            ?.substringAfter('+', "")
            ?.lowercase(Locale.ROOT)
            ?.filter { it.isLetterOrDigit() }
            ?.take(8)
            ?.takeIf { it.isNotBlank() }
        if (fromMimeType != null) {
            return fromMimeType
        }

        return URLConnection.guessContentTypeFromName(fileName)
            ?.substringAfter('/', "")
            ?.lowercase(Locale.ROOT)
            ?.filter { it.isLetterOrDigit() }
            ?.take(8)
            ?.takeIf { it.isNotBlank() }
            ?: "jpg"
    }

    private fun sha256(value: String): String {
        return sha256(value.toByteArray(Charsets.UTF_8))
    }

    private fun sha256(value: ByteArray): String {
        return MessageDigest.getInstance("SHA-256")
            .digest(value)
            .joinToString(separator = "") { byte -> "%02x".format(byte) }
    }

    private fun resolveExtension(context: Context, uri: Uri): String {
        val displayName = runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
            }
        }.getOrNull()
        val fileName = displayName ?: uri.lastPathSegment.orEmpty()
        val fromName = fileName.substringAfterLast('.', "")
            .lowercase()
            .takeIf { it.isNotBlank() }
        if (fromName != null) {
            return fromName
        }

        val fromMimeType = context.contentResolver.getType(uri)
            ?.substringAfter('/', "")
            ?.substringAfter('+', "")
            ?.lowercase()
            ?.takeIf { it.isNotBlank() }
        if (fromMimeType != null) {
            return fromMimeType
        }

        return URLConnection.guessContentTypeFromName(fileName)
            ?.substringAfter('/', "")
            ?.lowercase()
            ?.takeIf { it.isNotBlank() }
            ?: "jpg"
    }
}
