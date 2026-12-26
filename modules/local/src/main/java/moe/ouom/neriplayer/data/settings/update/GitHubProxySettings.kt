package moe.ouom.neriplayer.data.settings.update

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.network.proxy.GitHubProxyPreference

/** 应用更新和模型下载都按这个设置决定走不走 GitHub 代理 */
val SettingsRepository.gitHubProxyPreferenceFlow: Flow<GitHubProxyPreference>
    get() = combine(
        settingFlow(AutoSettingsSchema.appUpdate.gitHubProxyEnabled),
        settingFlow(AutoSettingsSchema.appUpdate.gitHubProxyAddress),
        ::GitHubProxyPreference
    )
