package moe.ouom.neriplayer.mod.account

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import moe.ouom.neriplayer.mod.ModSessionVault
import moe.ouom.neriplayer.mod.audio.ModMedia
import moe.ouom.neriplayer.mod.broker.whole
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.runtime.ModLogs
import moe.ouom.neriplayer.mod.runtime.ModStoppedException
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.store.ModRegistry
import moe.ouom.neriplayer.mod.trace.ModTraces

/** 一张等着被扫的二维码。[ticket] 是模组自己的凭据，查有没有扫过时原样交回去 */
class ModQrCode internal constructor(val text: String, val hint: String, internal val ticket: JsonElement)

enum class ModQrState { Waiting, Scanned, Expired, Done }

internal typealias AccountCall = suspend (modId: String, method: String, input: JsonElement, timeoutMillis: Long) -> JsonElement

/**
 * 模组音源的登录
 *
 * 登录后换来的会话加密存放，每个模组只碰得到自己的那一份。续期由脚本自己做，
 * 但只能替换用户已经登录的那个账号：退出或换过账号以后，还没做完的续期一律作废
 */
class ModAccounts internal constructor(
    private val registry: ModRegistry,
    private val vault: ModSessionVault,
    private val logs: ModLogs,
    private val traces: ModTraces,
    private val now: () -> Long,
    private val send: AccountCall
) {
    private val writes = Mutex()
    private val logins = Mutex()

    /**
     * [serverHosts] 是登录表单里的服务器地址，用户亲手填写即视为允许该模组访问。
     * 登录成了才换掉原来的，没成时原来登录着的那个账号照常能用
     */
    suspend fun login(modId: String, values: Map<String, String>, serverHosts: List<String>): String = logins.withLock {
        registry.change(modId) { it.copy(signingInHosts = serverHosts) }
        try {
            signIn(modId, call(modId, "source.login", buildJsonObject {
                putJsonObject("values") { values.forEach { (key, value) -> put(key, value) } }
            }), serverHosts)
        } finally {
            registry.change(modId) { it.copy(signingInHosts = emptyList()) }
        }
    }

    suspend fun startQr(modId: String): ModQrCode {
        val answer = call(modId, "source.login.qr", JsonNull) as? JsonObject
        val text = answer.content("text")?.takeIf { it.toByteArray().size in 1..MAX_QR_BYTES } ?: throw IOException("login returned no code")
        return ModQrCode(text, answer.content("hint").orEmpty().take(MAX_HINT_CHARS), answer?.get("ticket") ?: JsonNull)
    }

    suspend fun checkQr(modId: String, code: ModQrCode): ModQrState {
        val answer = call(modId, "source.login.check", code.ticket)
        if (answer is JsonObject) return ModQrState.Done.also { signIn(modId, answer) }
        return when ((answer as? JsonPrimitive)?.contentOrNull) {
            "scanned" -> ModQrState.Scanned
            "expired" -> ModQrState.Expired
            else -> ModQrState.Waiting
        }
    }

    /** 用户在网页上登录好了，[cookies] 只有这个模组允许访问的网站的 */
    suspend fun finishWeb(modId: String, cookies: Map<String, String>, url: String, userAgent: String): String =
        signIn(modId, call(modId, "source.login.web", buildJsonObject {
            putJsonObject("cookies") { cookies.forEach { (name, value) -> put(name, value) } }
            put("url", url)
            put("userAgent", userAgent)
        }))

    suspend fun logout(modId: String) {
        try {
            send(modId, "source.logout", JsonNull, LOGOUT_TIMEOUT_MILLIS)
        } catch (error: IOException) {
            // 对方的服务器没响应不该拦着用户在这台设备上退出
            logs.append(modId, 'e', error.message ?: "logout failed")
        }
        writes.withLock {
            withContext(Dispatchers.IO) { vault.write(modId, null) }
            registry.change(modId) { it.copy(accountName = null, accountExpired = false, accountCard = ModAccountCard(), serverHosts = emptyList()) }
        }
        traces.note(modId, ModTraces.SIGNED_OUT)
    }

    /** 卸载时登录信息和模组一起消失，还没做完的登录和续期不会在后面又存一份。登录信息删不掉就不卸载，不然再也没有地方能清掉它 */
    internal suspend fun forget(modId: String) = writes.withLock {
        withContext(Dispatchers.IO) { vault.write(modId, null) }
        registry.remove(modId)
    }

    private suspend fun call(modId: String, method: String, input: JsonElement): JsonElement =
        send(modId, method, input, SIGN_IN_TIMEOUT_MILLIS)

    /** [serverHosts] 为空表示不换服务器 */
    private suspend fun signIn(modId: String, answer: JsonElement, serverHosts: List<String>? = null): String {
        val account = answer as? JsonObject
        val name = account.content("name")?.take(MAX_NAME_CHARS) ?: throw IOException("login returned no account")
        writes.withLock {
            store(modId, name, account?.get("session") ?: JsonNull, serverHosts, byUser = true) { mod -> draw(ModAccountCard(), account.orEmpty(), mod) }
        }
        traces.note(modId, ModTraces.SIGNED_IN)
        return name
    }

    internal suspend fun keep(modId: String, name: String, session: JsonElement) = writes.withLock { store(modId, name, session) }

    private suspend fun store(
        modId: String, name: String, session: JsonElement, serverHosts: List<String>? = null, byUser: Boolean = false,
        card: (InstalledMod) -> ModAccountCard = InstalledMod::accountCard
    ) {
        val text = session.toString()
        if (text.length > MAX_SESSION_CHARS) throw IOException("the session is too large")
        // 登录时填的服务器这时还在允许访问的名单里，头像可以来自那里
        val drawn = card(registry.find(modId) ?: throw ModStoppedException("mod is not installed"))
        withContext(Dispatchers.IO) { vault.write(modId, text) }
        registry.change(modId) {
            val at = maxOf(now(), it.accountAt + 1)
            it.copy(
                accountName = name, accountAt = at, signedInAt = if (byUser) at else it.signedInAt, accountExpired = false, accountCard = drawn,
                serverHosts = serverHosts ?: it.serverHosts
            )
        }
    }

    /** 脚本续期以后存下新的会话。`at` 是它开始续期时看到的时刻，对不上就是用户已经换了账号 */
    internal suspend fun save(mod: InstalledMod, input: JsonElement): JsonElement = writes.withLock {
        val current = current(mod.id, input)
        val session = (input as JsonObject)["session"] ?: throw IOException("missing argument: session")
        store(mod.id, input.content("name")?.take(MAX_NAME_CHARS) ?: current.accountName.orEmpty(), session) { draw(it.accountCard, input, it) }
        JsonPrimitive(registry.find(mod.id)?.accountAt ?: 0L)
    }

    /** 头像、会员这些随时会变，不用重新登录就能换上新的 */
    internal suspend fun update(mod: InstalledMod, input: JsonElement): JsonElement = writes.withLock {
        val current = current(mod.id, input)
        val drawn = draw(current.accountCard, input as JsonObject, current)
        registry.change(mod.id) { it.copy(accountCard = drawn) }
        JsonNull
    }

    private fun draw(card: ModAccountCard, fields: Map<String, JsonElement>, mod: InstalledMod): ModAccountCard {
        val drawn = card.with(JsonObject(fields), mod)
        val avatar = JsonObject(fields).content(ModAccountCard.AVATAR)
        if (avatar != null && drawn.avatarUrl == null) logs.append(mod.id, 'w', "avatarUrl is not used, its host is not in @permission network")
        return drawn
    }

    /** 续不上了。账号留着，界面上提醒用户重新登录 */
    internal suspend fun expire(mod: InstalledMod, input: JsonElement): JsonElement = writes.withLock {
        current(mod.id, input)
        registry.change(mod.id) { it.copy(accountExpired = true) }
        JsonNull
    }

    /** 没有登录着的账号时，存着什么都不交出去 */
    internal fun session(mod: InstalledMod): JsonElement =
        vault.takeIf { mod.accountName != null }?.read(mod.id)?.let(Json::parseToJsonElement) ?: JsonNull

    internal fun state(mod: InstalledMod): JsonElement = if (mod.accountName == null) JsonNull else buildJsonObject {
        put("name", mod.accountName)
        put("at", mod.accountAt)
        put("expired", mod.accountExpired)
        put(ModAccountCard.AVATAR, mod.accountCard.avatarUrl?.let(ModMedia::withoutFragment))
        put(ModAccountCard.DETAIL, mod.accountCard.detail)
        put(ModAccountCard.BADGE, mod.accountCard.badge)
        put(ModAccountCard.EXPIRES, mod.accountCard.expiresAt)
    }

    private fun current(modId: String, input: JsonElement): InstalledMod {
        val mod = registry.find(modId)?.takeIf { it.accountName != null && it.isGranted(ModPermission.Account) }
            ?: throw IOException("nobody is signed in")
        if (input.whole("at") != mod.accountAt) throw IOException("the account has changed")
        return mod
    }

    private fun JsonObject?.content(key: String): String? =
        (this?.get(key) as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotEmpty)

    private companion object {
        const val LOGOUT_TIMEOUT_MILLIS = 5_000L
        const val SIGN_IN_TIMEOUT_MILLIS = 20_000L
        const val MAX_NAME_CHARS = 80
        const val MAX_HINT_CHARS = 200
        const val MAX_QR_BYTES = 1_000
        const val MAX_SESSION_CHARS = 64 * 1024
    }
}
