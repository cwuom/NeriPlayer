package moe.ouom.neriplayer.ui.component.lyrics

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
import moe.ouom.neriplayer.ui.feedback.launchOrShowUnavailable

/** The complete song is exported, independent of the selected sharing lines. */
@Composable
internal fun LyricLrcExport(
    song: SongItem,
    lyrics: List<LyricEntry>,
    offsetMs: Long,
    onShowMessage: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val content = pending
        if (uri == null || content == null) {
            pending = null
        } else {
            scope.launch {
                val result = withContext(NonCancellable + Dispatchers.IO) { saveLyricLrc(context, uri, content) }
                pending = null
                onShowMessage(context.getString(result))
                onDismiss()
            }
        }
    }
    IconButton(
        enabled = pending == null,
        onClick = {
            pending = lyrics.toEnhancedLrcText(offsetMs)
            if (!picker.launchOrShowUnavailable(context, lyricLrcFileName(song))) pending = null
        }
    ) {
        Icon(Icons.Outlined.FileDownload, stringResource(CoreCommonR.string.lyric_export_lrc))
    }
}

internal fun lyricLrcFileName(song: SongItem): String {
    val title = song.localFileName?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: song.displayName()
    return title.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "-").trim(' ', '.', '-').ifBlank { "lyrics" } + ".lrc"
}

private fun saveLyricLrc(context: Context, uri: Uri, content: String): Int = try {
    val output = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("No output stream")
    output.bufferedWriter(Charsets.UTF_8).use { it.write(content) }
    CoreCommonR.string.lyric_export_success
} catch (error: IOException) {
    NPLogger.w("LyricExport", "Could not write LRC", error)
    CoreCommonR.string.lyric_export_failed
} catch (error: SecurityException) {
    NPLogger.w("LyricExport", "Could not write LRC", error)
    CoreCommonR.string.lyric_export_failed
}
