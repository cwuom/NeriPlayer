package moe.ouom.neriplayer.activity.auth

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
 * File: moe.ouom.neriplayer.activity.auth/NeteaseQrLoginPolling
 * Created: 2026/12/16
 */

import moe.ouom.neriplayer.data.model.netease.auth.NeteaseQrLoginChannel
import moe.ouom.neriplayer.data.model.netease.auth.NeteaseQrLoginCheckResult
import moe.ouom.neriplayer.data.model.netease.auth.NeteaseQrLoginSession
import org.json.JSONException
import org.json.JSONObject

private const val QR_CODE_EXPIRED = 800
private const val QR_CODE_WAITING = 801
private const val QR_CODE_SCANNED = 802
private const val QR_CODE_CONFIRMED = 803
private const val QR_CREDENTIAL_COOKIE = "MUSIC_U"

/**
 * 网易云风控拒绝这次登录时返回的状态码，见 YesPlayMusic#2493 的记录：
 * -462 要求完成验证，8821 要求换一种登录方式，-460 / 8810 是同一类拦截。
 * 这类结果重试同一张码没有用
 */
private val QR_REJECTED_CODES = setOf(-462, -460, 8810, 8821)

/** 轮询出错后的重试间隔逐次加长，到这个值封顶 */
private const val QR_RETRY_MAX_DELAY_MS = 5_000L
private const val QR_RETRY_STEP_MS = 1_000L

/** 恢复的二维码超过这个时间就不再接着用，直接换新的 */
internal const val NETEASE_QR_SAVED_SESSION_MAX_AGE_MS = 10 * 60 * 1_000L

/** 一次轮询的结论，界面照着它走下一步 */
internal sealed interface NeteaseQrPollOutcome {
    data object Waiting : NeteaseQrPollOutcome
    data object Scanned : NeteaseQrPollOutcome
    data class Confirmed(val cookies: Map<String, String>) : NeteaseQrPollOutcome

    /** 服务端已确认登录，但这一次没带回登录凭据 */
    data object ConfirmedWithoutCredential : NeteaseQrPollOutcome
    data object Expired : NeteaseQrPollOutcome

    /** 服务端明确拒绝了这张码对应的登录方式，只能换一种方式重新来 */
    data class Rejected(val message: String) : NeteaseQrPollOutcome

    /** 请求失败或没见过的状态码：多半是网络抖动，先当作可重试 */
    data class Glitch(val message: String) : NeteaseQrPollOutcome
}

internal fun classifyNeteaseQrCheck(result: NeteaseQrLoginCheckResult): NeteaseQrPollOutcome = when (result.code) {
    QR_CODE_WAITING -> NeteaseQrPollOutcome.Waiting
    QR_CODE_SCANNED -> NeteaseQrPollOutcome.Scanned
    QR_CODE_EXPIRED -> NeteaseQrPollOutcome.Expired
    QR_CODE_CONFIRMED ->
        if (result.cookies[QR_CREDENTIAL_COOKIE].isNullOrBlank()) {
            NeteaseQrPollOutcome.ConfirmedWithoutCredential
        } else {
            NeteaseQrPollOutcome.Confirmed(result.cookies)
        }
    in QR_REJECTED_CODES -> NeteaseQrPollOutcome.Rejected(result.readableMessage())
    else -> NeteaseQrPollOutcome.Glitch(result.readableMessage())
}

private fun NeteaseQrLoginCheckResult.readableMessage(): String = message.ifBlank { "code=$code" }

/**
 * 扫码登录的容错额度。
 *
 * 用户扫码、确认都发生在另一台设备或另一个应用里，这期间一次请求失败就让二维码作废，
 * 等于让用户白扫一次。所以轮询出错时先留着这张码重试，连续失败到上限才放弃；
 * 二维码过期也先自动换几次新的，换到上限再让用户手动刷新，免得页面放着不管一直打接口。
 */
