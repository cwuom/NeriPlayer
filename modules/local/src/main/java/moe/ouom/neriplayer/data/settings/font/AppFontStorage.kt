package moe.ouom.neriplayer.data.settings.font

import android.content.Context
import android.database.Cursor
import android.graphics.Typeface
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import java.io.File
import java.io.InputStream
import java.util.UUID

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
private const val COPY_BUFFER_BYTES = 16 * 1024

object AppFontStorage {
    private val storageMutex = Mutex()

    /**
     * 在同一把锁内完成「复制校验 -> 保存设置 -> 清理旧文件」，多窗口同时导入时不会误删对方刚存好的字体
     * 复制阶段可以随页面取消；新文件就位后必须做完，否则设置和文件会对不上
     */
    suspend fun importAndPersist(
        context: Context,
        sourceUri: Uri,
        onPersist: suspend (filePath: String, displayName: String) -> Unit,
        onRollback: suspend (newPath: String) -> Unit = {},
        typefaceValidator: ((File) -> Boolean)? = null,
        onValidated: ((file: File, inspection: AppFontInspection, typeface: Typeface) -> Unit)? = null
    ): AppFontImportResult = withContext(Dispatchers.IO) {
        storageMutex.withLock {
            val result = importFromUriLocked(context, sourceUri, typefaceValidator, onValidated)
            if (result !is AppFontImportResult.Success) return@withLock result
            withContext(NonCancellable) {
                commitImportedFontLocked(context, result, onPersist, onRollback)
            }
        }
    }

    /** 先清空设置再删文件；与导入共用一把锁，并且开始后不会因页面关闭而只做一半 */
    suspend fun resetAndClear(
        context: Context,
        onClearPersisted: suspend () -> Unit,
        onAfterClear: () -> Unit = {}
    ) = withContext(Dispatchers.IO) {
        storageMutex.withLock {
            withContext(NonCancellable) {
                onClearPersisted()
                deleteManagedFontsLocked(context, keepPath = null)
                onAfterClear()
            }
        }
    }

    suspend fun clearAllManagedFonts(context: Context) = withContext(Dispatchers.IO) {
        storageMutex.withLock {
            deleteManagedFontsLocked(context, keepPath = null)
        }
    }

    private suspend fun importFromUriLocked(
        context: Context,
        sourceUri: Uri,
        typefaceValidator: ((File) -> Boolean)?,
        onValidated: ((file: File, inspection: AppFontInspection, typeface: Typeface) -> Unit)?
    ): AppFontImportResult {
        val metadata = querySourceMetadata(context, sourceUri)
        if (AppFontInspector.hasRejectedExtension(metadata.displayName)) {
            return AppFontImportResult.UnsupportedFormat
        }
        if (metadata.sizeBytes != null && metadata.sizeBytes > MAX_CUSTOM_FONT_BYTES) {
            return AppFontImportResult.FileTooLarge
        }
        val directory = managedDirectory(context).apply { mkdirs() }
        val tempFile = runCatching {
            File.createTempFile("${FILE_NAME_PREFIX}_", ".tmp", directory)
        }.getOrElse { error ->
            NPLogger.w(TAG, "Failed to allocate temporary custom font file", error)
            return AppFontImportResult.IoError
        }
        // 成功时临时文件已经改名，其余出口（包括取消）都要删掉它
        return try {
            copyStreamWithLimit(context, sourceUri, tempFile)
                ?: acceptCopiedFont(directory, tempFile, metadata.displayName, typefaceValidator, onValidated)
        } finally {
            tempFile.delete()
        }
    }

    private fun acceptCopiedFont(
        directory: File,
        tempFile: File,
        sourceName: String?,
        typefaceValidator: ((File) -> Boolean)?,
        onValidated: ((file: File, inspection: AppFontInspection, typeface: Typeface) -> Unit)?
    ): AppFontImportResult {
        val inspection = when (val result = AppFontInspector.inspectFontFile(tempFile)) {
            is AppFontInspectResult.Valid -> result.inspection
            AppFontInspectResult.UnsupportedFormat -> return AppFontImportResult.UnsupportedFormat
            AppFontInspectResult.InvalidFont -> return AppFontImportResult.InvalidFont
        }
        val validated = validateTempFont(tempFile, typefaceValidator) ?: return AppFontImportResult.InvalidFont
        val targetFile = promoteTempFont(directory, tempFile, inspection.format.extension)
            ?: return AppFontImportResult.IoError
        if (validated is ValidatedFont.Loaded) {
            runCatching { onValidated?.invoke(targetFile, inspection, validated.typeface) }
                .onFailure { error -> NPLogger.w(TAG, "Failed to prime custom font cache", error) }
        }
        return AppFontImportResult.Success(
            filePath = targetFile.absolutePath,
            displayName = AppFontInspector.normalizeFontDisplayName(
                rawName = sourceName,
                fallbackExtension = inspection.format.extension
            )
        )
    }

