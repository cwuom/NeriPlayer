package moe.ouom.neriplayer.kmp.mod

import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.mod.account.ModAccounts
import moe.ouom.neriplayer.mod.account.ModQrCode
import moe.ouom.neriplayer.mod.account.ModQrState
import moe.ouom.neriplayer.mod.manifest.ModLoginField
import moe.ouom.neriplayer.mod.manifest.NetworkRule
import moe.ouom.neriplayer.mod.store.InstalledMod
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

enum class ModCodeStage { WAITING, SCANNED, EXPIRED, DONE, FAILED }

/** 二维码现在的样子，[text] 是要画成码的内容 */
data class ModCodeState(val stage: ModCodeStage, val text: String = "", val hint: String = "", val trouble: ModTrouble? = null)

/** 模组音源的登录。表单内容和网页上的 Cookie 只在内存里经过，登录后由模组换来的会话才会存进钥匙串 */
class ModLogins internal constructor(private val accounts: ModAccounts, private val find: (String) -> InstalledMod?, private val scope: CoroutineScope) {
    private var job: Job? = null

    @Throws(NeriException::class, CancellationException::class)
    suspend fun signIn(id: String, values: Map<String, String>) = modGuarded {
        val addresses = find(id)?.contributions?.source?.login?.fields.orEmpty().filter { it.type == ModLoginField.TYPE_SERVER }
            .associate { it.key to withScheme(values[it.key].orEmpty()) }
        accounts.login(id, values + addresses, addresses.values.map { host(it) ?: throw BadServerException() })
        Unit
    }

    /** 登录网页不在这个模组获准访问的网站里时是 null */
    fun webPage(id: String): ModWebPage? = find(id)?.let(ModWebPage::of)

    @Throws(NeriException::class, CancellationException::class)
    suspend fun finishWeb(id: String, cookies: Map<String, String>, url: String, userAgent: String) = modGuarded {
        accounts.finishWeb(id, cookies, url, userAgent)
        Unit
    }

    /** 取一张二维码，一直问到扫好或者过期为止 */
    fun showCode(id: String, onChange: (ModCodeState) -> Unit) {
        job?.cancel()
        job = scope.launch {
            try {
                val code = accounts.startQr(id)
                onChange(ModCodeState(ModCodeStage.WAITING, code.text, code.hint))
                follow(id, code, onChange)
            } catch (error: IOException) {
                onChange(ModCodeState(ModCodeStage.FAILED, trouble = troubleOf(error)))
            }
        }
    }

    fun stopCode() {
        job?.cancel()
    }

    /** 偶尔断一次网不算失败 */
    private suspend fun follow(id: String, code: ModQrCode, onChange: (ModCodeState) -> Unit) {
        var failures = 0
        repeat(QR_POLLS) {
            delay(QR_POLL_MS)
            val state = try {
                accounts.checkQr(id, code).also { failures = 0 }
            } catch (error: IOException) {
                if (++failures == QR_FAILURES) throw error
                return@repeat
            }
            onChange(ModCodeState(stages.getValue(state), code.text, code.hint))
            if (state == ModQrState.Done || state == ModQrState.Expired) return
        }
        onChange(ModCodeState(ModCodeStage.EXPIRED, code.text, code.hint))
    }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun signOut(id: String) = modGuarded { accounts.logout(id) }

    internal companion object {
        const val QR_POLL_MS = 2_000L

        /** 五分钟没人扫就不再问了，模组可以停下来 */
        const val QR_POLLS = 150
        const val QR_FAILURES = 3
        val stages = mapOf(
            ModQrState.Waiting to ModCodeStage.WAITING, ModQrState.Scanned to ModCodeStage.SCANNED,
            ModQrState.Expired to ModCodeStage.EXPIRED, ModQrState.Done to ModCodeStage.DONE
        )

        /** 没写协议时按 https 处理。模组拿到的和放行的必须是同一个地址，账号密码也不能悄悄走明文 */
        fun withScheme(input: String): String = input.trim().let { if (it.isEmpty() || "://" in it) it else "https://$it" }

        /** 换成一条只放行该主机和端口的规则，写错时返回 null */
        fun host(address: String): String? {
            val url = address.toHttpUrlOrNull() ?: return null
            return "${url.host}:${url.port}".takeIf { NetworkRule.parse(it) != null }
        }
    }
}
