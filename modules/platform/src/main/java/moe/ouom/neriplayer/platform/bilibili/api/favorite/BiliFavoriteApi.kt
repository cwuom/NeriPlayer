package moe.ouom.neriplayer.platform.bilibili.api.favorite

import java.io.IOException
import moe.ouom.neriplayer.common.json.mapObjectsNotNull
import moe.ouom.neriplayer.network.http.awaitResponse
import moe.ouom.neriplayer.network.http.sendingOnce
import moe.ouom.neriplayer.platform.bilibili.api.auth.BiliCookieSource
import moe.ouom.neriplayer.platform.bilibili.api.auth.BiliSignedIn
import moe.ouom.neriplayer.platform.bilibili.api.auth.signedIn
import moe.ouom.neriplayer.platform.bilibili.api.client.logBiliRejection
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

private const val FAVORITES_URL = "https://api.bilibili.com/x/v3/fav"
private const val TYPE_VIDEO = 2

/** 改自己的收藏夹。请求只发一次，网络断在半路时不重发 */
internal class BiliFavoriteApi(private val cookies: BiliCookieSource, http: OkHttpClient) {
    private val once = http.sendingOnce()

    /** 新收藏夹只有自己看得到 */
    suspend fun create(title: String): Long =
        post("folder/add", "title" to title, "privacy" to "1").optJSONObject("data")?.optLong("id")?.takeIf { it > 0L }
            ?: throw IOException("Bilibili did not say which folder was created")

    /** 收藏夹里所有视频的编号，不分页 */
    suspend fun videoIds(folder: Long): List<Long> =
        send(account().request("$FAVORITES_URL/resource/ids?media_id=$folder&platform=web").build()).optJSONArray("data")
            ?.mapObjectsNotNull { item -> item.optLong("id").takeIf { item.optInt("type") == TYPE_VIDEO } }.orEmpty()

    suspend fun add(folder: Long, video: Long) {
        post("resource/deal", "rid" to "$video", "type" to "$TYPE_VIDEO", "add_media_ids" to "$folder")
    }

    suspend fun remove(folder: Long, videos: List<Long>) {
        val resources = videos.joinToString(",") { "$it:$TYPE_VIDEO" }
        post("resource/batch-del", "resources" to resources, "media_id" to "$folder", "platform" to "web")
    }

    private suspend fun post(path: String, vararg fields: Pair<String, String>): JSONObject {
        val account = account()
        val form = FormBody.Builder().apply { fields.forEach { (name, value) -> add(name, value) } }
            .add("csrf", account.csrf).build()
        return send(account.request("$FAVORITES_URL/$path").post(form).build())
    }

    private suspend fun send(request: Request): JSONObject = once.newCall(request).awaitResponse { response ->
        if (!response.isSuccessful) throw IOException("Bilibili favorites HTTP ${response.code}")
        val root = JSONObject(logBiliRejection(request.url.encodedPath, response.body.string()))
        val code = root.optInt("code", -1)
        if (code != 0) throw IOException("Bilibili refused with code $code: ${root.optString("message")}")
        root
    }

    private fun account(): BiliSignedIn = cookies.signedIn() ?: throw IOException("not signed in to Bilibili")
}
