package moe.ouom.neriplayer.engine.account

import moe.ouom.neriplayer.platform.youtube.auth.parseYouTubeAuthBundleFromRaw
import org.json.JSONArray
import org.json.JSONObject

/** 用户粘贴进来的登录信息 */
class PastedLogin(
    val cookies: Map<String, String>,
    /** 同一个浏览器里登了几个谷歌账号时，用的是第几个 */
    val authUser: String = "",
    val userAgent: String = ""
) {
    companion object {
        /** 认 Cookie 原文、带 Cookie 的请求头，还有浏览器扩展导出的 JSON；都不是时返回 null */
        fun read(text: String): PastedLogin? {
            val raw = text.trim()
            if (raw.startsWith('[') || raw.startsWith('{')) {
                return runCatching { exported(raw) }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { PastedLogin(it) }
            }
            val bundle = parseYouTubeAuthBundleFromRaw(raw) ?: return null
            return PastedLogin(bundle.cookies, bundle.xGoogAuthUser, bundle.userAgent)
        }

        private fun exported(raw: String): Map<String, String> {
            val cookies = LinkedHashMap<String, String>()
            if (raw.startsWith('[')) {
                val list = JSONArray(raw)
                for (index in 0 until list.length()) {
                    val item = list.optJSONObject(index) ?: continue
                    cookies[item.optString("name")] = item.optString("value")
                }
            } else {
                val item = JSONObject(raw)
                item.keys().forEach { name -> cookies[name] = item.optString(name) }
            }
            return cookies.filter { (name, value) -> name.isNotBlank() && value.isNotBlank() }
        }
    }
}