internal class NeteaseQrPollTolerance(
    private val maxConsecutiveGlitches: Int = 8,
    private val maxAutoRefreshes: Int = 3
) {
    private var consecutiveGlitches = 0
    private var autoRefreshes = 0
    private val rejectedChannels = mutableSetOf<NeteaseQrLoginChannel>()

    fun onHealthyPoll() {
        consecutiveGlitches = 0
    }

    /** 下次重试前该等多久；连续失败超过上限时返回 null */
    fun nextRetryDelayMs(): Long? {
        consecutiveGlitches += 1
        if (consecutiveGlitches > maxConsecutiveGlitches) return null
        return (consecutiveGlitches * QR_RETRY_STEP_MS).coerceAtMost(QR_RETRY_MAX_DELAY_MS)
    }

    /** 二维码过期时是否还能自动换一张 */
    fun tryAutoRefresh(): Boolean {
        if (autoRefreshes >= maxAutoRefreshes) return false
        autoRefreshes += 1
        consecutiveGlitches = 0
        return true
    }

    /**
     * [rejected] 这套接口被服务端拒绝后该换哪一套；两套都被拒过就返回 null，
     * 这时只能让用户改用别的登录方式
     */
    fun channelAfterRejection(rejected: NeteaseQrLoginChannel): NeteaseQrLoginChannel? {
        rejectedChannels += rejected
        consecutiveGlitches = 0
        return rejected.other().takeIf { it !in rejectedChannels }
    }

    /** 被服务端拒过的接口；自动换码时不能再退回到它们上面 */
    fun rejectedChannels(): Set<NeteaseQrLoginChannel> = rejectedChannels.toSet()

    /** 用户手动刷新或换了登录方式回来，额度重新算 */
    fun reset() {
        consecutiveGlitches = 0
        autoRefreshes = 0
        rejectedChannels.clear()
    }
}

/**
 * 页面被系统回收重建时要接着用的二维码：会话本身、取码时本端放进请求里的 Cookie、生成时间。
 * 服务端下发的 Cookie 不在其中：它们各有自己的域名和有效期，存成"名字 = 值"再放回去就对不上了
 */
internal data class NeteaseQrSavedSession(
    val session: NeteaseQrLoginSession,
    val cookies: Map<String, String>,
    val createdAtMs: Long
)

internal fun encodeNeteaseQrSavedSession(saved: NeteaseQrSavedSession): String = JSONObject().apply {
    put("key", saved.session.key)
    put("chainId", saved.session.chainId)
    put("ydDeviceToken", saved.session.ydDeviceToken)
    put("qrContent", saved.session.qrContent)
    put("channel", saved.session.channel.name)
    put("createdAtMs", saved.createdAtMs)
    put(
        "cookies",
        JSONObject().apply {
            // 登录凭据只走登录结果，不进页面状态
            saved.cookies.forEach { (name, value) -> if (name != QR_CREDENTIAL_COOKIE) put(name, value) }
        }
    )
}.toString()

/** 解不出来、缺字段或者放得太久都返回 null，调用方重新生成二维码 */
internal fun decodeNeteaseQrSavedSession(raw: String?, nowMs: Long): NeteaseQrSavedSession? {
    if (raw.isNullOrBlank()) return null
    val json = try {
        JSONObject(raw)
    } catch (_: JSONException) {
        return null
    }
    val key = json.optString("key")
    val qrContent = json.optString("qrContent")
    val createdAtMs = json.optLong("createdAtMs", 0L)
    val age = nowMs - createdAtMs
    if (key.isBlank() || qrContent.isBlank() || age < 0L || age > NETEASE_QR_SAVED_SESSION_MAX_AGE_MS) return null
    val cookieJson = json.optJSONObject("cookies") ?: JSONObject()
    val cookies = LinkedHashMap<String, String>()
    cookieJson.keys().forEach { name -> cookies[name] = cookieJson.optString(name) }
    return NeteaseQrSavedSession(
        session = NeteaseQrLoginSession(
            key = key,
            chainId = json.optString("chainId"),
            ydDeviceToken = json.optString("ydDeviceToken"),
            seedCookieKeys = cookies.keys,
            qrContent = qrContent,
            channel = NeteaseQrLoginChannel.entries.firstOrNull { it.name == json.optString("channel") }
                ?: NeteaseQrLoginChannel.WEB
        ),
        cookies = cookies,
        createdAtMs = createdAtMs
    )
}
