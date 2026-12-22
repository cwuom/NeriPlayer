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
        val servers = mod.contributions.source?.login?.fields.orEmpty()
            .filter { it.type == ModLoginField.TYPE_SERVER }
            .map { modServerHost(values[it.key].orEmpty()) }
        if (null in servers) {
            mutableState.value = State(error = feedbackText(CoreCommonR.string.mod_login_bad_server))
            return
        }
        mutableState.value = State(busy = true)
        viewModelScope.launch {
            mutableState.value = try {
                manager.login(mod.id, values, servers.filterNotNull())
                onDone()
                State()
            } catch (error: IOException) {
                State(error = modFailureText(error, CoreCommonR.string.mod_login_failed))
            }
        }
    }

    fun logout(modId: String) {
        viewModelScope.launch { manager.logout(modId) }
    }

    fun reset() {
        mutableState.value = State()
    }
}

/** 用户填的服务器地址换成一条只放行该主机和端口的规则，写错时返回 null */
internal fun modServerHost(address: String): String? {
    val text = address.trim()
    val url = (if ("://" in text) text else "http://$text").toHttpUrlOrNull() ?: return null
    return "${url.host}:${url.port}".takeIf { NetworkRule.parse(it) != null }
}
