package moe.ouom.neriplayer.platform.netease.api.client

import java.io.IOException

/** 业务码不是 200 时抛出，避免把风控、限流当成“没有结果” */
open class NeteaseApiException(
    val code: Int,
    val serverMessage: String?
) : IOException(
    "NetEase API returned code=$code" + serverMessage?.takeIf(String::isNotBlank)?.let { ": $it" }.orEmpty()
)

/** 网关按出口 IP 信誉拦截（典型是 -462）；官方验证页只能在网易云客户端内完成，只能换网络 */
class NeteaseRiskControlException(
    code: Int,
    serverMessage: String?
) : NeteaseApiException(code, serverMessage)

/** 官方客户端交给验证码/限流处理的业务码，短时间内重试只会延长限制 */
class NeteaseThrottledException(
    code: Int,
    serverMessage: String?
) : NeteaseApiException(code, serverMessage)
