package moe.ouom.neriplayer.data.settings.font

import android.content.Context
import android.database.Cursor
import android.graphics.Typeface
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import java.io.File
import java.io.InputStream

sealed interface AppFontImportResult {
    data class Success(val filePath: String, val displayName: String) : AppFontImportResult
    data object UnsupportedFormat : AppFontImportResult
    data object FileTooLarge : AppFontImportResult
    data object InvalidFont : AppFontImportResult
    data object IoError : AppFontImportResult
}

private data class FontSourceMetadata(
    val displayName: String?,
    val sizeBytes: Long?
)

private const val TAG = "AppFontStorage"
private const val DIRECTORY_NAME = "custom_font"
private const val FILE_NAME_PREFIX = "font"
private const val TEMP_FILE_NAME = "$FILE_NAME_PREFIX.tmp"
private const val COPY_BUFFER_BYTES = 16 * 1024

object AppFontStorage {
    suspend fun importFromUri(
        context: Context,
        sourceUri: Uri,
        previousPath: String? = null,
        typefaceValidator: (File) -> Boolean = ::isLoadableSystemTypeface
    ): AppFontImportResult = withContext(Dispatchers.IO) {
        val metadata = querySourceMetadata(context, sourceUri)
        val rawExtension = metadata.displayName?.substringAfterLast('.', "")?.lowercase()?.takeIf { it.isNotBlank() }
        if (rawExtension != null && !AppFontInspector.isSupportedExtension(rawExtension)) {
            return@withContext AppFontImportResult.UnsupportedFormat
        }
        if (metadata.sizeBytes != null && metadata.sizeBytes > MAX_CUSTOM_FONT_BYTES) {
            return@withContext AppFontImportResult.FileTooLarge
        }
        val directory = managedDirectory(context).apply { mkdirs() }
        val tempFile = File(directory, TEMP_FILE_NAME)
        val copyResult = copyStreamWithLimit(context, sourceUri, tempFile)
        if (copyResult != null) {
            tempFile.delete()
            return@withContext copyResult
        }
        val inspection = when (val result = AppFontInspector.inspectFontFile(tempFile)) {
            is AppFontInspectResult.Valid -> result.inspection
            AppFontInspectResult.UnsupportedFormat -> {
                tempFile.delete()
                return@withContext AppFontImportResult.UnsupportedFormat
            }
            AppFontInspectResult.InvalidFont -> {
                tempFile.delete()
                return@withContext AppFontImportResult.InvalidFont
            }
        }
        if (!runCatching { typefaceValidator(tempFile) }.getOrDefault(false)) {
            tempFile.delete()
            return@withContext AppFontImportResult.InvalidFont
        }
        val targetFile = promoteTempFont(directory, tempFile, inspection.format.extension)
            ?: return@withContext AppFontImportResult.IoError
        cleanupOldManagedFonts(directory, keepFile = targetFile)
        deleteManagedFont(context, previousPath, keepPath = targetFile.absolutePath)
        AppFontImportResult.Success(
            filePath = targetFile.absolutePath,
            displayName = AppFontInspector.normalizeFontDisplayName(
                rawName = metadata.displayName,
                fallbackExtension = inspection.format.extension
            )
        )
    }

    suspend fun deleteManagedFont(
        context: Context,
        path: String?,
        keepPath: String? = null
    ) = withContext(Dispatchers.IO) {
        val file = resolveManagedCandidate(context, path) ?: return@withContext
        val keepCanonical = keepPath?.let { runCatching { File(it).canonicalPath }.getOrNull() }
        if (keepCanonical != null && file.canonicalPath == keepCanonical) return@withContext
        if (file.exists()) {
            file.delete()
        }
    }

    suspend fun clearAllManagedFonts(context: Context) = withContext(Dispatchers.IO) {
        managedDirectory(context).listFiles()?.forEach(File::delete)
    }

    fun resolveManagedFontFile(context: Context, path: String?): File? {
        val candidate = resolveManagedCandidate(context, path) ?: return null
        if (!candidate.isFile || !candidate.canRead()) return null
        val size = candidate.length()
        if (size <= 0L || size > MAX_CUSTOM_FONT_BYTES) return null
        return candidate
    }

    private fun copyStreamWithLimit(
        context: Context,
        sourceUri: Uri,
        tempFile: File
    ): AppFontImportResult? {
        val stream = runCatching { context.contentResolver.openInputStream(sourceUri) }.getOrNull()
        if (stream == null) {
            NPLogger.w(TAG, "Custom font source returned no stream: scheme=${sourceUri.scheme}, authority=${sourceUri.authority}")
            return AppFontImportResult.IoError
        }
        return runCatching {
            stream.use { input -> copyCapped(input, tempFile) }
        }.getOrElse { error ->
            NPLogger.w(TAG, "Failed to copy custom font from source URI", error)
            AppFontImportResult.IoError
        }
    }

    private fun copyCapped(input: InputStream, target: File): AppFontImportResult? {
        val buffer = ByteArray(COPY_BUFFER_BYTES)
        var totalBytes = 0L
        target.outputStream().use { output ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                totalBytes += read
                if (totalBytes > MAX_CUSTOM_FONT_BYTES) {
                    return AppFontImportResult.FileTooLarge
                }
                output.write(buffer, 0, read)
            }
        }
        return if (totalBytes == 0L) AppFontImportResult.InvalidFont else null
    }

    private fun promoteTempFont(directory: File, tempFile: File, extension: String): File? {
        val targetFile = File(directory, "${FILE_NAME_PREFIX}_${System.currentTimeMillis()}.$extension")
        if (tempFile.renameTo(targetFile)) return targetFile
        return runCatching {
            tempFile.copyTo(targetFile, overwrite = true)
            tempFile.delete()
            targetFile
        }.getOrElse { error ->
            NPLogger.w(TAG, "Failed to finalize custom font file", error)
            tempFile.delete()
            null
        }
    }

    private fun cleanupOldManagedFonts(directory: File, keepFile: File) {
        directory.listFiles()
            ?.filter { it.name.startsWith(FILE_NAME_PREFIX) && it.absolutePath != keepFile.absolutePath }
            ?.forEach(File::delete)
    }

    private fun managedDirectory(context: Context): File = File(context.filesDir, DIRECTORY_NAME)

    private fun resolveManagedCandidate(context: Context, path: String?): File? {
        if (path.isNullOrBlank()) return null
        val managedRoot = runCatching { managedDirectory(context).canonicalFile }.getOrNull() ?: return null
        val candidate = runCatching { File(path).canonicalFile }.getOrNull() ?: return null
        val rootPath = managedRoot.path.trimEnd(File.separatorChar) + File.separatorChar
        return candidate.takeIf { it.path.startsWith(rootPath) }
    }

    private fun querySourceMetadata(context: Context, uri: Uri): FontSourceMetadata = runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
            null,
            null,
            null
        )?.use(::extractSourceMetadata)
    }.getOrNull() ?: FontSourceMetadata(displayName = null, sizeBytes = null)

    private fun extractSourceMetadata(cursor: Cursor): FontSourceMetadata {
        if (!cursor.moveToFirst()) return FontSourceMetadata(displayName = null, sizeBytes = null)
        val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
        val name = if (nameIndex >= 0 && !cursor.isNull(nameIndex)) cursor.getString(nameIndex) else null
        val size = if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) cursor.getLong(sizeIndex) else null
        return FontSourceMetadata(displayName = name, sizeBytes = size?.takeIf { it >= 0L })
    }

    private fun isLoadableSystemTypeface(file: File): Boolean =
        runCatching { Typeface.Builder(file).build() != null }.getOrDefault(false)
}
