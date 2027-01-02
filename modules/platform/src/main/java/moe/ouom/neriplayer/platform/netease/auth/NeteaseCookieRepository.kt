@file:Suppress("DEPRECATION")

package moe.ouom.neriplayer.platform.netease.auth

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.platform.netease.auth/NeteaseCookieRepository
 * Created: 2025/8/9
 */

import moe.ouom.neriplayer.data.model.netease.auth.NETEASE_LOGIN_COOKIE_KEYS
import moe.ouom.neriplayer.data.model.netease.auth.NeteaseAccount
import moe.ouom.neriplayer.data.model.netease.auth.NeteaseAuthBundle
import moe.ouom.neriplayer.data.model.netease.auth.NeteaseCookieValidationResult
import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.VisibleForTesting
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import moe.ouom.neriplayer.common.storage.AccountPreferencesOpener
import moe.ouom.neriplayer.common.storage.SecurePreferencesOpener
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.auth.SavedCookieAuthHealth
import moe.ouom.neriplayer.data.model.auth.SavedCookieAuthState
import moe.ouom.neriplayer.common.logging.NPLogger
import org.json.JSONObject
import java.io.File
import java.io.IOException

private const val NETEASE_AUTH_PREFS = "netease_auth_secure_prefs"
private const val KEY_NETEASE_ACCOUNTS = "netease_accounts"
private const val KEY_NETEASE_AUTH_BUNDLE = "netease_auth_bundle"
private const val NETEASE_COOKIE_FALLBACK_OS = "pc"
private const val NETEASE_COOKIE_FALLBACK_APPVER = "8.10.35"

private const val LEGACY_COOKIE_STORE_NAME = "auth_store"
private val Context.cookieDataStore by preferencesDataStore(LEGACY_COOKIE_STORE_NAME)

@VisibleForTesting
internal fun Context.neteaseLegacyStoreForTest() = cookieDataStore

object CookieKeys {
    val NETEASE_COOKIE_JSON = stringPreferencesKey("netease_cookie_json")
}

private val NETEASE_COOKIE_NAME_REGEX = Regex("^[!#$%&'*+.^_`|~0-9A-Za-z-]+$")

fun validateAndSanitizeNeteaseCookies(
    cookies: Map<String, String>,
    includeFallbackCookies: Boolean = true
): NeteaseCookieValidationResult {
    val sanitized = linkedMapOf<String, String>()
    val rejected = linkedSetOf<String>()

    cookies.forEach { (rawKey, rawValue) ->
        val key = rawKey.trim()
        val value = rawValue.trim()
        val rejectedKey = key.ifBlank { "<blank>" }
        when {
            key.isBlank() -> rejected += rejectedKey
            !NETEASE_COOKIE_NAME_REGEX.matches(key) -> rejected += rejectedKey
            value.isBlank() -> rejected += rejectedKey
            value.any { it.isISOControl() } -> rejected += rejectedKey
            ';' in value -> rejected += rejectedKey
            else -> sanitized[key] = value
        }
    }

    if (includeFallbackCookies && sanitized.isNotEmpty()) {
        sanitized.putIfAbsent("os", NETEASE_COOKIE_FALLBACK_OS)
        sanitized.putIfAbsent("appver", NETEASE_COOKIE_FALLBACK_APPVER)
    }

    return NeteaseCookieValidationResult(
        sanitizedCookies = sanitized,
        rejectedKeys = rejected.toList()
    )
}

fun evaluateNeteaseAuthHealth(
    bundle: NeteaseAuthBundle,
    now: Long = System.currentTimeMillis()
): SavedCookieAuthHealth {
    val normalized = bundle.normalized(savedAt = bundle.savedAt)
    val loginCookieKeys = NETEASE_LOGIN_COOKIE_KEYS.filter { key ->
        !normalized.cookies[key].isNullOrBlank()
    }
    if (loginCookieKeys.isEmpty()) {
        return SavedCookieAuthHealth(
            state = SavedCookieAuthState.Missing,
            savedAt = normalized.savedAt,
            checkedAt = now
        )
    }

    val savedAt = normalized.savedAt
    val ageMs = if (savedAt > 0L) {
        (now - savedAt).coerceAtLeast(0L)
    } else {
        Long.MAX_VALUE
    }
    return SavedCookieAuthHealth(
        state = SavedCookieAuthState.Valid,
        savedAt = savedAt,
        checkedAt = now,
        ageMs = ageMs,
        loginCookieKeys = loginCookieKeys
    )
}

