package moe.ouom.neriplayer.ui.screen.debug

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.spatial.SpatialAudioDebug
import moe.ouom.neriplayer.core.player.spatial.probe.SpatialTakeFile
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.ui.component.lyrics.LrcUnsafeNameCharacters
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope
import java.io.IOException

internal enum class TakesResult(val message: Int) {
    SAVED(R.string.debug_spatial_takes_saved),
    NO_AUDIO(R.string.debug_spatial_speed_no_song),
    NOT_SAVED(R.string.debug_spatial_takes_failed)
}

/** 导出同一段音乐的三个版本，拿到电脑上对比 */
@Composable
internal fun TakesSection(export: suspend (folder: Uri) -> TakesResult) {
    val scope = rememberStorageSafeScope()
    var running by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<TakesResult?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { folder ->
        if (folder == null || running) return@rememberLauncherForActivityResult
        running = true
        result = null
        scope.launch {
            try {
                result = export(folder)
            } finally {
                running = false
            }
        }
    }
    DebugProbeSection(stringResource(R.string.debug_spatial_takes), trailing = { DebugProbeRunningIndicator(running) }) {
        DebugProbeAction(
            title = stringResource(if (running) R.string.debug_spatial_takes_running else R.string.debug_spatial_takes_start),
            icon = Icons.Outlined.FileDownload,
            enabled = !running,
            copiesResult = false,
            onClick = { launcher.launch(null) }
        )
        SpatialReport(stringResource(result?.message ?: R.string.debug_spatial_takes_desc))
    }
}

/** 从正在放的地方起截一段，做好三个版本存进 [folder] */
internal suspend fun exportTakes(resolver: ContentResolver, folder: Uri): TakesResult {
    val song = PlayerManager.currentSongFlow.value?.displayName().orEmpty()
    val files = try {
        SpatialAudioDebug.takes()
    } catch (error: IOException) {
        NPLogger.w("SpatialAudio", "no takes of this song", error)
        null
    }
    if (files.isNullOrEmpty()) return TakesResult.NO_AUDIO
    return if (saveTakes(resolver, folder, song, files)) TakesResult.SAVED else TakesResult.NOT_SAVED
}

internal suspend fun saveTakes(resolver: ContentResolver, folder: Uri, song: String, files: List<SpatialTakeFile>): Boolean = withContext(Dispatchers.IO) {
    val title = song.replace(LrcUnsafeNameCharacters, "-").trim(' ', '.', '-').ifBlank { "song" }
    try {
        val parent = DocumentsContract.buildDocumentUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder))
        for (file in files) {
            val target = DocumentsContract.createDocument(resolver, parent, "audio/x-wav", "$title - ${file.take.label}.wav")
                ?: throw IOException("the folder refused a new file")
            val output = resolver.openOutputStream(target) ?: throw IOException("the new file cannot be opened")
            output.use { it.write(file.wav) }
        }
        true
    } catch (error: IOException) {
        notSaved(error)
    } catch (error: RuntimeException) {
        // 授权没了、文件夹被删了，不同系统给的异常不一样
        notSaved(error)
    }
}

private fun notSaved(error: Exception): Boolean {
    NPLogger.w("SpatialAudio", "takes were not saved", error)
    return false
}
