package moe.ouom.neriplayer.core.player.metadata

import org.json.JSONException
import org.json.JSONObject

private const val CODE_OK = 200

/**
 * 限流、登录失效时网易云同样返回一段 JSON，只是 code 不是 200、也没有歌词。
 * 把它当成歌词存下来，会盖掉之前存好的；没有 code 的旧缓存照常使用
 */
internal fun isNeteaseLyricReply(rawResponse: String): Boolean = try {
    JSONObject(rawResponse).optInt("code", CODE_OK) == CODE_OK
} catch (_: JSONException) {
    false
}
