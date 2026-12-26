package moe.ouom.neriplayer.ui.viewmodel.mod

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.activity.auth.mod.ModWebLoginAnswer
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.mod.account.ModAccounts
import moe.ouom.neriplayer.mod.account.ModQrCode
import moe.ouom.neriplayer.mod.account.ModQrState
import moe.ouom.neriplayer.mod.manifest.ModLoginField
import moe.ouom.neriplayer.mod.manifest.NetworkRule
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.viewmodel.feedbackText
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private const val QR_POLL_MILLIS = 2_000L

/** 五分钟没人扫就不再问了，模组可以停下来 */
private const val QR_POLLS = 150
private const val QR_FAILURES = 3

/** 表单内容和网页上的 Cookie 只在内存里经过，登录后由模组换来的会话才会加密保存 */
internal class ModLoginViewModel(private val accounts: ModAccounts = AppContainer.mods.manager.accounts) : ViewModel() {
    class Code(val text: String, val hint: String, val state: ModQrState)

    /** 几个登录窗口共用这里，[modId] 说明这是哪个模组的。[done] 表示登录好了，窗口可以关掉 */
    data class State(
        val modId: String = "", val busy: Boolean = false, val error: UiText? = null, val code: Code? = null, val done: Boolean = false
    )

    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()
    private var job: Job? = null

    /** 各个模组正在退出的那一次。退出要等平台回话，等的时候又登录的话，晚到的退出会把新账号清掉 */
    private val leaving = HashMap<String, Job>()

    fun login(mod: InstalledMod, values: Map<String, String>) {
        val addresses = mod.contributions.source?.login?.fields.orEmpty()
            .filter { it.type == ModLoginField.TYPE_SERVER }
            .associate { it.key to modServerAddress(values[it.key].orEmpty()) }
        val servers = addresses.values.map(::modServerHost)
        if (null in servers) {
            fail(mod.id, feedbackText(CoreCommonR.string.mod_login_bad_server))
            return
        }
        attempt(mod.id) { accounts.login(mod.id, values + addresses, servers.filterNotNull()) }
    }

    /** 用户在网页上登录好了 */
    fun finishWeb(modId: String, answer: ModWebLoginAnswer) =
        attempt(modId) { accounts.finishWeb(modId, answer.cookies, answer.url, answer.userAgent) }

    /** 取一张二维码，一直问到扫好或者过期为止 */
    fun showCode(modId: String) = attempt(modId) {
        val code = accounts.startQr(modId)
        fun show(state: ModQrState) {
            mutableState.value = State(modId, code = Code(code.text, code.hint, state))
        }
        show(ModQrState.Waiting)
        follow(modId, code, ::show)
    }

    /** 返回有没有登录成功。偶尔断一次网不算失败 */
    private suspend fun follow(modId: String, code: ModQrCode, show: (ModQrState) -> Unit): Boolean {
        var failures = 0
        repeat(QR_POLLS) {
            delay(QR_POLL_MILLIS)
            val state = try {
                accounts.checkQr(modId, code).also { failures = 0 }
            } catch (error: IOException) {
                if (++failures == QR_FAILURES) throw error
                return@repeat
            }
            if (state == ModQrState.Done) return true
            show(state)
            if (state == ModQrState.Expired) return false
        }
        show(ModQrState.Expired)
        return false
    }

    /** [action] 返回 false 表示还没登录上，界面停在它最后显示的样子 */
    private fun attempt(modId: String, action: suspend () -> Any) {
        job?.cancel()
        mutableState.value = State(modId, busy = true)
        job = viewModelScope.launch {
            try {
                leaving[modId]?.join()
                if (action() != false) mutableState.value = State(modId, done = true)
            } catch (error: IOException) {
                fail(modId, modFailureText(error, CoreCommonR.string.mod_login_failed))
            }
        }
    }

    /** 上一次还没退完时不再退一遍 */
    fun logout(modId: String, onFailed: (UiText) -> Unit) {
        if (leaving[modId]?.isActive == true) return
        leaving[modId] = viewModelScope.launch {
            try {
                accounts.logout(modId)
            } catch (error: IOException) {
                onFailed(modFailureText(error, CoreCommonR.string.mod_load_failed))
            }
        }
    }

    fun fail(modId: String, error: UiText) {
        mutableState.value = State(modId, error = error)
    }

    fun reset() {
        job?.cancel()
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
