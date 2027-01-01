package moe.ouom.neriplayer.data.settings.font

import android.content.Context
import android.database.Cursor
import android.graphics.Typeface
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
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
     * 将外部字体文件校验并托管到私有目录，但不删除旧字体文件。
     * 调用方应在 DataStore / 启动快照持久化成功后再调用 [pruneManagedFontsExcept]，
     * 避免持久化失败或进程中断时把旧字体提前删掉。
     */
    suspend fun importFromUri(
        context: Context,
        sourceUri: Uri,
        typefaceValidator: ((File) -> Boolean)? = null,
        onValidated: ((file: File, inspection: AppFontInspection, typeface: Typeface) -> Unit)? = null
    ): AppFontImportResult = withContext(Dispatchers.IO) {
        storageMutex.withLock {
            importFromUriLocked(context, sourceUri, typefaceValidator, onValidated)
        }
    }

    /**
     * 在同一把存储互斥锁内串行执行「导入校验 -> 持久化 -> 清理旧文件/失败回滚」，
     * 避免多窗口或并发调用时某次清理误删另一侧尚未完成持久化的新字体文件。
     */
    suspend fun importAndPersist(
        context: Context,
        sourceUri: Uri,
        readPreviousPath: () -> String? = { null },
        onPersist: suspend (filePath: String, displayName: String) -> Unit,
        onRollback: suspend (newPath: String) -> Unit = {},
        typefaceValidator: ((File) -> Boolean)? = null,
        onValidated: ((file: File, inspection: AppFontInspection, typeface: Typeface) -> Unit)? = null
    ): AppFontImportResult = withContext(Dispatchers.IO) {
        storageMutex.withLock {
            val previousPath = readPreviousPath()
            val result = importFromUriLocked(context, sourceUri, typefaceValidator, onValidated)
            if (result !is AppFontImportResult.Success) {
                return@withLock result
            }
            commitImportedFontLocked(context, result, previousPath, onPersist, onRollback)
        }
    }

    /**
     * 在同一把存储互斥锁内串行执行「清空持久化设置 -> 删除托管字体文件」，
     * 避免与并发导入交错导致新导入字体被重置流程误删。
     */
    suspend fun resetAndClear(
        context: Context,
        readPreviousPath: () -> String? = { null },
        onClearPersisted: suspend () -> Unit,
        onAfterClear: suspend () -> Unit = {}
    ) = withContext(Dispatchers.IO) {
        storageMutex.withLock {
            val previousPath = readPreviousPath()
            onClearPersisted()
            deleteManagedFontLocked(context, previousPath, keepCanonical = null)
            clearAllManagedFontsLocked(context)
            runCatching { onAfterClear() }
                .onFailure { error -> NPLogger.w(TAG, "Failed post-reset custom font cleanup", error) }
        }
    }

    suspend fun pruneManagedFontsExcept(
        context: Context,
        keepPath: String?,
        extraPreviousPath: String? = null
    ) = withContext(Dispatchers.IO) {
        storageMutex.withLock {
            pruneManagedFontsExceptLocked(context, keepPath, extraPreviousPath)
        }
    }

    suspend fun deleteManagedFont(
        context: Context,
        path: String?,
        keepPath: String? = null
    ) = withContext(Dispatchers.IO) {
        storageMutex.withLock {
            val keepCanonical = keepPath?.let { canonicalPathOrNull(File(it)) }
            deleteManagedFontLocked(context, path, keepCanonical)
        }
    }

    suspend fun clearAllManagedFonts(context: Context) = withContext(Dispatchers.IO) {
        storageMutex.withLock {
            clearAllManagedFontsLocked(context)
        }
    }

    private fun importFromUriLocked(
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
        val copyError = copyStreamWithLimit(context, sourceUri, tempFile)
        if (copyError != null) {
            tempFile.delete()
            return copyError
        }
        val inspection = when (val result = AppFontInspector.inspectFontFile(tempFile)) {
            is AppFontInspectResult.Valid -> result.inspection
            AppFontInspectResult.UnsupportedFormat -> {
                tempFile.delete()
                return AppFontImportResult.UnsupportedFormat
            }
            AppFontInspectResult.InvalidFont -> {
                tempFile.delete()
                return AppFontImportResult.InvalidFont
            }
        }
        val validatedTypeface = validateTempFont(tempFile, typefaceValidator)
            ?: run {
                tempFile.delete()
                return AppFontImportResult.InvalidFont
            }
        val targetFile = promoteTempFont(directory, tempFile, inspection.format.extension)
            ?: return AppFontImportResult.IoError
        if (validatedTypeface is ValidatedFont.Loaded) {
            runCatching { onValidated?.invoke(targetFile, inspection, validatedTypeface.typeface) }
                .onFailure { error -> NPLogger.w(TAG, "Failed to prime custom font cache", error) }
        }
        return AppFontImportResult.Success(
            filePath = targetFile.absolutePath,
            displayName = AppFontInspector.normalizeFontDisplayName(
                rawName = metadata.displayName,
                fallbackExtension = inspection.format.extension
            )
        )
    }

    private suspend fun commitImportedFontLocked(
        context: Context,
        result: AppFontImportResult.Success,
        previousPath: String?,
        onPersist: suspend (filePath: String, displayName: String) -> Unit,
        onRollback: suspend (newPath: String) -> Unit
    ): AppFontImportResult {
        val persisted = persistImportedFont(result, onPersist)
        if (persisted) {
            pruneManagedFontsExceptLocked(
                context = context,
                keepPath = result.filePath,
                extraPreviousPath = previousPath
            )
            return result
        }
        deleteManagedFontLocked(context, result.filePath, keepCanonical = null)
        runCatching { onRollback(result.filePath) }
            .onFailure { error -> NPLogger.w(TAG, "Failed to run custom font rollback hook", error) }
        return AppFontImportResult.IoError
    }

    private suspend fun persistImportedFont(
        result: AppFontImportResult.Success,
        onPersist: suspend (filePath: String, displayName: String) -> Unit
    ): Boolean = try {
        onPersist(result.filePath, result.displayName)
        true
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        NPLogger.w(TAG, "Failed to persist imported custom font path", error)
        false
    }

    private fun pruneManagedFontsExceptLocked(
        context: Context,
        keepPath: String?,
        extraPreviousPath: String?
    ) {
        val directory = managedDirectory(context)
        val keepCanonical = keepPath?.let { canonicalPathOrNull(File(it)) }
        directory.listFiles()
            ?.filter { it.name.startsWith(FILE_NAME_PREFIX) && canonicalPathOrNull(it) != keepCanonical }
            ?.forEach(File::delete)
        deleteManagedFontLocked(context, extraPreviousPath, keepCanonical)
    }

    private fun clearAllManagedFontsLocked(context: Context) {
        managedDirectory(context).listFiles()?.forEach(File::delete)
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

    private fun deleteManagedFontLocked(context: Context, path: String?, keepCanonical: String?) {
        val file = resolveManagedCandidate(context, path) ?: return
        if (keepCanonical != null && canonicalPathOrNull(file) == keepCanonical) return
        if (file.exists()) {
            file.delete()
        }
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

    internal fun copyCapped(input: InputStream, target: File): AppFontImportResult? {
        val buffer = ByteArray(COPY_BUFFER_BYTES)
        var totalBytes = 0L
        target.outputStream().use { output ->
            while (true) {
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

    private fun managedDirectory(context: Context): File = File(context.filesDir, DIRECTORY_NAME)

    private fun canonicalPathOrNull(file: File): String? = runCatching { file.canonicalPath }.getOrNull()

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
