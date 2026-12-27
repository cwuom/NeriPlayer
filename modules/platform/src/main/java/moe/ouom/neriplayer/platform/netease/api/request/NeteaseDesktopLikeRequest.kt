package moe.ouom.neriplayer.platform.netease.api.request

import java.nio.charset.StandardCharsets
import moe.ouom.neriplayer.platform.netease.api.crypto.NeteaseCrypto
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONObject

private const val NETEASE_DESKTOP_LIKE_URL = "https://interface.music.163.com/eapi/radio/like"
private const val NETEASE_DESKTOP_LIKE_REFERER = "https://music.163.com"

/** 喜欢一首已经喜欢过的歌曲，和成功一样看待；取消喜欢时含义不明，不能这样算 */
internal const val NETEASE_SONG_ALREADY_LIKED_CODE = 502

/** 不接受这次的客户端身份或接口本身，和歌曲、登录、限流都无关。400 是歌曲已下架，换接口也没用 */
private val DESKTOP_LIKE_REFUSED_CODES = setOf(404, -460, -461, -462, 524)

/** 接口在处理之前就拒绝了，喜欢还没写进去。其他 HTTP 错误说不准，不能再发一次 */
private val DESKTOP_LIKE_REFUSED_HTTP_CODES = setOf(400, 403, 404)

/**
 * 以桌面客户端的身份喜欢或取消喜欢一首歌。
 *
 * 网页端的红心接口对一部分歌曲固定回 524“当前环境异常，已取消喜欢”，与登录和网络无关；
 * 桌面端接口不受影响，做法参照 missuo/kumone 的 MusicClient.eapi。系统、版本和设备号在 Cookie
 * 与加密正文里必须是同一份；设备号和听歌打卡用同一个，重启后不变，账号里也不会多出一台陌生设备。
 */
internal fun buildNeteaseDesktopLikeRequest(
    identity: NeteaseScrobbleIdentity,
    params: Map<String, Any>,
    nowMs: Long
): Request {
    // 没开听歌打卡的人没有同意过上报设备名，这里不带
    val header = buildNeteaseDeviceNameHeader(identity, nowMs, requestSuffix = (nowMs % 1_000L).toInt()) + ("mobilename" to "")
    val payload = params.mapValues { it.value.toString() } + mapOf("header" to header, "e_r" to false)
    val url = NETEASE_DESKTOP_LIKE_URL.toHttpUrl()
    val form = FormBody.Builder(StandardCharsets.UTF_8).apply {
        NeteaseCrypto.eApiEncrypt(url.encodedPath, payload).forEach { (name, value) -> add(name, value) }
    }.build()
    return Request.Builder()
        .url(url)
        .header("User-Agent", NETEASE_CLIENT_LOG_USER_AGENT)
        .header("Referer", NETEASE_DESKTOP_LIKE_REFERER)
        .header("Cookie", neteaseEapiCookieHeader(header))
        .post(form)
        .build()
}

/**
 * 桌面端明确没有接受，可以再用网页端接口试一次。
 * 已经喜欢过（502）的和看不懂的回应都不能再试：歌曲可能已经写进去了，网页端拒绝时会把它一起取消。
 */
internal fun isNeteaseDesktopLikeRefused(response: String): Boolean =
    likeAnswerCode(response) in DESKTOP_LIKE_REFUSED_CODES

internal fun isNeteaseDesktopLikeRefused(httpCode: Int): Boolean = httpCode in DESKTOP_LIKE_REFUSED_HTTP_CODES

/** 网易云给了明确的答复，不管接受还是拒绝 */
internal fun isNeteaseLikeAnswered(response: String): Boolean = likeAnswerCode(response) != 0

private fun likeAnswerCode(response: String): Int =
    runCatching { JSONObject(response).optInt("code") }.getOrDefault(0)
