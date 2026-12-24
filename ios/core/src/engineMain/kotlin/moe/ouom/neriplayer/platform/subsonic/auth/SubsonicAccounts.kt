package moe.ouom.neriplayer.platform.subsonic.auth

import java.util.UUID
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import moe.ouom.neriplayer.kmp.subsonic.ServerAccount
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicCoverReference
import okhttp3.HttpUrl.Companion.toHttpUrl

/** 和安卓一样不含密码。[revision] 变了，之前的请求和缓存就都作废 */
data class SubsonicProfile(
    val id: String,
    val label: String,
    val baseUrl: String,
    val username: String,
    val enabled: Boolean = true,
    val revision: Long = 0L
)

class SubsonicCredentials(val profile: SubsonicProfile, val password: String) {
    // 不让密码跟着日志或调试输出跑出去
    override fun toString(): String = "SubsonicCredentials(profileId=${profile.id})"
}

/** 安卓那边自己加密保存账号，这里账号由钥匙串保管，添加和修改也都在 [moe.ouom.neriplayer.kmp.app.MusicCore] 里，只在这里给共用的代码查 */
class SubsonicAccounts {
    private class Entry(val account: ServerAccount, val profile: SubsonicProfile)

    @Volatile
    private var entries: List<Entry>? = null
    private val state = MutableStateFlow<List<SubsonicProfile>>(emptyList())
    val profiles: StateFlow<List<SubsonicProfile>> = state.asStateFlow()
    val isLoaded: Boolean get() = entries != null

    /** 只改名字不算换了配置，正在看的列表不用重新取 */
    internal fun set(accounts: List<ServerAccount>) {
        val old = entries.orEmpty().associateBy { it.account.id }
        val fresh = accounts.map { account ->
            val before = old[account.id]
            val revision = when {
                before == null -> 0L
                before.account.copy(name = account.name) == account -> before.profile.revision
                else -> before.profile.revision + 1
            }
            Entry(account, SubsonicProfile(account.id, account.name, account.baseUrl.trimEnd('/') + "/", account.username, revision = revision))
        }
        entries = fresh
        state.value = fresh.map { it.profile }
        loaded.complete(Unit)
    }

    private val loaded = CompletableDeferred<Unit>()

    /** 钥匙串还没读完时先等着，不能当成一个账号都没有 */
    suspend fun load() = loaded.await()

    fun profile(id: String): SubsonicProfile? = entry(id)?.profile

    fun credentials(id: String): SubsonicCredentials =
        entry(id)?.let { SubsonicCredentials(it.profile, it.account.password) } ?: throw IllegalStateException("music server account is gone")

    internal fun coverOwner(reference: SubsonicCoverReference): ServerAccount? = entries?.lastOrNull { reference.matches(it.profile) }?.account

    /** 安卓早期版本的封面写法，到了这里已经在同步时换过 */
    fun portableCoverUrl(raw: String?): String? = raw

    fun save(profile: SubsonicProfile, @Suppress("UNUSED_PARAMETER") password: String, @Suppress("UNUSED_PARAMETER") expectedRevision: Long? = null): Nothing =
        throw UnsupportedOperationException("accounts are kept in the keychain: ${profile.id}")

    private fun entry(id: String): Entry? = entries?.firstOrNull { it.account.id == id }

    companion object {
        fun draft(label: String, address: String, username: String): SubsonicProfile =
            address.trim().toHttpUrl().let { SubsonicProfile(UUID.randomUUID().toString(), label.trim().ifBlank { it.host }, it.toString(), username.trim()) }
    }
}