/** 备份恢复结果：成功恢复的账号数与因无效/重复被丢弃的数量 */
data class NeteaseAccountRestoreOutcome(
    val success: Boolean,
    val restored: Int,
    val dropped: Int
)

/**
 * 网易云多账号仓库。
 *
 * [cookieFlow] 与 [authHealthFlow] 仍表示「当前账号」的 Cookie 与健康状态，
 * 因此所有观察这两个流的既有消费方（客户端、同步、首页、媒体库等）在切换账号时会自动跟随，
 * 无需逐一改造。多账号的列表与当前账号由 [accountsFlow] / [activeAccountIdFlow] 提供。
 */
class NeteaseCookieRepository(private val context: Context) {
    private val mutationLock = Any()
    private var encryptedPrefs: SharedPreferences

    @VisibleForTesting
    internal fun setEncryptedPrefsForTest(preferences: SharedPreferences) {
        synchronized(mutationLock) { encryptedPrefs = preferences }
    }

    private val _accountsFlow: MutableStateFlow<List<NeteaseAccount>>
    private val _activeAccountIdFlow: MutableStateFlow<String?>
    private val _cookieFlow: MutableStateFlow<Map<String, String>>
    private val _authHealthFlow: MutableStateFlow<SavedCookieAuthHealth>

    /** 已登录的账号列表，主账号之外的顺序即添加顺序 */
    val accountsFlow: StateFlow<List<NeteaseAccount>>
        get() = _accountsFlow.asStateFlow()

    /** 当前正在使用的账号标识，未登录时为 null */
    val activeAccountIdFlow: StateFlow<String?>
        get() = _activeAccountIdFlow.asStateFlow()

    /** 当前账号的 Cookie（保持旧语义，切换账号时自动变化） */
    val cookieFlow: StateFlow<Map<String, String>>
        get() = _cookieFlow.asStateFlow()

    val authHealthFlow: StateFlow<SavedCookieAuthHealth>
        get() = _authHealthFlow.asStateFlow()

    val requiresCompatibilityStorageWarning: Boolean
        get() = AccountPreferencesOpener.isCompatibilityStorage(encryptedPrefs)

    val isAuthStoragePersistent: Boolean
        get() = SecurePreferencesOpener.isPersistent(encryptedPrefs)

    init {
        encryptedPrefs = openEncryptedPrefsWithRecovery()
        val collection = loadAccountCollection()
        _accountsFlow = MutableStateFlow(collection.accounts)
        _activeAccountIdFlow = MutableStateFlow(collection.activeAccountId)
        val bundle = collection.activeAccount?.let { NeteaseAuthBundle(it.cookies, it.savedAt) }
            ?: NeteaseAuthBundle()
        _cookieFlow = MutableStateFlow(bundle.cookies)
        _authHealthFlow = MutableStateFlow(evaluateNeteaseAuthHealth(bundle))
        NPLogger.i(
            "NERI-CookieRepo",
            "Loaded NetEase accounts: count=${collection.accounts.size}, active=${collection.activeAccountId?.take(8)}, " +
                "state=${_authHealthFlow.value.state}, persistent=$isAuthStoragePersistent, compatibilityStorage=$requiresCompatibilityStorageWarning"
        )
    }

    fun getAccountsOnce(): List<NeteaseAccount> = synchronized(mutationLock) { _accountsFlow.value }

    fun getActiveAccountIdOnce(): String? = synchronized(mutationLock) { _activeAccountIdFlow.value }

    fun getActiveAccountOnce(): NeteaseAccount? = synchronized(mutationLock) {
        val id = _activeAccountIdFlow.value ?: return@synchronized null
        _accountsFlow.value.firstOrNull { it.accountId == id }
    }

    fun getCookiesOnce(): Map<String, String> = _cookieFlow.value

