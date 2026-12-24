package moe.ouom.neriplayer.kmp.server

import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicException
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicFailureKind
import org.json.JSONException

/** 共用的服务器代码抛自己的异常，换成界面认得的。它的文字里没有地址和密码，可以进日志 */
internal suspend inline fun <T> asking(block: suspend () -> T): T = try {
    block()
} catch (error: SubsonicException) {
    throw NeriException(error.kind.shown, "music server: ${error.kind}, code=${error.code}, status=${error.httpStatus}", error)
} catch (error: JSONException) {
    // 消息里会带上响应的正文，不留
    throw NeriException(ErrorKind.BAD_RESPONSE, "music server: unexpected fields")
}

private val SubsonicFailureKind.shown: ErrorKind
    get() = when (this) {
        SubsonicFailureKind.AUTHENTICATION -> ErrorKind.BAD_CREDENTIALS
        SubsonicFailureKind.FORBIDDEN -> ErrorKind.FORBIDDEN
        SubsonicFailureKind.NOT_FOUND -> ErrorKind.NOT_FOUND
        SubsonicFailureKind.RATE_LIMITED -> ErrorKind.RATE_LIMITED
        SubsonicFailureKind.SERVER -> ErrorKind.SERVER_DOWN
        SubsonicFailureKind.NETWORK -> ErrorKind.OFFLINE
        SubsonicFailureKind.TIMEOUT -> ErrorKind.TIMEOUT
        SubsonicFailureKind.TLS -> ErrorKind.INSECURE
        SubsonicFailureKind.UNSUPPORTED -> ErrorKind.UNSUPPORTED
        SubsonicFailureKind.INVALID_RESPONSE -> ErrorKind.BAD_RESPONSE
        SubsonicFailureKind.ACCOUNT_UNAVAILABLE, SubsonicFailureKind.CONFIG_CHANGED -> ErrorKind.LOGIN_REQUIRED
        SubsonicFailureKind.TOO_MANY_SONGS -> ErrorKind.TOO_MANY_SONGS
    }
