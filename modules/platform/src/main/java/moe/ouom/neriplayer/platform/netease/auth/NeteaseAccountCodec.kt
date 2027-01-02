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
 * File: moe.ouom.neriplayer.platform.netease.auth/NeteaseAccountCodec
 */

import moe.ouom.neriplayer.data.model.netease.auth.NeteaseAccount
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * 多账号集合的持久化形态。
 *
 * [activeAccountId] 是当前正在使用的账号；为 null 表示没有账号或尚未登录。
 */
internal data class NeteaseAccountCollection(
    val accounts: List<NeteaseAccount> = emptyList(),
    val activeAccountId: String? = null
) {
    val activeAccount: NeteaseAccount?
        get() = accounts.firstOrNull { it.accountId == activeAccountId }

    val primaryAccount: NeteaseAccount?
        get() = accounts.firstOrNull { it.isPrimary } ?: accounts.firstOrNull()

    companion object
}

/** 由登录凭证 `MUSIC_U` 派生账号稳定标识；没有登录凭证时返回 null */
internal fun neteaseAccountId(cookies: Map<String, String>): String? =
    cookies["MUSIC_U"]
        ?.takeIf { it.isNotBlank() }
        ?.let { value ->
            MessageDigest.getInstance("SHA-256")
                .digest(value.toByteArray(Charsets.UTF_8))
                .joinToString(separator = "") { byte -> "%02x".format(byte) }
        }

/**
 * 把备份里的账号整理成可保存的集合：重新校验 Cookie、按账号标识去重并保证只有一个主账号。
 * 没有任何可用账号时返回 null。
 */
internal fun restoredNeteaseAccountCollection(
    accounts: List<NeteaseAccount>,
    activeAccountId: String?
): NeteaseAccountCollection? {
    val restored = linkedMapOf<String, NeteaseAccount>()
    accounts.forEach { account ->
        val validation = validateAndSanitizeNeteaseCookies(account.cookies)
        if (!validation.isAccepted) return@forEach
        val accountId = neteaseAccountId(validation.sanitizedCookies) ?: return@forEach
        if (accountId in restored) return@forEach
        val savedAt = account.savedAt.takeIf { it > 0L } ?: System.currentTimeMillis()
        restored[accountId] = account.copy(
            accountId = accountId,
            cookies = validation.sanitizedCookies,
            savedAt = savedAt
        ).normalized(savedAt = savedAt)
    }
    if (restored.isEmpty()) return null
    val primaryId = restored.values.firstOrNull { it.isPrimary }?.accountId
        ?: restored.values.first().accountId
    val normalized = restored.values.map { account ->
        account.copy(isPrimary = account.accountId == primaryId)
    }
    val resolvedActiveId = activeAccountId?.takeIf { it in restored } ?: primaryId
    return NeteaseAccountCollection(normalized, resolvedActiveId)
}

internal fun NeteaseAccountCollection.toJson(): String {
    val root = JSONObject()
    root.put("version", 1)
    root.put(
        "accounts",
        JSONArray().apply {
            accounts.forEach { account -> put(account.toJsonObject()) }
        }
    )
    if (activeAccountId != null) root.put("activeAccountId", activeAccountId)
    return root.toString()
}

internal fun NeteaseAccountCollection.Companion.fromJson(json: String): NeteaseAccountCollection {
    return runCatching {
        val root = JSONObject(json)
        val accountsJson = root.optJSONArray("accounts") ?: JSONArray()
        val accounts = ArrayList<NeteaseAccount>(accountsJson.length())
        for (index in 0 until accountsJson.length()) {
            accountsJson.optJSONObject(index)?.let { accountJson ->
                accountJson.toAccount()?.let(accounts::add)
            }
        }
        NeteaseAccountCollection(
            accounts = accounts,
            activeAccountId = root.optString("activeAccountId").takeIf { it.isNotBlank() }
        )
    }.getOrDefault(NeteaseAccountCollection())
}

private fun NeteaseAccount.toJsonObject(): JSONObject = JSONObject().apply {
    put("accountId", accountId)
    if (userId != null) put("userId", userId)
    if (nickname != null) put("nickname", nickname)
    if (avatarUrl != null) put("avatarUrl", avatarUrl)
    put(
        "cookies",
        JSONObject().apply {
            cookies.forEach { (key, value) -> put(key, value) }
        }
    )
    put("savedAt", savedAt)
    put("isPrimary", isPrimary)
}

private fun JSONObject.toAccount(): NeteaseAccount? {
    val accountId = optString("accountId").takeIf { it.isNotBlank() } ?: return null
    val cookiesJson = optJSONObject("cookies") ?: JSONObject()
    val cookies = linkedMapOf<String, String>()
    val keys = cookiesJson.keys()
    while (keys.hasNext()) {
        val key = keys.next()
        cookies[key] = cookiesJson.optString(key, "")
    }
    return NeteaseAccount(
        accountId = accountId,
        userId = optLong("userId").takeIf { it > 0L },
        nickname = optString("nickname").takeIf { it.isNotBlank() },
        avatarUrl = optString("avatarUrl").takeIf { it.isNotBlank() },
        cookies = cookies,
        savedAt = optLong("savedAt", 0L),
        isPrimary = optBoolean("isPrimary", false)
    ).normalized(savedAt = optLong("savedAt", 0L))
}
