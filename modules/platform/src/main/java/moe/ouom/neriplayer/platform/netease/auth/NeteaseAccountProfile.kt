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
 * along with this software.  If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.platform.netease.auth/NeteaseAccountProfile
 */

import org.json.JSONObject

/** 网易云账号资料响应里解析出的有效字段 */
data class NeteaseAccountProfile(
    val userId: Long,
    val nickname: String?,
    val avatarUrl: String?
)

/** 过滤空白和字面量 "null"，避免把接口的空字段当昵称或头像保存 */
fun sanitizeAccountNickname(raw: String): String? =
    raw.trim().takeUnless { it.isEmpty() || it == "null" }

/** 头像地址只接受 http/https，协议相对地址补全为 https，明文 http 升级为 https */
fun normalizeAccountAvatarUrl(raw: String): String? {
    val url = raw.trim()
    return when {
        url.isEmpty() || url == "null" -> null
        url.startsWith("//") -> "https:$url"
        url.startsWith("http://") -> "https://${url.removePrefix("http://")}"
        url.startsWith("https://") -> url
        else -> null
    }
}

/** 解析网易云 `getCurrentUserAccount` 响应；字段不完整或业务码非 200 时返回 null */
fun parseNeteaseAccountProfileJson(raw: String): NeteaseAccountProfile? {
    val root = runCatching { JSONObject(raw) }.getOrNull() ?: return null
    if (root.optInt("code", -1) != 200) return null
    val profile = root.optJSONObject("profile") ?: return null
    val userId = profile.optLong("userId", 0L)
    if (userId <= 0L) return null
    val nickname = sanitizeAccountNickname(profile.optString("nickname"))
    val avatarUrl = normalizeAccountAvatarUrl(profile.optString("avatarUrl"))
    if (nickname == null && avatarUrl == null) return null
    return NeteaseAccountProfile(userId = userId, nickname = nickname, avatarUrl = avatarUrl)
}
