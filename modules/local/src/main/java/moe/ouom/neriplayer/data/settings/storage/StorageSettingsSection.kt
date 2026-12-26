package moe.ouom.neriplayer.data.settings.storage

import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ksp.annotations.AutoSetting
import moe.ouom.neriplayer.ksp.annotations.AutoSettingIcon
import moe.ouom.neriplayer.ksp.annotations.SettingAccessMode
import moe.ouom.neriplayer.ksp.annotations.SettingUiType
import moe.ouom.neriplayer.ksp.annotations.SettingValueType
import moe.ouom.neriplayer.ksp.annotations.autoSetting

abstract class StorageSettingsSection protected constructor() {
    @AutoSetting(
        key = "download_directory_uri",
        type = SettingValueType.String,
        defaultString = "",
        order = 10,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val downloadDirectoryUri = autoSetting(
        titleRes = CoreCommonR.string.settings_download_directory,
        descriptionRes = CoreCommonR.string.settings_download_directory_desc,
        icon = AutoSettingIcon.Download
    )

    @AutoSetting(
        key = "download_directory_label",
        type = SettingValueType.String,
        defaultString = "",
        order = 20,
        access = SettingAccessMode.KeyOnly
    )
    val downloadDirectoryLabel = autoSetting(
        titleRes = CoreCommonR.string.settings_download_directory_current
    )

    @AutoSetting(
        key = "download_file_name_template",
        type = SettingValueType.String,
        defaultString = "",
        order = 30,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val downloadFileNameTemplate = autoSetting(
        titleRes = CoreCommonR.string.settings_download_file_name_format,
        descriptionRes = CoreCommonR.string.settings_download_file_name_format_desc,
        icon = AutoSettingIcon.Download
    )

    @AutoSetting(
        key = "max_cache_size_bytes",
        type = SettingValueType.Long,
        defaultLong = CacheSizePolicy.DEFAULT_CACHE_SIZE_BYTES,
        order = 40,
        ui = SettingUiType.Custom,
        access = SettingAccessMode.KeyOnly
    )
    val maxCacheSizeBytes = autoSetting(
        titleRes = CoreCommonR.string.settings_cache_limit,
        descriptionRes = CoreCommonR.string.settings_cache_notice
    )
}