    fun <T> withCurrentCookies(action: (Map<String, String>) -> T): T {
        return synchronized(mutationLock) {
            action(_cookieFlow.value)
        }
    }

    fun withCurrentCookiesIfMatches(
        expectedCookies: Map<String, String>,
        action: (Map<String, String>) -> Unit
    ): Boolean {
        return synchronized(mutationLock) {
            if (_cookieFlow.value != expectedCookies) return@synchronized false
            action(_cookieFlow.value)
            true
        }
    }

    fun getAuthHealthOnce(): SavedCookieAuthHealth = _authHealthFlow.value

    fun getAuthHealth(
        now: Long = System.currentTimeMillis()
    ): SavedCookieAuthHealth = evaluateNeteaseAuthHealth(currentBundle(), now)

    fun validateCookies(cookies: Map<String, String>): NeteaseCookieValidationResult {
        return validateAndSanitizeNeteaseCookies(cookies)
    }

    /**
     * 添加或更新一个账号，并把它设为当前账号。
     *
     * 登录凭证 [cookies] 必须包含 `MUSIC_U`，否则返回 null。
     * [makePrimary] 为 true 时把它设为主账号；否则仅当这是第一个账号时自动成为主账号。
     * 同一账号（相同 `MUSIC_U`）再次保存按更新处理，保留已回填的资料与主账号标记。
     */
    fun saveAccount(
        cookies: Map<String, String>,
        savedAt: Long = System.currentTimeMillis(),
        makePrimary: Boolean = false
    ): String? = synchronized(mutationLock) { saveAccountLocked(cookies, savedAt, makePrimary) }

    /** 兼容旧接口：保存到「当前」账号，等价于 [saveAccount] 的添加/更新语义 */
    fun saveCookies(
        cookies: Map<String, String>,
        savedAt: Long = System.currentTimeMillis()
    ): Boolean {
        return synchronized(mutationLock) {
            saveAccountLocked(cookies, savedAt, makePrimary = false) != null
        }
    }

    /** 从备份恢复全部账号并替换现有账号集合；没有可用账号时返回 false 且不改动现有数据 */
    fun restoreAccounts(accounts: List<NeteaseAccount>, activeAccountId: String?): Boolean =
        restoreAccountsWithOutcome(accounts, activeAccountId).success

    /** 同 [restoreAccounts]，同时报告被丢弃的无效/重复账号数量，供导入提示 */
    fun restoreAccountsWithOutcome(
        accounts: List<NeteaseAccount>,
        activeAccountId: String?
    ): NeteaseAccountRestoreOutcome {
        return synchronized(mutationLock) {
            val result = restoreNeteaseAccounts(accounts, activeAccountId)
                ?: return@synchronized NeteaseAccountRestoreOutcome(false, 0, accounts.size)
            val success = persistLocked(result.collection.accounts, result.collection.activeAccountId)
            NeteaseAccountRestoreOutcome(
                success = success,
                restored = if (success) result.collection.accounts.size else 0,
                dropped = result.dropped
            )
        }
    }

    /** only applies a session update when the account snapshot is still current */
    fun saveCookiesIfCurrent(
        expectedCookies: Map<String, String>,
        cookies: Map<String, String>,
        savedAt: Long = System.currentTimeMillis()
    ): Boolean {
        return synchronized(mutationLock) {
            if (_cookieFlow.value != expectedCookies) {
                NPLogger.d("NERI-CookieRepo", "Skipped session cookie update: account changed since the request started")
                return@synchronized false
            }
            val validation = validateCookies(cookies)
            if (!validation.isAccepted) return@synchronized false
            val activeId = _activeAccountIdFlow.value ?: return@synchronized false
            if (neteaseAccountId(validation.sanitizedCookies) != activeId) return@synchronized false
            val updated = _accountsFlow.value.map { account ->
                if (account.accountId == activeId) {
                    account.copy(cookies = validation.sanitizedCookies, savedAt = savedAt).normalized(savedAt = savedAt)
                } else {
                    account
                }
            }
            persistLocked(updated, activeId)
        }
    }

