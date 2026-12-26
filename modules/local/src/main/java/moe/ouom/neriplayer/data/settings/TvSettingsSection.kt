package moe.ouom.neriplayer.data.settings

import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ksp.annotations.AutoSetting
import moe.ouom.neriplayer.ksp.annotations.AutoSettingIcon
import moe.ouom.neriplayer.ksp.annotations.SettingUiType
import moe.ouom.neriplayer.ksp.annotations.autoSwitchSetting

/** 只在电视和车机界面里有的设置，手机界面不显示，也搜不到 */
abstract class TvSettingsSection protected constructor() {
    @AutoSetting(order = 48, ui = SettingUiType.Custom)
    val tvKeySoundEnabled = autoSwitchSetting(
        key = "tv_key_sound_enabled",
        defaultValue = true,
        titleRes = CoreCommonR.string.settings_tv_key_sound,
        descriptionRes = CoreCommonR.string.settings_tv_key_sound_desc,
        icon = AutoSettingIcon.Info
    )
}
