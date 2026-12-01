package moe.ouom.neriplayer.ui.settings

import moe.ouom.neriplayer.core.player.service.lyrics.RomLyricSurfaceCapabilities
import moe.ouom.neriplayer.core.player.service.lyrics.RomLyricSurfaceSupport
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema

/** `status_bar_lyrics_enabled`，定义见 AutoSettingsSchema.lyrics.statusBarLyrics。 */
internal const val STATUS_BAR_LYRICS_SETTING_KEY = "status_bar_lyrics_enabled"

internal val XIAOMI_SUPER_ISLAND_SETTING_KEY: String =
    AutoSettingsSchema.lyrics.xiaomiSuperIslandLyricEnabled.key
internal val COLOROS_LOCKSCREEN_LYRICS_SETTING_KEY: String =
    AutoSettingsSchema.lyrics.colorOsLockscreenLyricsEnabled.key

/**
 * 设备能力决定哪些设置项不提供入口 —— 与用户偏好无关。
 *
 * 能力判定集中在 [RomLyricSurfaceCapabilities]：厂商歌词出口只在对应系统上有意义，
 * 其余机型上直接不展示。
 */
internal fun resolveUnavailableSettingKeys(support: RomLyricSurfaceSupport): Set<String> = buildSet {
    if (!support.flymeStatusBarLyrics) {
        add(STATUS_BAR_LYRICS_SETTING_KEY)
    }
    if (!support.xiaomiSuperIsland) {
        add(XIAOMI_SUPER_ISLAND_SETTING_KEY)
    }
    if (!support.colorOsLockscreenLyrics) {
        add(COLOROS_LOCKSCREEN_LYRICS_SETTING_KEY)
    }
}

/** 已下线入口的设置项：保留存储值兼容旧配置，但界面与搜索都不再展示。 */
internal val retiredSettingKeys: Set<String> = setOf("always_use_new_tab_style")

/** 当前设备上不提供入口的设置项；设备能力不会在运行期改变，解析一次即可。 */
internal val unavailableSettingKeys: Set<String> by lazy {
    resolveUnavailableSettingKeys(RomLyricSurfaceCapabilities.support) + retiredSettingKeys
}
