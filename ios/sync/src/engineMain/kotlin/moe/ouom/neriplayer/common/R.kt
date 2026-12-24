@file:Suppress("ConstPropertyName", "ClassName")

package moe.ouom.neriplayer.common

/** 安卓的文案编号。这里没有文字，只把编号换成 [message] 那样的一串，界面层照资源名翻译 */
object R {
    object string {
        const val listen_together_error_controller_offline = 0
        const val listen_together_error_controller_offline_link = 1
        const val listen_together_error_current_track_missing = 2
        const val listen_together_error_current_track_not_shareable = 3
        const val listen_together_error_current_track_unavailable = 4
        const val listen_together_error_join_secret_length = 5
        const val listen_together_error_join_secret_required = 6
        const val listen_together_error_member_control_disabled = 7
        const val listen_together_error_nickname_chars = 8
        const val listen_together_error_nickname_length = 9
        const val listen_together_error_reconnecting = 10
        const val listen_together_error_rejoining = 11
        const val listen_together_error_room_id_chars = 12
        const val listen_together_error_room_id_length = 13
        const val listen_together_error_user_uuid_invalid = 14
        const val listen_together_error_user_uuid_required = 15
    }

    private val names = listOf(
        "controller_offline", "controller_offline_link", "current_track_missing", "current_track_not_shareable",
        "current_track_unavailable", "join_secret_length", "join_secret_required", "member_control_disabled",
        "nickname_chars", "nickname_length", "reconnecting", "rejoining",
        "room_id_chars", "room_id_length", "user_uuid_invalid", "user_uuid_required"
    )

    /** 资源名和参数用竖线隔开，例如 `@room_id_length|6` */
    fun message(id: Int, args: List<Any> = emptyList()): String = "@" + (listOf(names[id]) + args).joinToString("|")
}