    /** 切换当前账号；账号不存在时返回 false，已是当前账号时直接返回 true 且不重复写盘 */
    fun switchAccount(accountId: String): Boolean {
        return synchronized(mutationLock) {
            if (_accountsFlow.value.none { it.accountId == accountId }) return@synchronized false
            if (_activeAccountIdFlow.value == accountId) return@synchronized true
            if (!persistLocked(_accountsFlow.value, accountId)) return@synchronized false
            NPLogger.d("NERI-CookieRepo", "Switched NetEase account to ${accountId.take(8)}…")
            true
        }
    }

    /** 移除一个账号；移除主账号时第一个剩余账号自动补位为主账号，移除当前账号时切到第一个剩余账号 */
    fun removeAccount(accountId: String) {
        synchronized(mutationLock) {
            if (_accountsFlow.value.none { it.accountId == accountId }) return@synchronized
            val remaining = _accountsFlow.value.filterNot { it.accountId == accountId }
            val normalized = if (remaining.isNotEmpty() && remaining.none { it.isPrimary }) {
                remaining.mapIndexed { index, account ->
                    if (index == 0) account.copy(isPrimary = true) else account
                }
            } else {
                remaining
            }
            val activeId = _activeAccountIdFlow.value
            val nextActiveId = if (activeId == accountId) normalized.firstOrNull()?.accountId else activeId
            if (!persistLocked(normalized, nextActiveId)) {
                throw IOException("Failed to remove NetEase account from storage")
            }
        }
    }

    /** 把一个账号设为主账号，其余账号取消主标记；已是唯一主账号时不重复写盘 */
    fun setPrimaryAccount(accountId: String): Boolean {
        return synchronized(mutationLock) {
            val current = _accountsFlow.value
            val target = current.firstOrNull { it.accountId == accountId } ?: return@synchronized false
            if (target.isPrimary && current.count { it.isPrimary } == 1) return@synchronized true
            val accounts = current.map { account ->
                account.copy(isPrimary = account.accountId == accountId)
            }
            persistLocked(accounts, _activeAccountIdFlow.value)
        }
    }

    /**
     * 登录后异步回填账号资料（userId / 昵称 / 头像），只更新给定账号，不影响当前账号与登录态。
     * 若回填的 userId 与已有账号重复（同一用户重登后 MUSIC_U 变化），合并重复账号，避免列表里出现两份。
     */
    fun updateAccountProfile(
        accountId: String,
        userId: Long? = null,
        nickname: String? = null,
        avatarUrl: String? = null
    ) {
        synchronized(mutationLock) {
            val current = _accountsFlow.value
            val target = current.firstOrNull { it.accountId == accountId } ?: return
            val updatedTarget = target.copy(
                userId = userId ?: target.userId,
                nickname = nickname ?: target.nickname,
                avatarUrl = avatarUrl ?: target.avatarUrl
            )
            val duplicate = userId?.let { id ->
                current.firstOrNull { it.accountId != accountId && it.userId == id }
            }
            val activeId = _activeAccountIdFlow.value
            val accounts = if (duplicate != null) {
                // 保留当前正在使用的账号；都不是当前账号时保留较新的登录，避免迟到的旧资料请求把新登录覆盖掉
                val keepTarget = when {
                    activeId == accountId -> true
                    activeId == duplicate.accountId -> false
                    else -> updatedTarget.savedAt >= duplicate.savedAt
                }
                val survivor = if (keepTarget) {
                    updatedTarget.copy(
                        nickname = updatedTarget.nickname ?: duplicate.nickname,
                        avatarUrl = updatedTarget.avatarUrl ?: duplicate.avatarUrl,
                        isPrimary = updatedTarget.isPrimary || duplicate.isPrimary
                    )
                } else {
                    duplicate.copy(
                        userId = duplicate.userId ?: updatedTarget.userId,
                        nickname = duplicate.nickname ?: updatedTarget.nickname,
                        avatarUrl = duplicate.avatarUrl ?: updatedTarget.avatarUrl,
                        isPrimary = duplicate.isPrimary || updatedTarget.isPrimary
                    )
                }
                val removedId = if (keepTarget) duplicate.accountId else accountId
                val remaining = current.mapNotNull { account ->
                    when (account.accountId) {
                        removedId -> null
                        survivor.accountId -> survivor
                        else -> account
                    }
                }
                val primaryId = remaining.firstOrNull { it.isPrimary }?.accountId
                    ?: remaining.firstOrNull()?.accountId
                remaining.map { it.copy(isPrimary = it.accountId == primaryId) }
            } else {
                current.map { if (it.accountId == accountId) updatedTarget else it }
            }
            if (accounts == current && activeId == _activeAccountIdFlow.value) return
            val collection = NeteaseAccountCollection(accounts, activeId)
            if (writeAccountCollection(collection)) publishLocked(collection)
        }
    }

