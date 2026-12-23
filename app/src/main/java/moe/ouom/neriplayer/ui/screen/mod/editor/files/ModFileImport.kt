package moe.ouom.neriplayer.ui.screen.mod.editor.files

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.mod.pack.WorkingFile
import moe.ouom.neriplayer.ui.feedback.launchOrShowUnavailable
import moe.ouom.neriplayer.ui.screen.mod.editor.ModEditorPageState

/** 从手机里选来的文件。[skipped] 是用不了的那几个，太大、种类不认识，或者读不出来 */
internal class ModPickedFiles(val files: Map<String, WorkingFile>, val skipped: List<String>)

/** 选来的一个文件。[open] 打不开时为空，也可能抛出 IOException */
internal class ModFileSource(val name: String, val open: () -> InputStream?)

/** 一起选来的同名文件换个名字。全部加起来超过一个包能装的大小，后面的就不要了，免得占满内存 */
internal fun readPicked(sources: List<ModFileSource>): ModPickedFiles {
    val files = LinkedHashMap<String, WorkingFile>()
    val skipped = ArrayList<String>()
    var left = ModPackage.MAX_TOTAL_BYTES
    for (source in sources) {
        val path = ModFilePaths.placeFor(source.name)
        val bytes = if (path == null) null else readLimited(source, minOf(left, ModPackage.MAX_FILE_BYTES))
        if (path == null || bytes == null) {
            skipped += source.name
            continue
        }
        left -= bytes.size
        files[ModFilePaths.free(path, files.keys)] = WorkingFile(bytes)
    }
    return ModPickedFiles(files, skipped)
}

private fun readLimited(source: ModFileSource, limit: Int): ByteArray? = try {
    source.open()?.use { input ->
        val read = ByteArrayOutputStream()
        val buffer = ByteArray(BUFFER)
        while (read.size() <= limit) {
            val count = input.read(buffer)
            if (count < 0) return@use read.toByteArray()
            read.write(buffer, 0, count)
        }
        null
    }
} catch (error: IOException) {
    NPLogger.w("ModEditor", "a picked file could not be read", error)
    null
} catch (error: SecurityException) {
    NPLogger.w("ModEditor", "a picked file may not be read", error)
    null
}

@Composable
internal fun rememberFilePicker(page: ModEditorPageState): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) scope.launch {
            val resolver = context.applicationContext.contentResolver
            page.files.receive(withContext(Dispatchers.IO) { readPicked(uris.map { ModFileSource(nameOf(resolver, it)) { resolver.openInputStream(it) } }) })
        }
    }
    return { picker.launchOrShowUnavailable(context, arrayOf("*/*")) }
}

private fun nameOf(resolver: ContentResolver, uri: Uri): String {
    val shown = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    return shown ?: uri.lastPathSegment.orEmpty().substringAfterLast('/')
}

private const val BUFFER = 64 * 1024
