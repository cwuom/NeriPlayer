package moe.ouom.neriplayer.platform.playlistimport.source

import java.security.MessageDigest

/** 酷狗公开接口的签名盐，安卓端与网页端各一个 */
internal enum class KugouSignPlatform(val salt: String) {
    ANDROID("OIlwieks28dk2k092lksi2UIkp"),
    WEB("NVPh5oo715z5DIWAeQlhMDsWXXQV4hwt")
}

/**
 * 酷狗签名：参数按「k=v」整体排序后直接拼接，前后各加一遍盐再取 MD5。
 * POST 的请求体跟在参数后面一起签。
 */
internal fun signKugouParams(
    params: String,
    platform: KugouSignPlatform = KugouSignPlatform.ANDROID,
    body: String = ""
): String {
    val joined = params.split('&').sorted().joinToString("")
    return md5Hex(platform.salt + joined + body + platform.salt)
}

internal fun signedKugouUrl(
    endpoint: String,
    params: String,
    platform: KugouSignPlatform = KugouSignPlatform.ANDROID,
    body: String = ""
): String = "$endpoint?$params&signature=${signKugouParams(params, platform, body)}"

private fun md5Hex(text: String): String {
    return MessageDigest.getInstance("MD5")
        .digest(text.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
}