    fun clear() {
        synchronized(mutationLock) {
            if (!writeAccountCollection(NeteaseAccountCollection())) {
                throw IOException("Failed to clear NetEase account storage")
            }
            publishLocked(NeteaseAccountCollection())
            NPLogger.d("NERI-CookieRepo", "Cleared all saved NetEase accounts.")
        }
    }

    fun refreshHealth(now: Long = System.currentTimeMillis()) {
        _authHealthFlow.value = evaluateNeteaseAuthHealth(currentBundle(), now)
    }

    private fun saveAccountLocked(
        cookies: Map<String, String>,
        savedAt: Long,
        makePrimary: Boolean
    ): String? {
        val validation = validateCookies(cookies)
        if (!validation.isAccepted) {
            NPLogger.w(
                "NERI-CookieRepo",
                "Rejected invalid NetEase cookies. rejectedKeys=${validation.rejectedKeys.joinToString()}"
            )
            return null
        }
        val accountId = neteaseAccountId(validation.sanitizedCookies)
        if (accountId == null) {
            NPLogger.w("NERI-CookieRepo", "Rejected NetEase cookies without a MUSIC_U login credential")
            return null
        }
        val current = _accountsFlow.value
        val existing = current.firstOrNull { it.accountId == accountId }
        val shouldBePrimary = makePrimary || current.isEmpty()
        val account = NeteaseAccount(
            accountId = accountId,
            userId = existing?.userId,
            nickname = existing?.nickname,
            avatarUrl = existing?.avatarUrl,
            cookies = validation.sanitizedCookies,
            savedAt = savedAt,
            isPrimary = existing?.isPrimary == true || shouldBePrimary
        ).normalized(savedAt = savedAt)
        val accounts = if (existing != null) {
            current.map { if (it.accountId == accountId) account else it }
        } else {
            current + account
        }
        // 一旦有账号被设为主账号，其余账号的主标记都要取消，保证主账号唯一
        val normalized = if (account.isPrimary) {
            accounts.map { if (it.accountId == accountId) it else it.copy(isPrimary = false) }
        } else {
            accounts
        }
        if (!persistLocked(normalized, accountId)) return null
        NPLogger.d(
            "NERI-CookieRepo",
            "Saved NetEase account: id=${accountId.take(8)}…, accounts=${normalized.size}, primary=${account.isPrimary}"
        )
        return accountId
    }

    private fun persistLocked(accounts: List<NeteaseAccount>, activeAccountId: String?): Boolean {
        val collection = NeteaseAccountCollection(accounts, activeAccountId)
        if (!writeAccountCollection(collection)) return false
        publishLocked(collection)
        return true
    }

    private fun publishLocked(collection: NeteaseAccountCollection) {
        val bundle = collection.activeAccount?.let { NeteaseAuthBundle(it.cookies, it.savedAt) }
            ?: NeteaseAuthBundle()
        _activeAccountIdFlow.value = collection.activeAccountId
        _cookieFlow.value = bundle.cookies
        _authHealthFlow.value = evaluateNeteaseAuthHealth(bundle)
        _accountsFlow.value = collection.accounts
    }

    private fun currentBundle(): NeteaseAuthBundle {
        val id = _activeAccountIdFlow.value ?: return NeteaseAuthBundle()
        val account = _accountsFlow.value.firstOrNull { it.accountId == id } ?: return NeteaseAuthBundle()
        return NeteaseAuthBundle(account.cookies, account.savedAt)
    }

