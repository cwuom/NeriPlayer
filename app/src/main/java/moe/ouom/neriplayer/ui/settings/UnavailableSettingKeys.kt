package moe.ouom.neriplayer.ui.settings

import android.content.pm.PackageManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import moe.ouom.neriplayer.core.player.service.notification.FlymeStatusBarLyricSupport
import moe.ouom.neriplayer.core.player.spatial.SpatialAudio
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.lyrics.script.ChineseScript
import moe.ouom.neriplayer.util.platform.supportsTabletNavigationBarHiding

/** `status_bar_lyrics_enabled`，定义见 AutoSettingsSchema.lyrics.statusBarLyrics。 */
internal const val STATUS_BAR_LYRICS_SETTING_KEY = "status_bar_lyrics_enabled"

/**
 * 设备能力决定哪些设置项不提供入口 —— 与用户偏好无关。
 *
 * 探测逻辑见 [FlymeStatusBarLyricSupport]：只有魅族框架支持状态栏歌词时，
 * 这个开关才有意义，其余机型上直接不展示。
 */
internal fun resolveUnavailableSettingKeys(statusBarLyricsSupported: Boolean): Set<String> = buildSet {
    if (!statusBarLyricsSupported) {
        add(STATUS_BAR_LYRICS_SETTING_KEY)
    }
}

/** 手机界面和搜索都不展示的设置项：已下线的保留存储值兼容旧配置，按键音只在电视和车机界面里有。 */
internal val hiddenSettingKeys: Set<String> = setOf("always_use_new_tab_style", AutoSettingsSchema.general.tvKeySoundEnabled.key)

private val staticUnavailableSettingKeys: Set<String> =
    resolveUnavailableSettingKeys(FlymeStatusBarLyricSupport.isSupported) + hiddenSettingKeys

internal fun unavailableSettingKeysForDevice(
    tabletNavigationBarHidingSupported: Boolean,
    readsChinese: Boolean = true,
    spatialAudioSupported: Boolean = true
): Set<String> = buildSet {
    addAll(staticUnavailableSettingKeys)
    if (!tabletNavigationBarHidingSupported) add(AutoSettingsSchema.general.hideTabletNavigationBar.key)
    // 系统语言里没有中文时，不知道歌词该转成简体还是繁体
    if (!readsChinese) add(AutoSettingsSchema.display.lyricChineseConversionEnabled.key)
    if (!spatialAudioSupported) {
        add(AutoSettingsSchema.playback.spatialAudioEnabled.key)
        add(AutoSettingsSchema.playback.spatialAppRenderEnabled.key)
    }
}

@Composable
internal fun rememberUnavailableSettingKeys(): Set<String> {
    val context = LocalContext.current
    val isAutomotive = remember(context) {
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE)
    }
    // 折叠屏切换内外屏或进入车载模式时，设置列表和搜索都要重新判断
    val configuration = LocalConfiguration.current
    val supported = supportsTabletNavigationBarHiding(
        configuration.smallestScreenWidthDp, configuration.uiMode, isAutomotive
    )
    val readsChinese = remember(context, configuration) { ChineseScript.forReader(context) != null }
    val spatialAudio = remember { SpatialAudio.supported() }
    return remember(supported, readsChinese) { unavailableSettingKeysForDevice(supported, readsChinese, spatialAudio) }
}
