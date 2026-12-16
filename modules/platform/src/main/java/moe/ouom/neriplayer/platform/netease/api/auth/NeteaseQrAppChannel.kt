package moe.ouom.neriplayer.platform.netease.api.auth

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
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.  If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.platform.netease.api.auth/NeteaseQrAppChannel
 * Created: 2026/12/16
 */

import java.security.SecureRandom

internal const val NETEASE_QR_PC_CLIENT_VERSION = "3.1.17.204416"
internal const val NETEASE_QR_APP_UNIKEY_PATH = "/eapi/login/qrcode/unikey"
internal const val NETEASE_QR_APP_CHECK_PATH = "/eapi/login/qrcode/client/login"
internal const val NETEASE_QR_APP_DEVICE_COOKIE = "deviceId"

/** 客户端接口的二维码类型；网页端用的是 1 */
private const val NETEASE_QR_APP_TYPE = 3
private const val NETEASE_QR_APP_OS_VERSION = "Microsoft-Windows-10-Professional-build-19045-64bit"
private const val NETEASE_QR_APP_DEVICE_ID_LENGTH = 52
private const val HEX_DIGITS = "0123456789ABCDEF"

/**
 * 走客户端接口扫码时自报的设备信息，做法参考 NeteaseCloudMusicApi 的 eapi 请求头。
 *
 * 取码和查状态必须是同一台"设备"，所以一次登录里 [deviceId] 不变；
 * 这些值只用于登录请求，不能混进最后保存的账号 Cookie，否则会盖掉应用自己的 os / appver
 */
internal class NeteaseQrAppDevice(val deviceId: String = randomDeviceId()) {

    /** 随请求一起发出去的 Cookie */
    fun cookies(): Map<String, String> = buildMap {
        put("os", "pc")
        put("appver", NETEASE_QR_PC_CLIENT_VERSION)
        put("osver", NETEASE_QR_APP_OS_VERSION)
        put("channel", "netease")
        put(NETEASE_QR_APP_DEVICE_COOKIE, deviceId)
        put("versioncode", "140")
        put("resolution", "1920x1080")
    }

    fun unikeyParams(nowMs: Long): Map<String, Any> = buildMap {
        put("type", NETEASE_QR_APP_TYPE)
        put("header", header(nowMs))
    }

    fun checkParams(key: String, nowMs: Long): Map<String, Any> = buildMap {
        put("key", key)
        put("type", NETEASE_QR_APP_TYPE)
        put("header", header(nowMs))
    }

    /** 登录成功后从结果里去掉上面那些设备 Cookie */
    fun withoutDeviceCookies(cookies: Map<String, String>): Map<String, String> {
        val deviceCookieNames = cookies().keys
        return cookies.filterKeys { it !in deviceCookieNames }
    }

    private fun header(nowMs: Long): Map<String, Any> = buildMap {
        putAll(cookies())
        put("mobilename", "")
        put("buildver", (nowMs / 1_000L).toString())
        put("__csrf", "")
        put("requestId", "${nowMs}_${(nowMs % 1_000L).toString().padStart(4, '0')}")
    }

    private companion object {
        fun randomDeviceId(): String {
            val random = SecureRandom()
            return buildString(NETEASE_QR_APP_DEVICE_ID_LENGTH) {
                repeat(NETEASE_QR_APP_DEVICE_ID_LENGTH) { append(HEX_DIGITS[random.nextInt(HEX_DIGITS.length)]) }
            }
        }
    }
}

/** 客户端接口的二维码内容，手机网易云扫到它会弹出登录确认 */
internal fun buildNeteaseQrAppLoginUrl(key: String): String = "${NETEASE_QR_ORIGIN}login?codekey=$key"
