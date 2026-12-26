package moe.ouom.neriplayer.ui.screen.local

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.core.download.storage.root.DownloadDirectoryGrants
import moe.ouom.neriplayer.ui.component.playlist.showLocalAudioScanResult
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.viewmodel.playlist.LocalAudioImportViewModel
import moe.ouom.neriplayer.util.platform.tryLaunch

private const val TAG = "LocalFolderImport"

/** 「文件夹」页里导入本地音频的两个入口 */
@Stable
internal class LocalFolderImportActions(val addFolder: () -> Unit, val scanDevice: () -> Unit)

/**
 * 选完文件夹或拿到权限后开始扫描，并打开扫描结果页
 *
 * 系统的文件夹选择器和权限弹窗都在别的界面上，结果要由一直留在「文件夹」页里的这一层来接
 */
@Composable
internal fun rememberLocalFolderImportActions(
    viewModel: LocalAudioImportViewModel = viewModel()
): LocalFolderImportActions {
    val context = LocalContext.current
    val browser = LocalLocalLibraryBrowser.current
    val persistFailedMessage = stringResource(AppR.string.media_folder_persist_permission_failed)
    val permissionRequiredMessage = stringResource(CoreCommonR.string.download_scan_permission_required)
    val folderUnavailableMessage = stringResource(CoreCommonR.string.local_playlist_scan_folder_unavailable)
    LaunchedEffect(viewModel) { viewModel.onFolderPageOpened() }

    fun startScan(folderUri: Uri?) {
        viewModel.scan(folderUri) { result -> showLocalAudioScanResult(context, result) }
        browser?.openImport?.invoke()
    }

    val folderLauncher = rememberLauncherForActivityResult(remember { OpenPersistableTree() }) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        if (!persistFolderAccess(context, uri)) {
            AppFeedback.show(context, persistFailedMessage)
        }
        startScan(uri)
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            startScan(folderUri = null)
        } else {
            NPLogger.w(TAG, "Device scan blocked: audio permission denied")
            AppFeedback.show(context, permissionRequiredMessage)
        }
    }
    return LocalFolderImportActions(
        addFolder = {
            if (!folderLauncher.tryLaunch(null)) {
                AppFeedback.show(context, folderUnavailableMessage)
            }
        },
        scanDevice = {
            val granted = ContextCompat.checkSelfPermission(context, audioReadPermission) == PackageManager.PERMISSION_GRANTED
            if (granted) startScan(folderUri = null) else permissionLauncher.launch(audioReadPermission)
        }
    )
}

private val audioReadPermission: String
    get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }

/** 要长期读取这个文件夹，重启后自动刷新和播放都靠它 */
private class OpenPersistableTree : ActivityResultContracts.OpenDocumentTree() {
    override fun createIntent(context: Context, input: Uri?): Intent = super.createIntent(context, input).addFlags(
        Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
            Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
    )
}

internal fun persistFolderAccess(context: Context, uri: Uri): Boolean = runCatching {
    DownloadDirectoryGrants.takeForLibrary(context, uri) {
        context.contentResolver.takePersistableUriPermission(
            uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        )
    }
}.logFailure(TAG) { "Persist scan folder permission failed" }.isSuccess
