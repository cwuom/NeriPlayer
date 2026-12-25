package moe.ouom.neriplayer.ui.region

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.onEach
import moe.ouom.neriplayer.core.di.AppContainer

/** 上次读到的设置，再次进入页面时先用它，免得在线平台的标签先出现再收起来 */
@Volatile
private var lastLocalOnly: Boolean? = null

/** 用户是否只听本地音乐，null 表示还没读出来 */
@Composable
internal fun rememberLocalOnlySetting(): Boolean? {
    val settings = AppContainer.settingsRepo
    val localOnly by remember(settings) { settings.localOnlyModeFlow.onEach { lastLocalOnly = it } }
        .collectAsStateWithLifecycle(initialValue = remember { lastLocalOnly })
    return localOnly
}
