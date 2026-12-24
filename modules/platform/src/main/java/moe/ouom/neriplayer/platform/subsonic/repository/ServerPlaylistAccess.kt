package moe.ouom.neriplayer.platform.subsonic.repository

import org.json.JSONObject

/** 当前账号能不能改这个歌单，以及它是否对其他用户公开 */
data class ServerPlaylistAccess(val editable: Boolean, val public: Boolean) {
    internal companion object {
        /** 新服务器直接给出 `readonly`（智能歌单也会标成只读）；旧服务器只能按所有者判断 */
        fun from(json: JSONObject, username: String): ServerPlaylistAccess {
            val owner = json.optString("owner")
            val editable = if (json.has("readonly")) !json.optBoolean("readonly")
                else owner.isBlank() || owner.equals(username, ignoreCase = true)
            return ServerPlaylistAccess(editable, json.optBoolean("public"))
        }
    }
}
