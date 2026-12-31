package moe.ouom.neriplayer.ui.screen.podcast

import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.onEach
import moe.ouom.neriplayer.core.di.AppContainer

/** 上次读到的，从别的页面回来时先用它，免得播客先消失再出现 */
@Volatile
@VisibleForTesting
internal var lastPodcastSetting: Boolean? = null

/** 用户开没开网易云播客，null 是还没读出来。这时不能当成关着：选中的播客标签会被换成别的 */
@Composable
internal fun rememberPodcastSetting(): Boolean? {
    val settings = AppContainer.settingsRepo
    val enabled by remember(settings) { settings.neteasePodcastEnabledFlow.onEach { lastPodcastSetting = it } }
        .collectAsStateWithLifecycle(initialValue = remember { lastPodcastSetting })
    return enabled
}
