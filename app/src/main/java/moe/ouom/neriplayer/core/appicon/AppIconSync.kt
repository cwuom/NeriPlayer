package moe.ouom.neriplayer.core.appicon

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.withIndex
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.appicon.AppIconStore
import moe.ouom.neriplayer.core.player.service.AudioPlayerService
import moe.ouom.neriplayer.widget.PlaybackWidgetUpdater

/** 换图标后刷新界面之外的图标，界面里的图标各自订阅，桌面入口由主界面切换 */
internal object AppIconSync {
    suspend fun follow(context: Context) {
        AppIconStore.selection(context).withIndex().collect { (index, selection) ->
            if (index > 0) refreshPlaybackSurfaces(context)
            // 启动时也核对一次，上个进程可能在更新快捷方式之前就结束了
            CustomIconShortcut.update(context, selection)
        }
    }

    private suspend fun refreshPlaybackSurfaces(context: Context) {
        val refreshedByService = withContext(Dispatchers.Main) {
            AudioPlayerService.refreshAppIconFromActiveService()
        }
        if (!refreshedByService) PlaybackWidgetUpdater.refreshForConfigurationChange(context)
    }
}
