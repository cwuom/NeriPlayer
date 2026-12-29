package moe.ouom.neriplayer.ui.component.lyrics

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Resources
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger

private const val ORIGINALS_DIR_NAME = "lyric_lrc_originals"
private const val UNFINISHED_SUFFIX = ".part"
private const val MAX_COPY_NAME_LENGTH = 80

/** 没能放回去的原文件：[savedTo] 是这次另存好的，写成在文件管理里看到的位置，[waiting] 是还有没存成的 */
internal data class LyricLrcOriginalsReport(val savedTo: List<String> = emptyList(), val waiting: Boolean = false) {
    fun messages(resources: Resources): List<String> = buildList {
        if (savedTo.isNotEmpty()) {
            add(resources.getString(CoreCommonR.string.lyric_export_original_saved, savedTo.joinToString()))
        }
        if (waiting) add(resources.getString(CoreCommonR.string.lyric_export_original_kept))
    }
}

/**
 * 覆盖已有歌词文件时先留下的原文件
 *
 * 新的写好了，或者原来的放回去了才删。放不回去就另存到「下载」，连「下载」也存不进去（多半是空间满了）就留着，
 * 下次导出时再试；写到一半应用被系统关掉时留下的也一样。所以不放在会被清理的缓存目录里
 */
internal object LyricLrcOriginals {
    /** 正在导出的那几份，还轮不到另存 */
    private val inUse: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** 读不出来、没有读全，或者手机已经放不下这一份时是 null */
    fun keep(context: Context, uri: Uri, document: LrcDocument): File? {
        val id = UUID.randomUUID().toString()
        inUse += id
        val unfinished = File(directory(context), "$id$UNFINISHED_SUFFIX")
        val copy = File(File(directory(context), id), copyName(document.name))
        return runCatching {
            copy.parentFile?.mkdirs()
            val input = context.contentResolver.openInputStream(uri) ?: throw IOException("No input stream")
            input.use { source -> unfinished.outputStream().use { source.copyTo(it) } }
            val size = document.size ?: 0L
            if (unfinished.length() < size) throw IOException("Only ${unfinished.length()} of $size bytes could be read")
            if (!unfinished.renameTo(copy)) throw IOException("Could not finish the copy")
            copy
        }.onFailure { error ->
            unfinished.delete()
            discard(copy)
            NPLogger.w("LyricExport", "Could not keep a copy of the existing file", error)
        }.getOrNull()
    }

    /** 已经用不上了 */
    fun discard(copy: File) {
        copy.parentFile?.let { entry ->
            entry.deleteRecursively()
            inUse -= entry.name
        }
    }

    /** 没能放回去，等着另存 */
    fun handOver(copy: File) {
        copy.parentFile?.let { inUse -= it.name }
    }

    /** 把没能放回去的存到「下载」，这次的和以前留下的都算；存不进去的留到下次 */
    @Synchronized
    fun saveWaiting(context: Context): LyricLrcOriginalsReport {
        val entries = directory(context).listFiles().orEmpty().filter { it.name.removeSuffix(UNFINISHED_SUFFIX) !in inUse }
        // 还没有留完整的那种，原文件也还没有动过，没有东西要还
        val (complete, unfinished) = entries.partition { !it.listFiles().isNullOrEmpty() }
        unfinished.forEach(File::deleteRecursively)
        val savedTo = complete.mapNotNull { entry ->
            saveToDownloads(context, entry.listFiles().orEmpty().first())?.also { entry.deleteRecursively() }
        }
        return LyricLrcOriginalsReport(savedTo, waiting = savedTo.size < complete.size)
    }

    private fun directory(context: Context): File = File(context.noBackupFilesDir, ORIGINALS_DIR_NAME)

    private fun copyName(name: String?): String = name.orEmpty()
        .replace(LrcUnsafeNameCharacters, "-")
        .takeLast(MAX_COPY_NAME_LENGTH)
        .trim(' ', '.')
        .ifBlank { "lyrics.lrc" }
}

private fun saveToDownloads(context: Context, copy: File): String? = runCatching {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        insertIntoDownloads(context, copy)
    } else {
        copyIntoDownloads(context, copy)
    }
}.onFailure { error ->
    NPLogger.w("LyricExport", "Could not save the original file to Downloads", error)
}.getOrNull()

@RequiresApi(Build.VERSION_CODES.Q)
private fun insertIntoDownloads(context: Context, copy: File): String {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, copy.name)
        put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        ?: throw IOException("No record in Downloads")
    try {
        val output = resolver.openOutputStream(uri) ?: throw IOException("No output stream")
        output.use { target -> copy.inputStream().use { it.copyTo(target) } }
        // 没有公开的文件别的应用看不到，过几天系统还会删掉，那样不算存好
        val published = resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        if (published != 1) throw IOException("The file in Downloads could not be published")
    } catch (error: Exception) {
        runCatching { resolver.delete(uri, null, null) }
        throw error
    }
    // 重名时系统会换一个名字
    return "${Environment.DIRECTORY_DOWNLOADS}/${savedName(context, uri) ?: copy.name}"
}

private fun savedName(context: Context, uri: Uri): String? = runCatching {
    context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    }
}.getOrNull()

/** 安卓 9 没有给存储权限时写不进公共的「下载」，放到文件管理同样打得开的应用目录 */
private fun copyIntoDownloads(context: Context, copy: File): String {
    val canWrite = ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
        PackageManager.PERMISSION_GRANTED
    val directory = if (canWrite) {
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
    } else {
        context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
    } ?: throw IOException("No shared storage")
    directory.mkdirs()
    val target = generateSequence(0) { it + 1 }
        .map { File(directory, if (it == 0) copy.name else "$it-${copy.name}") }
        .first { !it.exists() }
    runCatching { copy.copyTo(target) }.onFailure { target.delete() }.getOrThrow()
    return target.relativeToOrSelf(Environment.getExternalStorageDirectory()).path
}
