package moe.ouom.neriplayer.ui.viewmodel.mod

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.manifest.ModLoginField
import moe.ouom.neriplayer.mod.manifest.NetworkRule
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.viewmodel.feedbackText
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** 表单内容只在内存里经过，登录后由模组换来的会话才会加密保存 */
internal class ModLoginViewModel(private val manager: ModManager = AppContainer.mods.manager) : ViewModel() {
    data class State(val busy: Boolean = false, val error: UiText? = null)

    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()

    fun login(mod: InstalledMod, values: Map<String, String>, onDone: () -> Unit) {
        val addresses = mod.contributions.source?.login?.fields.orEmpty()
            .filter { it.type == ModLoginField.TYPE_SERVER }
            .associate { it.key to modServerAddress(values[it.key].orEmpty()) }
        val servers = addresses.values.map(::modServerHost)
        if (null in servers) {
            mutableState.value = State(error = feedbackText(CoreCommonR.string.mod_login_bad_server))
            return
        }
        mutableState.value = State(busy = true)
        viewModelScope.launch {
            mutableState.value = try {
                manager.login(mod.id, values + addresses, servers.filterNotNull())
                onDone()
                State()
            } catch (error: IOException) {
                State(error = modFailureText(error, CoreCommonR.string.mod_login_failed))
            }
        }
    }

    fun logout(modId: String, onFailed: (UiText) -> Unit) {
        viewModelScope.launch {
            try {
                manager.logout(modId)
            } catch (error: IOException) {
                onFailed(modFailureText(error, CoreCommonR.string.mod_load_failed))
            }
        }
    }

    fun reset() {
        mutableState.value = State()
    }
}

/** 没写协议时按 https 处理。模组拿到的和放行的必须是同一个地址，账号密码也不能悄悄走明文 */
internal fun modServerAddress(input: String): String =
    input.trim().let { if (it.isEmpty() || "://" in it) it else "https://$it" }

/** 用户填的服务器地址换成一条只放行该主机和端口的规则，写错时返回 null */
internal fun modServerHost(address: String): String? {
    val url = modServerAddress(address).toHttpUrlOrNull() ?: return null
    return "${url.host}:${url.port}".takeIf { NetworkRule.parse(it) != null }
}
