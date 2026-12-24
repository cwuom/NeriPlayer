package moe.ouom.neriplayer.ui.i18n

import android.content.res.Resources
import androidx.annotation.StringRes
import java.io.EOFException
import java.io.FileNotFoundException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.UnknownHostException
import java.util.Locale
import javax.net.ssl.SSLException
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseApiException
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseRiskControlException
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseThrottledException
import moe.ouom.neriplayer.platform.netease.playlist.NETEASE_COMPARE_FAILED_MESSAGE
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicException
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicFailureKind
import moe.ouom.neriplayer.platform.youtube.api.client.YouTubeMusicNoticeException

/** 异常外面往往套了几层，真正的网络原因在里面 */
private const val MAX_CAUSE_DEPTH = 6

/**
 * 失败原因写成用户看得懂的一句话
 *
 * 认得的原因用应用自己的文案，跟着界面语言走；认不得的才显示原始信息，都没有时给一句“未知错误”
 */
internal fun failureReason(error: Throwable): UiText {
    val causes = generateSequence(error) { it.cause }.take(MAX_CAUSE_DEPTH)
    return causes.firstNotNullOfOrNull(::platformReason)
        ?: causes.firstNotNullOfOrNull(::systemReason)?.let { UiText.Resource(it) }
        ?: error.message?.takeIf(::readableInAppLanguage)?.let(UiText::Literal)
        ?: UiText.Resource(AppR.string.failure_unknown)
}

// 内部异常的说明写的是中文，界面是别的语言时用通用说法，不把看不懂的文字摆出来
private fun readableInAppLanguage(message: String): Boolean = message.isNotBlank() &&
    (Locale.getDefault().language == Locale.CHINESE.language || message.none(Char::isIdeographic))

private fun Char.isIdeographic(): Boolean = Character.isIdeographic(code)

internal fun Resources.describeFailure(error: Throwable): String = failureReason(error).resolve(this)

/** 同步结果里只有这一句是应用自己写的，其余是网易云返回的原话 */
internal fun Resources.neteaseSyncMessage(message: String): String =
    if (message == NETEASE_COMPARE_FAILED_MESSAGE) getString(CoreCommonR.string.local_playlist_sync_netease_compare_failed)
    else message

private fun platformReason(error: Throwable): UiText? = when (error) {
    is SubsonicException -> UiText.Resource(serverReason(error.kind))
    is NeteaseRiskControlException -> UiText.Resource(CoreCommonR.string.error_netease_risk_control, listOf(error.code))
    is NeteaseThrottledException -> UiText.Resource(CoreCommonR.string.error_netease_throttled, listOf(error.code))
    is NeteaseApiException -> UiText.Resource(CoreCommonR.string.error_netease_api_code, listOf(error.code))
    is YouTubeMusicNoticeException -> UiText.Literal(error.notice.text)
    else -> null
}

@StringRes
private fun serverReason(kind: SubsonicFailureKind): Int = when (kind) {
    SubsonicFailureKind.AUTHENTICATION -> AppR.string.server_failure_authentication
    SubsonicFailureKind.FORBIDDEN -> AppR.string.server_failure_forbidden
    SubsonicFailureKind.NOT_FOUND -> AppR.string.server_failure_not_found
    SubsonicFailureKind.RATE_LIMITED -> AppR.string.server_failure_rate_limited
    SubsonicFailureKind.SERVER -> AppR.string.server_failure_unavailable
    SubsonicFailureKind.NETWORK -> AppR.string.failure_connect
    SubsonicFailureKind.TIMEOUT -> AppR.string.failure_timeout
    SubsonicFailureKind.TLS -> AppR.string.failure_secure_connection
    SubsonicFailureKind.UNSUPPORTED -> AppR.string.server_failure_unsupported
    SubsonicFailureKind.INVALID_RESPONSE -> AppR.string.server_failure_invalid_response
    SubsonicFailureKind.ACCOUNT_UNAVAILABLE -> AppR.string.server_failure_account
    SubsonicFailureKind.CONFIG_CHANGED -> AppR.string.server_failure_changed
    SubsonicFailureKind.TOO_MANY_SONGS -> CoreCommonR.string.server_share_too_many
}

@StringRes
private fun systemReason(error: Throwable): Int? = networkReason(error) ?: when (error) {
    is FileNotFoundException -> AppR.string.failure_file_missing
    is SecurityException -> AppR.string.failure_permission
    else -> null
}

// SocketTimeoutException 是 InterruptedIOException 的子类，ConnectException 是 SocketException 的子类，先判断具体的
@StringRes
private fun networkReason(error: Throwable): Int? = when (error) {
    is UnknownHostException -> AppR.string.failure_unknown_host
    is InterruptedIOException -> AppR.string.failure_timeout
    is SSLException -> AppR.string.failure_secure_connection
    is ConnectException, is NoRouteToHostException -> AppR.string.failure_connect
    is SocketException, is EOFException -> AppR.string.failure_connection_lost
    else -> null
}
