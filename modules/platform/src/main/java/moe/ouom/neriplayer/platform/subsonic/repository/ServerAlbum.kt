package moe.ouom.neriplayer.platform.subsonic.repository

/** 能按 ID 打开成一页歌曲的几种集合；[browseKind] 是曲目快照的缓存类型 */
enum class ServerCollectionKind(internal val browseKind: String) {
    ALBUM("album"),
    PLAYLIST("playlist"),

    /** ID 就是流派名 */
    GENRE("genre"),

    /** 歌手的热门歌曲，接口按歌手名查询，ID 就是歌手名 */
    TOP_SONGS("top-songs");

    /** 流派和热门歌曲在服务器上没有 ID，不能生成分享链接 */
    val shareable: Boolean get() = this == ALBUM || this == PLAYLIST
}

/** 按 ID 打开的一组服务器歌曲；歌单的 [artist] 存放所有者 */
data class ServerAlbum(val profileId: String, val id: String, val name: String,
                       val artist: String, val coverUrl: String?, val songCount: Int,
                       val kind: ServerCollectionKind = ServerCollectionKind.ALBUM) {
    val playlist: Boolean get() = kind == ServerCollectionKind.PLAYLIST
}