    private suspend fun commitImportedFontLocked(
        context: Context,
        result: AppFontImportResult.Success,
        onPersist: suspend (filePath: String, displayName: String) -> Unit,
        onRollback: suspend (newPath: String) -> Unit
    ): AppFontImportResult {
        try {
            onPersist(result.filePath, result.displayName)
        } catch (error: Exception) {
            NPLogger.w(TAG, "Failed to persist imported custom font path", error)
            File(result.filePath).delete()
            onRollback(result.filePath)
            return AppFontImportResult.IoError
        }
        deleteManagedFontsLocked(context, keepPath = result.filePath)
        return result
    }

    private fun deleteManagedFontsLocked(context: Context, keepPath: String?) {
        val keep = keepPath?.let(::File)?.name
        managedDirectory(context).listFiles()?.filter { it.name != keep }?.forEach(File::delete)
    }

    fun resolveManagedFontFile(context: Context, path: String?): File? {
        val candidate = resolveManagedCandidate(context, path) ?: return null
        if (!candidate.isFile || !candidate.canRead()) return null
        val size = candidate.length()
        if (size <= 0L || size > MAX_CUSTOM_FONT_BYTES) return null
        return candidate
    }

    private sealed interface ValidatedFont {
        data class Loaded(val typeface: Typeface) : ValidatedFont
        data object Accepted : ValidatedFont
    }

    private fun validateTempFont(
        tempFile: File,
        typefaceValidator: ((File) -> Boolean)?
    ): ValidatedFont? {
        if (typefaceValidator != null) {
            return if (runCatching { typefaceValidator(tempFile) }.getOrDefault(false)) {
                ValidatedFont.Accepted
            } else {
                null
            }
        }
        val loaded = runCatching { Typeface.Builder(tempFile).build() }.getOrNull() ?: return null
        return ValidatedFont.Loaded(loaded)
    }

    private suspend fun copyStreamWithLimit(
        context: Context,
        sourceUri: Uri,
        tempFile: File
    ): AppFontImportResult? {
        val stream = runCatching { context.contentResolver.openInputStream(sourceUri) }.getOrNull()
        if (stream == null) {
            NPLogger.w(TAG, "Custom font source returned no stream: scheme=${sourceUri.scheme}, authority=${sourceUri.authority}")
            return AppFontImportResult.IoError
        }
        return try {
            stream.use { input -> copyCapped(input, tempFile) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            NPLogger.w(TAG, "Failed to copy custom font from source URI", error)
            AppFontImportResult.IoError
        }
    }

    /** 大文件或网盘文件可能要读很久，每读一块都看一眼页面是否已经关闭 */
    internal suspend fun copyCapped(input: InputStream, target: File): AppFontImportResult? {
        val buffer = ByteArray(COPY_BUFFER_BYTES)
        var totalBytes = 0L
        target.outputStream().use { output ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                if (read == 0) {
                    val single = input.read()
                    if (single < 0) break
                    totalBytes += 1L
                    if (totalBytes > MAX_CUSTOM_FONT_BYTES) {
                        return AppFontImportResult.FileTooLarge
                    }
                    output.write(single)
                    continue
                }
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
        val suffix = UUID.randomUUID().toString().replace("-", "").take(8)
        val targetFile = File(directory, "${FILE_NAME_PREFIX}_${System.currentTimeMillis()}_$suffix.$extension")
        if (tempFile.renameTo(targetFile)) return targetFile
        return runCatching { tempFile.copyTo(targetFile, overwrite = true) }.getOrElse { error ->
            NPLogger.w(TAG, "Failed to finalize custom font file", error)
            targetFile.delete()
            null
        }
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
}
