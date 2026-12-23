package moe.ouom.neriplayer.platform.bilibili.api.history

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.bilibili.playback.BiliPlayHistoryTarget
import java.io.IOException
import moe.ouom.neriplayer.network.http.awaitResponse
import moe.ouom.neriplayer.platform.bilibili.api.auth.BiliCookieSource
import moe.ouom.neriplayer.platform.bilibili.api.auth.BiliSignedIn
import moe.ouom.neriplayer.platform.bilibili.api.auth.signedIn
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

private const val HEARTBEAT_URL = "https://api.bilibili.com/x/click-interface/web/heartbeat"
private const val HISTORY_SHADOW_URL = "https://api.bilibili.com/x/v2/history/shadow"
private const val HEARTBEAT_TYPE_UGC = "3"

/**
 * 观看历史上报，参数与 PiliPlus 的 heartBeat 保持一致（只带 bvid/aid、cid、type、played_time、csrf）。
 *
 * 账号在 B 站暂停了历史记录时，PiliPlus 会整体停掉心跳，这里同样尊重该设置；
 * 暂停状态每次发送前现查，不缓存，用户刚在 B 站暂停历史也不会再多发一条。
 */
internal class BiliHistoryApi(
    private val cookieRepo: BiliCookieSource,
    private val http: OkHttpClient
) {
    suspend fun hasLogin(): Boolean = cookieRepo.signedIn() != null

    suspend fun reportHeartbeat(target: BiliPlayHistoryTarget, playedSec: Long) {
        val authenticated = cookieRepo.signedIn() ?: return
        if (isHistoryPaused(authenticated)) {
            NPLogger.d("NERI-BiliHistory", "账号已暂停观看历史，不上报: aid=${target.aid}, cid=${target.cid}")
            return
        }
        val form = buildBiliHeartbeatForm(target, playedSec, authenticated.csrf)
        val request = authenticated.request(HEARTBEAT_URL).post(form).build()
        val code = executeJson(request).optInt("code", -1)
        if (code != 0) throw IOException("Bili heartbeat rejected: code=$code")
    }

    private suspend fun isHistoryPaused(authenticated: BiliSignedIn): Boolean {
        val root = executeJson(authenticated.request(HISTORY_SHADOW_URL).get().build())
        val code = root.optInt("code", -1)
        if (code != 0) throw IOException("Bili history shadow failed: code=$code")
        return root.optBoolean("data", false)
    }

    private suspend fun executeJson(request: Request): JSONObject =
        http.newCall(request).awaitResponse { response ->
            if (!response.isSuccessful) throw IOException("Bili history HTTP ${response.code}")
            JSONObject(response.body.string())
        }
}

internal fun buildBiliHeartbeatForm(target: BiliPlayHistoryTarget, playedSec: Long, csrf: String): FormBody =
    FormBody.Builder().apply {
        val bvid = target.bvid?.takeIf { it.isNotBlank() }
        if (bvid != null) add("bvid", bvid) else add("aid", target.aid.toString())
        add("cid", target.cid.toString())
        add("type", HEARTBEAT_TYPE_UGC)
        add("played_time", playedSec.coerceAtLeast(-1L).toString())
        add("csrf", csrf)
    }.build()
