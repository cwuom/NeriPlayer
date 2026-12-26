package moe.ouom.neriplayer.ui.bigscreen.library

import android.Manifest
import android.content.pm.PackageManager
import android.content.res.Resources
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.bigscreen.component.BigButton
import moe.ouom.neriplayer.ui.component.playlist.showLocalAudioScanResult
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.viewmodel.playlist.LocalAudioImportUiResult
import moe.ouom.neriplayer.ui.viewmodel.playlist.LocalAudioImportViewModel

@Immutable
internal class BigDeviceScan(val running: Boolean, val found: Int, val start: () -> Unit)

/**
 * 找这台设备和插着的 U 盘上的歌，找到就全部加进本地库
 *
 * 电视上逐首勾选太费劲，不要的以后可以在设置里移除
 */
@Composable
internal fun rememberBigDeviceScan(viewModel: LocalAudioImportViewModel = viewModel()): BigDeviceScan {
    val context = LocalContext.current
    val resources = LocalResources.current
    val preview by viewModel.previewState.collectAsStateWithLifecycle()
    val importing by viewModel.importingDevice.collectAsStateWithLifecycle()
    fun scan() = viewModel.importDevice(
        onScanned = { result ->
            showLocalAudioScanResult(context, result)
            if (result.completed && result.songs.isEmpty()) AppFeedback.showToast(context, resources.getString(AppR.string.tv_scan_none))
        },
        onImported = { AppFeedback.showToast(context, bigScanMessage(context.resources, it)) }
    )
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) scan() else AppFeedback.showToast(context, resources.getString(CoreCommonR.string.download_scan_permission_required))
    }
    return BigDeviceScan(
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
internal fun BigScanButton(focusKey: String, modifier: Modifier = Modifier) {
    val scan = rememberBigDeviceScan()
    BigButton(
        text = if (scan.running) stringResource(AppR.string.tv_scanning, scan.found) else stringResource(AppR.string.tv_scan_device),
        onClick = { if (!scan.running) scan.start() },
        modifier = modifier,
        icon = Icons.Rounded.FolderOpen,
        focusKey = focusKey
    )
}

internal fun bigScanMessage(resources: Resources, result: LocalAudioImportUiResult): String = when {
    result.failedCount > 0 -> resources.getQuantityString(AppR.plurals.local_playlist_import_audio_failed, result.failedCount, result.failedCount)
    result.importedCount == 0 -> resources.getString(AppR.string.tv_scan_nothing_new)
    else -> resources.getQuantityString(AppR.plurals.tv_scan_added, result.importedCount, result.importedCount)
}

private val audioReadPermission: String
    get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) Manifest.permission.READ_MEDIA_AUDIO
    else Manifest.permission.READ_EXTERNAL_STORAGE
