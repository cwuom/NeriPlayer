package moe.ouom.neriplayer.kmp.playback

/** 一首歌从开始放到换歌算一次播放，统计按它判断这次够不够算数。只在写库的队列里改 */
internal class ListeningSession(
    /** 从哪张本地歌单放的，0 表示不是 */
    val playlistId: Long = 0
) {
    var heardMs = 0L
    var counted = false
}