    private fun loadAccountCollection(): NeteaseAccountCollection {
        val raw = readPrefsString(KEY_NETEASE_ACCOUNTS)
        if (raw.isNotBlank()) {
            val parsed = NeteaseAccountCollection.fromJsonOrNull(raw)
            if (parsed == null) {
                NPLogger.w("NERI-CookieRepo", "Stored NetEase account JSON is corrupted; trying legacy session migration.")
            } else if (parsed.accounts.isEmpty()) {
                return NeteaseAccountCollection()
            } else {
                val restored = restoreNeteaseAccounts(parsed.accounts, parsed.activeAccountId)
                if (restored != null) {
                    if (restored.dropped > 0) {
                        NPLogger.w(
                            "NERI-CookieRepo",
                            "Dropped ${restored.dropped} invalid or duplicate stored NetEase account(s)."
                        )
                    }
                    if (restored.collection != parsed) {
                        writeAccountCollection(restored.collection)
                    }
                    return restored.collection
                }
                NPLogger.w("NERI-CookieRepo", "Stored NetEase accounts contain no valid login; keeping signed out.")
                return NeteaseAccountCollection()
            }
        }

        // 旧版单账号数据迁移：把单个 bundle 包装成唯一的主账号
        val legacyBundle = loadAuthBundle()
        if (!legacyBundle.hasLoginCookies()) return NeteaseAccountCollection()
        val accountId = neteaseAccountId(legacyBundle.cookies) ?: return NeteaseAccountCollection()
        val account = NeteaseAccount(
            accountId = accountId,
            cookies = legacyBundle.cookies,
            savedAt = legacyBundle.savedAt,
            isPrimary = true
        ).normalized(savedAt = legacyBundle.savedAt)
        val collection = NeteaseAccountCollection(listOf(account), accountId)
        // 加密存储不可写时保留旧数据，下次启动再迁移
        writeAccountCollection(collection)
        return collection
    }

    private fun readPrefsString(key: String): String = runCatching {
        encryptedPrefs.getString(key, null).orEmpty()
    }.getOrElse { error ->
        NPLogger.w(
            "NERI-CookieRepo",
            "Failed to read NetEase secure prefs, recovering storage.",
            error
        )
        encryptedPrefs = AccountPreferencesOpener.fallback(context, NETEASE_AUTH_PREFS)
        runCatching { encryptedPrefs.getString(key, null).orEmpty() }
            .onFailure { NPLogger.w("NERI-CookieRepo", "Compatibility storage is unreadable too, NetEase login is lost.", it) }
            .getOrDefault("")
    }

    private fun loadAuthBundle(): NeteaseAuthBundle {
        val raw = readPrefsString(KEY_NETEASE_AUTH_BUNDLE)
        if (raw.isNotBlank()) {
            return NeteaseAuthBundle.fromJson(raw)
        }

        // 仅新建兼容存储允许迁移，旧的空墓碑仍代表退出登录
        val compatibilityPrefs = AccountPreferencesOpener.existing(context, NETEASE_AUTH_PREFS)
        if (compatibilityPrefs != null && !runCatching {
                compatibilityPrefs.getBoolean(AccountPreferencesOpener.LEGACY_MIGRATION_PENDING, false)
            }.getOrDefault(false)
        ) {
            return NeteaseAuthBundle()
        }
        return migrateLegacyCookies() ?: NeteaseAuthBundle()
    }

    // preferencesDataStore 的文件固定在 files/datastore/<name>.preferences_pb，
    // 从没写过旧存储的安装不必在启动时阻塞主线程打开 DataStore
    private fun hasLegacyCookieStore(): Boolean = runCatching {
        File(context.filesDir, "datastore/$LEGACY_COOKIE_STORE_NAME.preferences_pb").exists()
    }.getOrDefault(true)

    private fun loadLegacyCookies(): Map<String, String> {
        if (!hasLegacyCookieStore()) return emptyMap()
        return runCatching {
            val prefs = runBlocking { context.cookieDataStore.data.first() }
            val json = prefs[CookieKeys.NETEASE_COOKIE_JSON] ?: "{}"
            jsonToMap(json)
        }
            // JSON 解析异常的消息可能带出 Cookie 内容，只记类型
            .onFailure { NPLogger.w("NERI-CookieRepo", "Failed to read legacy NetEase cookies, migration skipped: ${it.javaClass.simpleName}") }
            .getOrDefault(emptyMap())
    }

