package moe.ouom.neriplayer.data.settings.update

import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.update.AppUpdateChannel
import moe.ouom.neriplayer.ksp.annotations.AutoSetting
import moe.ouom.neriplayer.ksp.annotations.AutoSettingIcon
import moe.ouom.neriplayer.ksp.annotations.SettingAccessMode
import moe.ouom.neriplayer.ksp.annotations.SettingUiType
import moe.ouom.neriplayer.ksp.annotations.autoSettingsSection
import moe.ouom.neriplayer.ksp.annotations.autoStringSetting
import moe.ouom.neriplayer.ksp.annotations.autoSwitchSetting

/** 更新检测默认关闭：未开启前应用不会主动访问 GitHub */
abstract class AppUpdateSettingsSection protected constructor() {
    @AutoSetting(order = 10, ui = SettingUiType.Custom)
    val updateCheckEnabled = autoSwitchSetting(
        key = "app_update_check_enabled",
        defaultValue = false,
        titleRes = CoreCommonR.string.settings_app_update_check,
        descriptionRes = CoreCommonR.string.settings_app_update_check_desc,
        icon = AutoSettingIcon.SystemUpdate
    )

    @AutoSetting(order = 20, ui = SettingUiType.Custom, access = SettingAccessMode.Wrapped)
    val updateChannel = autoStringSetting(
        key = "app_update_channel",
        defaultValue = AppUpdateChannel.DEFAULT_STORAGE_VALUE,
        titleRes = CoreCommonR.string.settings_app_update_channel,
        descriptionRes = CoreCommonR.string.settings_app_update_channel_desc,
        icon = AutoSettingIcon.Layers
    )

    @AutoSetting(order = 30, ui = SettingUiType.Custom)
    val deltaUpdateEnabled = autoSwitchSetting(
        key = "app_update_delta_enabled",
        defaultValue = true,
        titleRes = CoreCommonR.string.settings_app_update_delta,
        descriptionRes = CoreCommonR.string.settings_app_update_delta_desc,
        icon = AutoSettingIcon.Download
    )

    protected fun appUpdateSectionMetadata() = autoSettingsSection(
        titleRes = CoreCommonR.string.settings_app_update,
        descriptionRes = CoreCommonR.string.settings_app_update_desc,
        icon = AutoSettingIcon.SystemUpdate
    )
}
