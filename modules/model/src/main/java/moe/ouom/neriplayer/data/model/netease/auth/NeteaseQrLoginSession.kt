package moe.ouom.neriplayer.data.model.netease.auth

/** 二维码是按哪一套接口生成的：网页端要先拿到易盾设备令牌，客户端接口不需要 */
enum class NeteaseQrLoginChannel {
    WEB,
    APP;

    fun other(): NeteaseQrLoginChannel = if (this == WEB) APP else WEB
}

data class NeteaseQrLoginSession(
    val key: String,
    val chainId: String,
    val ydDeviceToken: String,
    val seedCookieKeys: Set<String>,
    val qrContent: String,
    val channel: NeteaseQrLoginChannel = NeteaseQrLoginChannel.WEB
)
