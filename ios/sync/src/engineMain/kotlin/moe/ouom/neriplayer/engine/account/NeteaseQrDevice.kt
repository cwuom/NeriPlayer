package moe.ouom.neriplayer.engine.account

import moe.ouom.neriplayer.platform.netease.api.auth.NETEASE_QR_APP_CHECK_PATH
import moe.ouom.neriplayer.platform.netease.api.auth.NETEASE_QR_APP_UNIKEY_PATH
import moe.ouom.neriplayer.platform.netease.api.auth.NETEASE_QR_PC_CLIENT_VERSION
import moe.ouom.neriplayer.platform.netease.api.auth.NeteaseQrAppDevice
import moe.ouom.neriplayer.platform.netease.api.auth.buildNeteaseQrAppLoginUrl
import org.json.JSONObject

/** 网易云扫码时自报的设备。取码和查状态必须是同一台，所以一张码用一个 */
class NeteaseQrDevice {
    private val device = NeteaseQrAppDevice()

    val cookies: Map<String, String> = device.cookies()

    fun createBody(nowMs: Long): String = JSONObject(device.unikeyParams(nowMs)).toString()
    fun checkBody(key: String, nowMs: Long): String = JSONObject(device.checkParams(key, nowMs)).toString()

    /** 设备信息不属于账号，保存前要去掉 */
    fun accountCookies(cookies: Map<String, String>): Map<String, String> = device.withoutDeviceCookies(cookies)

    companion object {
        const val CREATE_PATH = NETEASE_QR_APP_UNIKEY_PATH
        const val CHECK_PATH = NETEASE_QR_APP_CHECK_PATH
        const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; WOW64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Safari/537.36 Chrome/91.0.4472.164 NeteaseMusicDesktop/$NETEASE_QR_PC_CLIENT_VERSION"

        fun content(key: String): String = buildNeteaseQrAppLoginUrl(key)
    }
}
