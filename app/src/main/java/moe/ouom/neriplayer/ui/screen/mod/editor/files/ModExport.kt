package moe.ouom.neriplayer.ui.screen.mod.editor.files

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.mod.manifest.ManifestException
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.ui.feedback.launchOrShowUnavailable
import moe.ouom.neriplayer.ui.feedback.startActivityOrShowUnavailable
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.screen.mod.ModSwitchRow
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialogContent
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.viewmodel.feedbackText
import moe.ouom.neriplayer.ui.viewmodel.mod.modManifestText

/** 要拿出去的一个包。[code] 在后台线程上读 */
internal class ModExport(val name: String, val code: suspend () -> ModPackage) {
    val fileName: String get() = exportName(name) + ".zip"

    /** 写到一半的包可能还不合规，那时抛出 ManifestException */
    suspend fun bytes(extras: Map<String, String>): ByteArray = withContext(Dispatchers.Default) { code().toArchive(extras) }
}

/** 名字里不能当文件名的字符换掉 */
internal fun exportName(name: String): String = name.replace(NOT_IN_NAMES, "-").trim(' ', '.', '-').take(MAX_NAME).ifEmpty { "mod" }

/** 分享给别人，或者存下来拿到电脑上接着写。做完才关掉，中途退出也会把正在写的写完 */
@Composable
internal fun ModExportDialog(export: ModExport, onMessage: (UiText) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var withTypes by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val run = { deliver: suspend (ByteArray) -> UiText? ->
        busy = true
        scope.launch {
            withContext(NonCancellable) { exportWith(export, withTypes, deliver) }?.let(onMessage)
            onDismiss()
        }
        Unit
    }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) run { writeTo(context, uri, it) }
    }
    MiuixSettingsDialog(
        onDismissRequest = onDismiss, title = { Text(stringResource(CoreCommonR.string.mod_pack_export)) },
        text = {
            MiuixSettingsDialogContent {
                Text(stringResource(CoreCommonR.string.mod_pack_export_desc))
                ModSwitchRow(
                    stringResource(CoreCommonR.string.mod_pack_export_types), stringResource(CoreCommonR.string.mod_pack_export_types_desc), withTypes, inset = 0.dp
                ) { withTypes = it }
            }
        },
        confirmButton = {
            MiuixSettingsButton({ run { share(context, export.fileName, it) } }, enabled = !busy) { Text(stringResource(CoreCommonR.string.mod_pack_share)) }
        },
        dismissButton = {
            MiuixSettingsTextButton({ saver.launchOrShowUnavailable(context, export.fileName) }, enabled = !busy) { Text(stringResource(CoreCommonR.string.mod_pack_save)) }
        },
        neutralButton = { MiuixSettingsTextButton(onDismiss) { Text(stringResource(CoreCommonR.string.action_cancel)) } }
    )
}

private suspend fun exportWith(export: ModExport, withTypes: Boolean, deliver: suspend (ByteArray) -> UiText?): UiText? = try {
    val extras = if (withTypes) withContext(Dispatchers.IO) { AppContainer.mods.authoring.editorFiles() } else emptyMap()
    deliver(export.bytes(extras))
} catch (error: ManifestException) {
    modManifestText(error)
} catch (error: IOException) {
    NPLogger.w("ModEditor", "export failed", error)
    feedbackText(CoreCommonR.string.mod_export_failed)
}

private suspend fun writeTo(context: Context, uri: Uri, bytes: ByteArray): UiText = withContext(Dispatchers.IO) {
    val output = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("the file cannot be written")
    output.use { it.write(bytes) }
    feedbackText(CoreCommonR.string.mod_export_done)
}

/** 系统的分享面板自己会说结果，这里不用再说 */
private suspend fun share(context: Context, name: String, bytes: ByteArray): UiText? {
    val file = withContext(Dispatchers.IO) { ModExportFiles(File(context.cacheDir, EXPORT_FOLDER)).write(name, bytes) }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "application/zip"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_TITLE, file.name)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        clipData = ClipData.newUri(context.contentResolver, file.name, uri)
    }
    context.startActivityOrShowUnavailable(Intent.createChooser(send, null))
    return null
}

/** 等着别的应用来读的 ZIP。读的一方可能很慢，所以隔一会儿、下次再分享时才删 */
internal class ModExportFiles(private val folder: File, private val now: () -> Long = System::currentTimeMillis) {
    fun write(name: String, bytes: ByteArray): File {
        folder.listFiles().orEmpty().filter { now() - it.lastModified() > KEEP_MILLIS }.forEach(File::deleteRecursively)
        // 每次单独一个文件夹，对方看到的文件名就不用带编号
        val own = File(folder, now().toString()).apply { mkdirs() }
        return File(own, name).apply { writeBytes(bytes) }
    }

    private companion object {
        const val KEEP_MILLIS = 60 * 60 * 1000L
    }
}

internal const val EXPORT_FOLDER = "mod_exports"
private val NOT_IN_NAMES = Regex("""[\\/:*?"<>|\u0000-\u001f\u007f]+""")
private const val MAX_NAME = 80
