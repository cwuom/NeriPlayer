package moe.ouom.neriplayer.core.startup.safemode

import android.content.Context
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.platform.bilibili.auth.BiliCookieRepository
import moe.ouom.neriplayer.platform.netease.auth.NeteaseCookieRepository
import moe.ouom.neriplayer.data.auth.web.clearAllWebViewLoginState
import moe.ouom.neriplayer.platform.youtube.auth.YouTubeAuthRepository
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackPreferenceSnapshot
import moe.ouom.neriplayer.data.model.settings.appearance.ThemePreferenceSnapshot
import moe.ouom.neriplayer.data.settings.dataStore
import moe.ouom.neriplayer.data.settings.bootstrap.synchronizeBootstrapSettingsSnapshot
import moe.ouom.neriplayer.data.settings.playback.persistPlaybackPreferenceSnapshot
import moe.ouom.neriplayer.data.settings.appearance.persistThemePreferenceSnapshot
import moe.ouom.neriplayer.data.settings.font.AppFontStorage
import moe.ouom.neriplayer.data.settings.navigation.synchronizeStartDestinationSnapshot
import moe.ouom.neriplayer.mod.disableAllModsOffline

internal class SafeModeResetActions(
    context: Context
) {
    private val appContext = context.applicationContext

    suspend fun clearAllCookiesAndLoginOptions() {
        withContext(Dispatchers.IO) {
            NeteaseCookieRepository(appContext).clear()
            BiliCookieRepository(appContext).clear()
            YouTubeAuthRepository(appContext).clear()
        }
        clearAllWebViewLoginState(appContext)
    }

    /** 只停用不删除，模组的设置和数据都留着，排查完可以逐个打开 */
    suspend fun disableAllMods(): Int = withContext(Dispatchers.IO) { disableAllModsOffline(appContext) }

    /** 清空设置后同步启动页缓存，安全模式下也不依赖普通观察器完成写透 */
    suspend fun resetAppSettings() {
        withContext(Dispatchers.IO) {
            synchronizeStartDestinationSnapshot(appContext) {
                appContext.dataStore.edit { prefs ->
                    prefs.clear()
                }
            }
            persistThemePreferenceSnapshot(appContext, ThemePreferenceSnapshot())
            AppFontStorage.clearAllManagedFonts(appContext)
            synchronizeBootstrapSettingsSnapshot(appContext)
            persistPlaybackPreferenceSnapshot(appContext, PlaybackPreferenceSnapshot())
        }
    }
}
