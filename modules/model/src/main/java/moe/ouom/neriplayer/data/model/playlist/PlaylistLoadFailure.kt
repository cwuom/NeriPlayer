package moe.ouom.neriplayer.data.model.playlist

sealed interface PlaylistLoadFailure {
    data object Offline : PlaylistLoadFailure
    data object Network : PlaylistLoadFailure
    data object Unknown : PlaylistLoadFailure
    data object Incomplete : PlaylistLoadFailure

    /** 按当前登录账号取数据的列表（稍后再看）不属于已切换后的账号 */
    data object AccountChanged : PlaylistLoadFailure
    data class Http(val statusCode: Int) : PlaylistLoadFailure
}