    private fun migrateLegacyCookies(): NeteaseAuthBundle? {
        val legacyCookies = validateAndSanitizeNeteaseCookies(loadLegacyCookies()).sanitizedCookies
        if (legacyCookies.isEmpty()) {
            return null
        }

        val migrated = NeteaseAuthBundle(
            cookies = legacyCookies,
            savedAt = 0L
        ).normalized(savedAt = 0L)
        // 加密存储不可写时保留旧 Cookie，下次启动再迁移
        if (!writeAuthBundle(migrated) || !SecurePreferencesOpener.isPersistent(encryptedPrefs)) {
            return migrated
        }
        runCatching {
            runBlocking {
                context.cookieDataStore.edit { prefs ->
                    prefs.remove(CookieKeys.NETEASE_COOKIE_JSON)
                }
            }
        }
        return migrated
    }

    private fun jsonToMap(json: String): Map<String, String> {
        val obj = JSONObject(json)
        val result = linkedMapOf<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            result[key] = obj.optString(key, "")
        }
        return result
    }

    private fun openEncryptedPrefsWithRecovery(): SharedPreferences = AccountPreferencesOpener.open(
        context = context,
        name = NETEASE_AUTH_PREFS,
        create = { createEncryptedPrefs() },
        delete = { clearEncryptedStorage() },
        report = { event, error -> NPLogger.w("NERI-CookieRepo", "NetEase secure prefs $event", error) }
    )

    @SuppressLint("UseKtx")
    private fun writeAuthBundle(bundle: NeteaseAuthBundle?): Boolean = runCatching {
        if (!isAuthStoragePersistent) {
            NPLogger.w("NERI-CookieRepo", "NetEase auth not written: secure storage is not persistent, clearing=${bundle == null}")
            return false
        }
        // ktx edit 不返回 commit 结果，只有落盘成功才发布新的账号状态
        encryptedPrefs.edit().apply {
            remove(AccountPreferencesOpener.LEGACY_MIGRATION_PENDING)
            if (bundle == null) remove(KEY_NETEASE_AUTH_BUNDLE)
            else putString(KEY_NETEASE_AUTH_BUNDLE, bundle.toJson())
        }.commit().also { committed ->
            if (!committed) NPLogger.w("NERI-CookieRepo", "NetEase auth commit was rejected by storage, clearing=${bundle == null}")
        }
    }.onFailure { error ->
        NPLogger.w("NERI-CookieRepo", "Failed to write NetEase secure prefs", error)
    }.getOrDefault(false)

    @SuppressLint("UseKtx")
    private fun writeAccountCollection(collection: NeteaseAccountCollection): Boolean = runCatching {
        if (!isAuthStoragePersistent) {
            NPLogger.w("NERI-CookieRepo", "NetEase accounts not written: secure storage is not persistent")
            return false
        }
        encryptedPrefs.edit().apply {
            remove(AccountPreferencesOpener.LEGACY_MIGRATION_PENDING)
            // 多账号列表是唯一真相源，旧单账号 key 迁移或清空后不再保留
            remove(KEY_NETEASE_AUTH_BUNDLE)
            if (collection.accounts.isEmpty() && collection.activeAccountId == null) {
                remove(KEY_NETEASE_ACCOUNTS)
            } else {
                putString(KEY_NETEASE_ACCOUNTS, collection.toJson())
            }
        }.commit().also { committed ->
            if (!committed) NPLogger.w("NERI-CookieRepo", "NetEase accounts commit was rejected by storage")
        }
    }.onFailure { error ->
        NPLogger.w("NERI-CookieRepo", "Failed to write NetEase secure prefs", error)
    }.getOrDefault(false)

    private fun clearEncryptedStorage() {
        runCatching {
            context.deleteSharedPreferences(NETEASE_AUTH_PREFS)
        }.onFailure { error ->
            NPLogger.w(
                "NERI-CookieRepo",
                "Failed to delete corrupted NetEase secure prefs file.",
                error
            )
        }
    }

    private fun createEncryptedPrefs(): SharedPreferences {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            context,
            NETEASE_AUTH_PREFS,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }
}
