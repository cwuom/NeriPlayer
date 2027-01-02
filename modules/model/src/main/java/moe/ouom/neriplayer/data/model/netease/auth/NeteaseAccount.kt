package moe.ouom.neriplayer.data.model.netease.auth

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
 * File: moe.ouom.neriplayer.data.model.netease.auth/NeteaseAccount
 */

/**
 * 一个已登录的网易云账号。
 *
 * [accountId] 是持久化与切换使用的稳定标识，由登录凭证 `MUSIC_U` 派生；
 * 同一个账号用同一条 `MUSIC_U` 再次登录时按更新处理，不会重复添加。
 * [userId] 与 [nickname] 在保存 Cookie 后异步从账号接口回填，可能暂时为 null。
 */
data class NeteaseAccount(
    val accountId: String,
    val userId: Long? = null,
    val nickname: String? = null,
    val avatarUrl: String? = null,
    val cookies: Map<String, String> = emptyMap(),
    val savedAt: Long = 0L,
    val isPrimary: Boolean = false
) {
    fun hasLoginCookies(): Boolean = cookies.any { (key, value) ->
        key in NETEASE_LOGIN_COOKIE_KEYS && !value.isNullOrBlank()
    }

    /** 界面显示用名字，昵称没拉到时退回账号编号 */
    fun displayName(): String = nickname
        ?.trim()
        ?.takeIf { it.isNotEmpty() && it != "null" }
        ?: userId
            ?.takeIf { it > 0L }
            ?.let { "网易云账号 $it" }
        ?: "网易云账号"

    fun normalized(savedAt: Long = this.savedAt): NeteaseAccount = copy(
        cookies = LinkedHashMap(cookies.filterKeys { it.isNotBlank() }),
        savedAt = savedAt
    )

    companion object
}
