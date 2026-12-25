package moe.ouom.neriplayer.ui.component.lyrics

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.lyrics.parser.toEnhancedLrcText
import moe.ouom.neriplayer.ui.component.control.IconButton
import moe.ouom.neriplayer.ui.feedback.launchOrShowUnavailable

internal val LocalLyricLrcExporter = staticCompositionLocalOf<LyricLrcExporter?> { null }

/**
 * Owns the SAF document-creation launcher and pending enhanced LRC payload outside conditional
 * share sheets so export completion survives song switches and host Activity recreation.
 */
@Stable
class LyricLrcExporter internal constructor(
    private val exportingState: State<Boolean>,
    internal val overrideMessageSink: MutableState<((String) -> Unit)?>,
    private val onExport: (song: SongItem, lyrics: List<LyricEntry>, offsetMs: Long, onSuccess: () -> Unit) -> Unit
) {
    val isExporting: Boolean
        get() = exportingState.value

    fun export(
        song: SongItem,
        lyrics: List<LyricEntry>,
        offsetMs: Long,
        onSuccess: () -> Unit = {}
    ) = onExport(song, lyrics, offsetMs, onSuccess)
}

@Composable
fun rememberLyricLrcExporter(
    onShowMessage: (String) -> Unit
): LyricLrcExporter {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentShowMessage by rememberUpdatedState(onShowMessage)
    val overrideMessageSink = remember { mutableStateOf<((String) -> Unit)?>(null) }
    val pendingState = rememberSaveable { mutableStateOf<String?>(null) }
    var pendingOnSuccess by remember { mutableStateOf<(() -> Unit)?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val content = pendingState.value
        val onSuccess = pendingOnSuccess
        if (uri == null || content == null) {
            pendingState.value = null
            pendingOnSuccess = null
        } else {
            scope.launch {
                val succeeded = withContext(NonCancellable + Dispatchers.IO) { saveLyricLrc(context, uri, content) }
                pendingState.value = null
                pendingOnSuccess = null
                val messageRes = if (succeeded) CoreCommonR.string.lyric_export_success else CoreCommonR.string.lyric_export_failed
                (overrideMessageSink.value ?: currentShowMessage)(context.getString(messageRes))
                if (succeeded) onSuccess?.invoke()
            }
        }
    }
    val exportingState = remember { derivedStateOf { pendingState.value != null } }
    val currentPicker by rememberUpdatedState(picker)
    return remember {
        LyricLrcExporter(exportingState, overrideMessageSink) { song, lyrics, offsetMs, onSuccess ->
            if (pendingState.value != null) return@LyricLrcExporter
            pendingState.value = lyrics.toEnhancedLrcText(offsetMs)
            pendingOnSuccess = onSuccess
            if (!currentPicker.launchOrShowUnavailable(context, lyricLrcFileName(song))) {
                pendingState.value = null
                pendingOnSuccess = null
            }
        }
    }
}

@Composable
internal fun rememberAttachedLyricLrcExporter(
    shared: LyricLrcExporter?,
    onShowMessage: (String) -> Unit
): LyricLrcExporter {
    if (shared != null) {
        val currentShowMessage by rememberUpdatedState(onShowMessage)
        DisposableEffect(shared) {
            val sink: (String) -> Unit = { currentShowMessage(it) }
            shared.overrideMessageSink.value = sink
            onDispose {
                if (shared.overrideMessageSink.value === sink) shared.overrideMessageSink.value = null
            }
        }
        return shared
    }
    return rememberLyricLrcExporter(onShowMessage)
}

/** The complete song is exported, independent of the selected sharing lines. */
@Composable
internal fun LyricLrcExportButton(
    exporter: LyricLrcExporter,
    song: SongItem,
    lyrics: List<LyricEntry>,
    offsetMs: Long,
    onSuccess: () -> Unit
) {
    IconButton(
        enabled = !exporter.isExporting,
        onClick = { exporter.export(song, lyrics, offsetMs, onSuccess) }
    ) {
        Icon(Icons.Outlined.FileDownload, stringResource(CoreCommonR.string.lyric_export_lrc))
    }
}

internal fun lyricLrcFileName(song: SongItem): String {
    val title = song.localFileName?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: song.displayName()
    return title.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "-").trim(' ', '.', '-').ifBlank { "lyrics" } + ".lrc"
}

private fun saveLyricLrc(context: Context, uri: Uri, content: String): Boolean = try {
    val output = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("No output stream")
    output.bufferedWriter(Charsets.UTF_8).use { it.write(content) }
    true
} catch (error: IOException) {
    cleanupFailedExport(context, uri)
    NPLogger.w("LyricExport", "Could not write LRC", error)
    false
} catch (error: SecurityException) {
    cleanupFailedExport(context, uri)
    NPLogger.w("LyricExport", "Could not write LRC", error)
    false
}

private fun cleanupFailedExport(context: Context, uri: Uri) {
    if (!DocumentsContract.isDocumentUri(context, uri)) return
    runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
}
