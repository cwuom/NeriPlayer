package moe.ouom.neriplayer.ui.region

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.settings.bootstrap.readBootstrapSettingsSnapshotSync

/** 用户是否只听本地音乐。第一帧就要知道，免得在线平台的标签先出现再收起来，所以先用启动快照里的 */
@Composable
internal fun rememberLocalOnlySetting(): Boolean {
    val context = LocalContext.current
    val saved = remember { readBootstrapSettingsSnapshotSync(context).localOnlyMode }
    val localOnly by AppContainer.settingsRepo.localOnlyModeFlow.collectAsStateWithLifecycle(initialValue = saved)
    return localOnly
}
