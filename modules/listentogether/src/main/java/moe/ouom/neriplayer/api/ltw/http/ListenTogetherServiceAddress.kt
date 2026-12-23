package moe.ouom.neriplayer.api.ltw.http

const val DEFAULT_LISTEN_TOGETHER_BASE_URL = "https://neriplayer.hancat.work/"

/** 设置文件损坏后不知道原来用哪个服务器，要用户确认过才能连默认服务器 */
const val LISTEN_TOGETHER_SERVER_UNCONFIRMED_REASON = "server_address_unconfirmed"

fun configuredListenTogetherBaseUrlOrNull(value: String?): String? =
    value?.trim()?.takeIf(String::isNotBlank)?.normalizedHttpBaseUrlOrNull()

fun isDefaultListenTogetherBaseUrl(value: String?): Boolean =
    configuredListenTogetherBaseUrlOrNull(value) == DEFAULT_LISTEN_TOGETHER_BASE_URL.normalizeBaseUrl()
