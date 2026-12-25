package moe.ouom.neriplayer.ui.tv.library

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.component.playlist.showLocalAudioScanResult
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.tv.component.TvButton
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope
import moe.ouom.neriplayer.ui.viewmodel.playlist.LocalAudioImportViewModel

@Immutable
internal class TvDeviceScan(val running: Boolean, val found: Int, val start: () -> Unit)

/**
 * 找这台设备和插着的 U 盘上的歌，找到就全部加进本地库
 *
 * 电视上逐首勾选太费劲，不要的以后可以在设置里移除
 */
@Composable
internal fun rememberTvDeviceScan(viewModel: LocalAudioImportViewModel = viewModel()): TvDeviceScan {
    val context = LocalContext.current
    val resources = LocalResources.current
    val preview by viewModel.previewState.collectAsStateWithLifecycle()
    var importing by rememberSaveable { mutableStateOf(false) }
    val scope = rememberStorageSafeScope()
    fun scan() {
        importing = true
        viewModel.scan(folderUri = null) { result ->
            showLocalAudioScanResult(context, result)
            if (!result.completed || result.songs.isEmpty()) {
                importing = false
                viewModel.clearPreview()
                if (result.completed) AppFeedback.showToast(context, resources.getString(AppR.string.tv_scan_none))
                return@scan
            }
            scope.launch {
                // 歌名、歌手在扫描之后才补齐，等补完再写进本地库
                withTimeoutOrNull(MetadataWaitMillis) { viewModel.previewState.first { it.metadataPendingKeys.isEmpty() } }
                val songs = viewModel.previewState.value.songs.ifEmpty { result.songs }
                viewModel.importSongs(songs) { imported ->
                    importing = false
                    viewModel.clearPreview()
                    AppFeedback.showToast(context, tvScanMessage(context, imported.importedCount))
                }
            }
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) scan() else AppFeedback.showToast(context, resources.getString(CoreCommonR.string.download_scan_permission_required))
    }
    return TvDeviceScan(
        running = importing,
        found = maxOf(preview.scanProgress.discoveredSongs, preview.songs.size),
        start = {
            val granted = ContextCompat.checkSelfPermission(context, audioReadPermission) == PackageManager.PERMISSION_GRANTED
            if (granted) scan() else permission.launch(audioReadPermission)
        }
    )
}

/** 点一下就开始扫描，扫到多少直接写在按钮上 */
@Composable
internal fun TvScanButton(focusKey: String, modifier: Modifier = Modifier) {
    val scan = rememberTvDeviceScan()
    TvButton(
        text = if (scan.running) stringResource(AppR.string.tv_scanning, scan.found) else stringResource(AppR.string.tv_scan_device),
        onClick = { if (!scan.running) scan.start() },
        modifier = modifier,
        icon = Icons.Rounded.FolderOpen,
        focusKey = focusKey
    )
}

private const val MetadataWaitMillis = 120_000L

private fun tvScanMessage(context: Context, count: Int): String =
    if (count == 0) context.getString(AppR.string.tv_scan_nothing_new)
    else context.resources.getQuantityString(AppR.plurals.tv_scan_added, count, count)

private val audioReadPermission: String
    get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) Manifest.permission.READ_MEDIA_AUDIO
    else Manifest.permission.READ_EXTERNAL_STORAGE
