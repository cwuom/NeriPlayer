package moe.ouom.neriplayer.activity

import android.content.Context
import moe.ouom.neriplayer.api.ltw.http.LISTEN_TOGETHER_SERVER_UNCONFIRMED_REASON
import moe.ouom.neriplayer.api.ltw.reconnect.LISTEN_TOGETHER_RECONNECT_EXHAUSTED_REASON
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.R as AppR

internal fun Context.shouldOfferListenTogetherLeaveAction(message: String): Boolean {
    return message == getString(CoreCommonR.string.listen_together_error_controller_offline) ||
            message == getString(CoreCommonR.string.listen_together_error_unauthorized) ||
            message == getString(CoreCommonR.string.listen_together_error_room_not_found) ||
            message == getString(CoreCommonR.string.listen_together_notice_room_closed) ||
            message == getString(CoreCommonR.string.listen_together_error_reconnecting) ||
            message == getString(CoreCommonR.string.listen_together_error_rejoining)
}

/** 把服务端通知码和常见错误文本换成本地化提示，无法识别时原样返回去掉首尾空白的文本 */
internal fun Context.listenTogetherDisplayMessage(message: String): String {
    val normalized = message.trim()
    val lowered = normalized.lowercase()
    return when {
        message.startsWith("controller_offline:") -> {
            val minutes = message.substringAfter(':')
                .toLongOrNull()
                ?.coerceAtLeast(0L)
                ?.coerceAtMost(Int.MAX_VALUE.toLong())
                ?.toInt()
                ?: 10
            resources.getQuantityString(
                AppR.plurals.listen_together_notice_controller_offline,
                minutes,
                minutes
            )
        }

        message.startsWith("member_joined:") ->
            getString(CoreCommonR.string.listen_together_notice_member_joined, message.substringAfter(':'))

        message.startsWith("member_left:") ->
            getString(CoreCommonR.string.listen_together_notice_member_left, message.substringAfter(':'))

        normalized == "controller_reconnected" ->
            getString(CoreCommonR.string.listen_together_notice_controller_reconnected)

        normalized == LISTEN_TOGETHER_RECONNECT_EXHAUSTED_REASON ->
            getString(CoreCommonR.string.listen_together_error_reconnect_exhausted)

        normalized == LISTEN_TOGETHER_SERVER_UNCONFIRMED_REASON ->
            getString(CoreCommonR.string.listen_together_error_server_unconfirmed)

        normalized.equals("controller_left", ignoreCase = true) ->
            getString(CoreCommonR.string.listen_together_notice_controller_left)

        normalized == "controller_timeout" ||
                normalized == "room_closed" ||
                "room closed" in lowered ->
            getString(CoreCommonR.string.listen_together_notice_room_closed)

        "unauthorized" in lowered ||
                "http=401" in lowered ||
                "(401)" in lowered ->
            getString(CoreCommonR.string.listen_together_error_unauthorized)

        "room not initialized" in lowered ||
                "not found in do" in lowered ->
            getString(CoreCommonR.string.listen_together_error_room_not_found)

        "controller offline" in lowered ->
            getString(CoreCommonR.string.listen_together_error_controller_offline)

        "member control disabled" in lowered ->
            getString(CoreCommonR.string.listen_together_error_member_control_disabled)

        normalized == getString(CoreCommonR.string.listen_together_error_reconnecting) ||
                ("listen together" in lowered && "reconnect" in lowered) ->
            getString(CoreCommonR.string.listen_together_error_reconnecting)

        normalized == getString(CoreCommonR.string.listen_together_error_rejoining) ||
                ("rejoin" in lowered && "room" in lowered) ->
            getString(CoreCommonR.string.listen_together_error_rejoining)

        else -> normalized
    }
}
